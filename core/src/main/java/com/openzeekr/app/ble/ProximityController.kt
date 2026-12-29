package com.openzeekr.app.ble

import com.openzeekr.app.ble.AutomaticKeyEvent.Outcome
import com.openzeekr.app.ble.AutomaticKeyEvent.Trigger
import com.openzeekr.app.ble.ApproachVehicleCheck.Stage
import com.openzeekr.app.ble.ApproachVehicleCheck.State as UnlockState
import com.openzeekr.app.config.ConfigStore
import com.openzeekr.app.wear.WearLinkArbiter
import com.openzeekr.app.remote.ParkingTarget
import com.openzeekr.app.remote.VehicleSnapshot
import com.openzeekr.app.remote.walkAwayLockState
import com.openzeekr.app.util.Logx
import com.openzeekr.app.util.catchingFailure
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.pow

/**
 * Approach-unlock / walk-away-lock driven by BLE RSSI, with separate near and far thresholds.
 *
 * Rides the live keep-alive session (see [ProximityService]); it reads the connected-GATT RSSI
 * and never owns the connection. Connected RSSI is the accurate near-field ranging source.
 *
 * Decision model (the tuning the user asked for):
 *  - **Latch**: once we auto-unlock we set [armedUnlocked] and won't unlock again until a lock
 *    happens — so no repeated unlock spam while you stand at the car.
 *  - **Hysteresis**: a walk-away needs sustained far readings. The first filtered near
 *    reading after an authenticated approach starts the speed and lock check.
 *  - **Cooldown**: after any action, ignore new triggers for [ACTION_COOLDOWN_MS].
 *  - **Adaptive cadence**: briefly sample at least every 500 ms at the start of a walk
 *    or for a possible departure. Motion and distance otherwise determine the interval.
 *
 * A sustained link loss follows the separate walk-away fallback after its reconnect grace period.
 *
 * The RSSI→metre estimate is for display/logging only (log-distance path loss with a nominal
 * [TX_POWER_1M]/[PATH_LOSS_N] — calibrate at the car). Decisions use RSSI thresholds directly,
 * which are what the single sensitivity knob tunes.
 */
class ProximityController(
    private val appContext: android.content.Context,
    private val store: ConfigStore,
    private val lock: DkLockController,
    private val ble: DkBleManager,
    private val motion: MotionMonitor,
    private val scope: CoroutineScope,
    /** Cloud lock fallback (POST Command.LOCK). Returns true if the cloud accepted it. Injected by Deps
     *  so :core stays decoupled from the remote-control catalog; defaults to a no-op for tests. */
    private val cloudLock: suspend (String) -> Boolean = { false },
    /** True while a remote-parking maneuver owns the link ([com.openzeekr.app.ble.rpa.RpaController.isBusy]).
     *  We stand down completely: a liveness reconnect / link reset would abort the maneuver, and the car
     *  rejects central lock mid-RPA (owner, 2026-09-20), which would then trigger a reset of its own. */
    private val rpaBusy: () -> Boolean = { false },
    private val awaitParkingStart: suspend () -> Unit = { kotlinx.coroutines.awaitCancellation() },
    /** Fired (fire-and-forget) right after a WALK-AWAY lock leaves the car locked (BLE-confirmed, cloud
     *  fallback, or the car was already locked when we checked). Injected by Deps to arm Sentry when the
     *  user opted in; defaults to a no-op so :core stays decoupled from the remote-control catalog. The
     *  callback itself decides whether to actually arm (opt-in flag + geofenced exclusion zones). */
    private val onWalkAwayLocked: suspend (String) -> Unit = {},
    /** Cloud readback of the car's REAL lock/door state (GET vehicle status), used to VERIFY a walk-away
     *  lock actually took - the BLE 0x0111 confirm only means "command received/acted", so a lock issued
     *  with a door open still confirms while the car stays unlocked. null = readback unavailable. */
    private val cloudLockState: suspend (vin: String, since: Long) -> LockState? = { _, _ -> null },
    /** Post / update a user-facing lock alert (SECURITY channel): the car couldn't lock (which part is
     *  open), it locked after you closed it, or it's still open after the watch window. Injected by Deps so
     *  :core stays decoupled from CarNotifier. Only an active retry has a stop action. */
    private val notifyLockAlert: (title: String, text: String, retryId: String?) -> Unit = { _, _, _ -> },
    /** The parked car's zone. Only a near-car RSSI sample may contribute the phone's location. */
    private val parkedZone: suspend (ParkingZoneCheck) -> Boolean? = { false },
    private val parkedInside: StateFlow<Boolean> = MutableStateFlow(false),
    private val clearLockAlert: () -> Unit = {},
    private val proximitySnapshot: StateFlow<VehicleSnapshot?> = MutableStateFlow(null),
    /** One shared vehicle read. Successful reads also update proximitySnapshot. */
    private val refreshForKeyAction: suspend (String) -> VehicleSnapshot? = { null },
    private val onApproachUnlock: (vin: String, sentAt: Long) -> Unit = { _, _ -> },
    private val onAlreadyUnlocked: (vin: String) -> Unit = {},
) {

    enum class ParkingZoneCheck { APPROACH, DECISION, BEFORE_CLOUD_READ, NEAR_SAMPLE, NEAR_ENTRY }

    /** The car's real lock/door state from a cloud status readback (not the BLE command ACK). */
    data class LockState(
        val locked: Boolean,
        val openParts: List<String>,
        val unknownParts: Set<String> = emptySet(),
        val inUse: Boolean = false,
    ) {
        val anyOpen: Boolean get() = openParts.isNotEmpty()
    }

    enum class Zone { UNKNOWN, FAR, NEAR }
    enum class Phase { PASSIVE, CONNECTING, MONITORING }
    enum class Source { NONE, GATT }

    data class State(
        val running: Boolean = false,
        val phase: Phase = Phase.PASSIVE,
        val rawRssi: Int? = null,
        val smoothedRssi: Int? = null,
        val distanceM: Double? = null,
        val source: Source = Source.NONE,
        val zone: Zone = Zone.UNKNOWN,
        val lastAction: String = "",
        val error: String? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state
    val history = AutomaticKeyHistory { ble.passiveKeyTarget(store.current()) }

    // Smoothing + trend.
    private var gattEma: Double? = null
    @Volatile private var nextIntervalMs = MONITOR_MID_MS

    // RSSI-steadiness (fallback "still" detector when there are no motion sensors).
    private var steadyRef: Double? = null
    private var steadySinceMs = 0L
    // Cadence-transition logging + connected-RSSI liveness bookkeeping.
    private var lastCadence = ""
    private var rssiNullStreak = 0
    private var stillIdling = false
    private var stillIdleSinceTick = 0L
    /** True after waking from STILL or starting a periodic/re-entry idle probe, so the first
     *  post-reset reading cannot trigger an unlock alone (requires a second confirming reading). */
    private var coldPostWakeOrProbe = false
    private val walkAwaySession = WalkAwaySession()

    // Hysteresis latch: true once the car has CONFIRMED our auto-unlock (next auto action is a lock).
    private val armedUnlocked get() = arrival.unlockedByApproach
    private val approachUnlock = ApproachUnlock()
    @Volatile private var recoveringApproachLink = false
    private val approachPath = ApproachPath()
    private class DiscoveryWalk(val key: PassiveKeyTarget, val outsideAt: Long)
    private var discoveryWalk: DiscoveryWalk? = null
    private val arrival = ApproachArrival()
    private val recentMotion = RecentVehicleMotion()
    private var snapshotWatch: Job? = null
    private var departureCheck: Job? = null
    private var departureReturnCount = 0
    // Confirmed-lock loop (walk-away). Locking matters more than unlocking — never leave the car open —
    // so this is at least as persistent as unlock and falls back to a cloud lock if BLE won't confirm.
    private var lockJob: Job? = null
    // Post-lock verification + watch-and-relock loop (walk-away): confirms the lock actually took via a
    // cloud readback and, if a door was open, re-locks once it closes (bounded window). Single-flight.
    private val lockFollowUp = WalkAwayFollowUp()
    private var unconfirmedAlert: Pair<String, Long>? = null

    internal fun onVehicleReport(snapshot: VehicleSnapshot) {
        val now = System.currentTimeMillis()
        recentMotion.observe(snapshot, now)
        walkAwaySession.observeCloud(snapshot)
        val at = snapshot.status?.updateTime
        if (snapshot.error == null && at != null && at > 0L) {
            val observedAt = unresolvedOpenAt[snapshot.vin]
            if (observedAt != null && at >= observedAt) {
                val lockState = snapshot.status.walkAwayLockState(0L, now)
                if (snapshot.locked == true || lockState?.inUse == true) {
                    clearUnresolvedOpenPanels(snapshot.vin)
                } else if (lockState != null) {
                    updateUnresolvedOpenPanels(snapshot.vin, lockState, at)
                }
            }
        }
        if (snapshot.locked != true) return
        val warning = unconfirmedAlert ?: return
        if (at != null && snapshot.vin == warning.first && at in warning.second..now) {
            unconfirmedAlert = null
            clearLockAlert()
        }
    }
    // The notification receiver and this controller both run on the application main thread.
    private class RelockWatch(val id: String, val vin: String, val job: Job)
    private var relockWatch: RelockWatch? = null
    /** Panels observed open per VIN that have not yet been explicitly confirmed closed (or locked/in-use). */
    private val unresolvedOpenPanels = mutableMapOf<String, MutableSet<String>>()
    /** Vehicle/report timestamp when unresolved open panels were last observed per VIN. */
    private val unresolvedOpenAt = mutableMapOf<String, Long>()

    private fun clearUnresolvedOpenPanels(vin: String) {
        unresolvedOpenPanels.remove(vin)
        unresolvedOpenAt.remove(vin)
    }

    /** Cancel only this door-close retry. Never unlock, or change the auto-lock preference. */
    internal fun stopRelockWatch(id: String): Boolean {
        val active = relockWatch ?: return false
        if (active.id != id || !active.job.isActive || active.vin != store.current().vin) return false
        cancelRelockWatch()
        Logx.d("prox", "walk-away retries stopped by user")
        _state.value = _state.value.copy(lastAction = "Auto-lock retries stopped")
        notifyLockAlert("Auto-lock stopped", "Check the doors and lock the car manually when ready.", null)
        return true
    }

    private fun cancelRelockWatch() {
        val active = relockWatch ?: return
        relockWatch = null
        active.job.cancel()
        clearLockAlert()
    }

    // Walk-away-lock event: emitted whenever a walk-away lock fires. ProximityService (for no-wake-up
    // phones) uses it to open a BALANCED active window that keeps the CPU up so a return is tracked without
    // depending on the (unavailable) motion edge. Wake-up phones ignore it.
    private val _walkAwayLocked = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val walkAwayLocked: SharedFlow<Unit> = _walkAwayLocked.asSharedFlow()

    /** True while the car is unlocked-by-us (between an auto-unlock and the next walk-away lock). Read by
     *  ProximityService to gate the car-BT-disconnect wake trigger to that window. */
    val isUnlocked: Boolean get() = armedUnlocked
    // Sentry auto-arm de-dupe: true once Sentry has been armed for the CURRENT locked episode. Cleared when
    // the car is unlocked by us. Stops repeated link-drops / re-locks / safety-net passes at the same spot
    // from re-arming Sentry (and spamming notifications).
    @Volatile private var sentryArmedThisLock = false
    // Set while the unlocked "activity watch" is idling; the car's next frame completes it (instant wake).
    @Volatile private var activityWake: CompletableDeferred<Unit>? = null

    private var monitorJob: Job? = null
    private var nearZoneJob: Job? = null
    private var firstNearZoneSample = true
    private var lastEntryLookupMs: Long? = null
    private var lastNearZoneCheckMs = 0L

    // ---- action gate ----
    private var lastTriggerMs = 0L
    private var lastSampleTick = 0L
    private var approachDeferUntil = 0L
    private var watchGeneration = 0L
    private val handedOver get() = WearLinkArbiter.linkSuspended.value || watchGeneration != WearLinkArbiter.generation.value

    // ---- link-loss handling ----
    private var linkLostAtMs = 0L
    private var linkLostTick = 0L
    private var pendingDepartureVin: String? = null
    private val walkAwayArmed get() = pendingDepartureVin != null

    // ---- wakelock + two-state (NEAR/FAR) machine ----
    /** True whenever the proximity loop needs the CPU: NEAR (< 6 m, engaged) or a FAR approach burst.
     *  [ProximityService] observes this to hold/release the keep-alive wakelock; false in FAR-still so
     *  the phone sleeps and the motion sensor is the only thing that wakes us. */
    private val _wakeLockNeeded = MutableStateFlow(false)
    val wakeLockNeeded: StateFlow<Boolean> = _wakeLockNeeded
    // Set while FAR + still: the loop drops the wakelock and blocks until the motion sensor wakes us.
    @Volatile private var farAsleep = false
    @Volatile private var motionWake: CompletableDeferred<Unit>? = null
    // External approach-wake hints (screen turned on / app foregrounded, or a fresh FIRST_MATCH
    // re-entering range while SESSION_READY): extend monitorOutsideHome's observation window or
    // run a single zero-hold RSSI probe.
    private val externalObserveUntil = AtomicLong(0L)
    @Volatile private var pendingIdleProbe = false

    private fun extendExternalObserve(until: Long) {
        externalObserveUntil.accumulateAndGet(until, ::maxOf)
    }
    // NEAR easing: hold-still reference (NEAR_STILL_BAND_M) + since-when, to step 200 → 500 → 1000 ms.
    private var nearRefDist: Double? = null
    private var nearStillSinceMs = 0L

    // ---------------- lifecycle ----------------

    /** No pending action, authenticated encounter or signal history survives a pause or restart. */
    private fun resetEncounter() {
        approachUnlock.cancel()
        departureCheck?.cancel(); departureCheck = null
        departureReturnCount = 0
        lockJob?.cancel(); lockJob = null
        reconnectJob?.cancel(); reconnectJob = null
        lockFollowUp.cancel()
        cancelRelockWatch()
        unresolvedOpenPanels.clear()
        unresolvedOpenAt.clear()
        nearZoneJob?.cancel(); nearZoneJob = null
        firstNearZoneSample = true; lastNearZoneCheckMs = 0L; lastEntryLookupMs = null
        walkAwaySession.reset()
        arrival.reset()
        approachPath.reset()
        discoveryWalk = null
        approachDeferUntil = 0L
        externalObserveUntil.set(0L)
        pendingIdleProbe = false
        pendingDepartureVin = null; linkLostAtMs = 0L
        sentryArmedThisLock = false
        gattEma = null; rssiNullStreak = 0
        lastSampleTick = 0L
        steadyRef = null; steadySinceMs = 0L
        farAsleep = false; nearRefDist = null; nearStillSinceMs = 0L
        stillIdling = false; stillIdleSinceTick = 0L; coldPostWakeOrProbe = false; lastCadence = ""; nextIntervalMs = MONITOR_MID_MS
    }

    fun start() {
        if (_state.value.running) return
        resetEncounter()
        watchGeneration = WearLinkArbiter.generation.value
        _wakeLockNeeded.value = true   // hold until the first sample decides (bring-up needs the CPU)
        _state.value = State(running = true, phase = Phase.PASSIVE, zone = Zone.UNKNOWN)
        ble.onInboundActivity = { activityWake?.complete(Unit) } // wake the unlocked idle-wait instantly
        motion.onMovingEdge = { motionWake?.complete(Unit) }      // wake the FAR-still sleep the instant you move
        Logx.d("prox", "monitor start (near/far thresholds on the keep-alive session)")
        snapshotWatch?.cancel()
        snapshotWatch = scope.launch {
            proximitySnapshot.collect { recentMotion.observe(it, System.currentTimeMillis()) }
        }
        monitorJob = scope.launch {
            combine(parkedInside, WearLinkArbiter.linkSuspended, WearLinkArbiter.generation) { inside, borrowed, generation ->
                Triple(inside, borrowed, generation)
            }.collectLatest { (inside, borrowed, generation) ->
                if (generation != watchGeneration || borrowed) {
                    resetEncounter()
                    watchGeneration = generation
                    _wakeLockNeeded.value = false
                    _state.value = State(running = true)
                }
                if (!borrowed) {
                    if (inside) pauseAtHome() else monitorOutsideHome()
                }
            }
        }
    }

    internal fun onTripFromHome(vin: String) {
        if (!_state.value.running || parkedInside.value || store.current().vin != vin) return
        approachPath.reset()
        arrival.onTripFromHome(vin, android.os.SystemClock.elapsedRealtime())
    }

    /** A manual door command takes priority even before its receipt or the next
     * car report. Withdraw permission for a pending send, leaving any receipt alone. */
    @androidx.annotation.MainThread
    fun onManualDoorCommand(vin: String) {
        if (discoveryWalk?.key?.vin == vin) discoveryWalk = null
        val activeApproach = approachUnlock.active && approachUnlock.wanted && approachUnlock.vin == vin
        val activeDeparture = departureCheck?.isActive == true && store.current().vin == vin
        val activeWatch = hasActiveRelockWatch(vin)
        val sameVin = store.current().vin == vin
        if (sameVin) {
            clearUnresolvedOpenPanels(vin)
            if (ble.session.establishedVin == vin || activeApproach) approachPath.reset()
        }
        if (activeApproach) {
            history.manualOverride()
            approachUnlock.leaveRange()
            Logx.d("prox", "manual door command superseded approach")
        }
        if (activeDeparture) {
            if (!activeApproach) history.manualOverride()
            departureCheck?.cancel()
            departureCheck = null
            departureReturnCount = 0
            Logx.d("prox", "manual door command superseded walk-away check")
        }
        if (activeWatch) {
            if (!activeApproach && !activeDeparture) history.manualOverride()
            cancelRelockWatch()
            Logx.d("prox", "manual door command superseded relock watch")
        }
        if (sameVin) {
            // Invalidate any in-flight verification or stale connected-lock follow-up so a delayed
            // cloud readback cannot start a relock watch or suppress a later walk-away after manual override.
            lockFollowUp.cancel()
        }
    }

    internal fun onVehicleLocked(vin: String, lockedAt: Long, manual: Boolean) {
        if (!_state.value.running || parkedInside.value || vin != store.current().vin) return
        val observedAt = unresolvedOpenAt[vin]
        if (observedAt != null && (manual || lockedAt >= observedAt)) clearUnresolvedOpenPanels(vin)
        val activeManualApproach = manual && approachUnlock.active && approachUnlock.vin == vin
        if (!armedUnlocked && !activeManualApproach &&
            (ble.state.value != DkBleManager.State.SESSION_READY || ble.session.establishedVin != vin)) return
        if (!arrival.onVehicleLocked(vin, lockedAt, android.os.SystemClock.elapsedRealtime(), manual)) return
        if (manual) {
            history.manualOverride()
            departureCheck?.cancel()
            clearUnresolvedOpenPanels(vin)
            cancelRelockWatch()
            lockFollowUp.cancel()
        }
        approachPath.reset()
        approachUnlock.cancel()
        activityWake?.complete(Unit)
        Logx.d("prox", if (arrival.waitingForDeparture) "vehicle locked; waiting for departure before approach"
            else "vehicle locked while away; waiting for a confirmed return")
    }

    private suspend fun pauseAtHome() {
        resetEncounter()
        _state.value = State(running = true)
        Logx.d("prox", "car parked in exclusion zone - automatic proximity paused")
        // collectLatest resumes the monitor when the parked zone changes. Sleep until
        // then unless remote parking needs the CPU for an active maneuver.
        try {
            while (currentCoroutineContext().isActive) {
                _wakeLockNeeded.value = rpaBusy()
                if (_wakeLockNeeded.value) delay(MONITOR_MID_MS) else awaitParkingStart()
            }
        } finally {
            Logx.d("prox", "leaving exclusion-zone pause")
        }
    }

    private suspend fun monitorOutsideHome() {
        var standingDown = false
        var awaitingAuthentication = false
        var observeUntil = 0L
        while (currentCoroutineContext().isActive) {
            farAsleep = false   // onSample sets it true only for FAR + still; cleared each tick
            // Maintenance owns the captured drop until authentication succeeds or times out.
            reconnectJob?.join()
            if (handedOver) return
            if (rpaBusy()) {
                observeUntil = 0L
                discoveryWalk = null
                // Remote parking owns the link: no RSSI polls, verify pings, reconnects or auto
                // lock/unlock until it's done. Keep the CPU up (the maneuver's 500 ms heartbeat needs it).
                departureCheck?.cancel()
                if (!standingDown) {
                    approachPath.reset()
                    arrival.cancelRetry()
                    approachUnlock.leaveRange()
                    standingDown = true
                    Logx.d("prox", "remote parking active - proximity standing down")
                }
                _wakeLockNeeded.value = true
                delay(MONITOR_MID_MS)
                continue
            }
            if (standingDown) {
                // Resume from a clean slate: the RSSI history spans the maneuver (the car moved), so a
                // stale trend/zone must not fire a lock or unlock on the first sample back.
                standingDown = false; gattEma = null; rssiNullStreak = 0
                Logx.d("prox", "remote parking finished - proximity resuming")
            }
            // Presence can wake the radio before Android reports a single step.
            // Only a new authentication starts this window, never a repeated READY tick.
            val linkState = ble.state.value
            val justAuthenticated = awaitingAuthentication && linkState == DkBleManager.State.SESSION_READY
            awaitingAuthentication = linkState != DkBleManager.State.SESSION_READY
            if (awaitingAuthentication) {
                observeUntil = 0L
                departureCheck?.cancel()
                if (!recoveringApproachLink) approachUnlock.leaveRange()
            }
            val readings = if (linkState == DkBleManager.State.SESSION_READY) {
                ble.passiveKeyTarget(store.current())?.let { (ble.session as? RealDkSession)?.walkAwayReadingsFor(it) }
            } else null
            val dropped = walkAwaySession.observe(linkState, ble.session.establishedVin, readings)
            if (dropped != null || motion.inVehicle.value) discoveryWalk = null
            if (linkState == DkBleManager.State.SESSION_READY) {
                ble.session.establishedVin?.let { vin ->
                    arrival.onAuthenticatedLink(vin, android.os.SystemClock.elapsedRealtime())
                    if (readings != null && readings.lastLockedAtMs > 0L &&
                        arrival.observeBluetoothLockAfterUnlock(vin, readings.lastLockedAtMs)) {
                        approachPath.reset()
                        Logx.d("prox", "Bluetooth relock after approach unlock; retiring fast walk-away latch")
                    }
                    if (motion.inVehicle.value && arrival.onInVehicle(vin)) {
                        approachPath.reset()
                        clearUnresolvedOpenPanels(vin)
                        cancelRelockWatch()
                        lockFollowUp.cancel()
                        Logx.d("prox", "in-vehicle motion detected; holding until departure")
                    }
                }
            }
            if (motion.inVehicle.value) {
                unresolvedOpenPanels.clear()
                unresolvedOpenAt.clear()
                val watchVin = relockWatch?.takeIf { it.job.isActive }?.vin
                if (watchVin != null) {
                    cancelRelockWatch()
                    lockFollowUp.cancel()
                    Logx.d("prox", "in-vehicle motion detected; cancelling relock watch")
                }
            }
            if (linkState == DkBleManager.State.SESSION_READY && linkLostAtMs != 0L) {
                if (pendingDepartureVin != null && pendingDepartureVin == arrival.waitingForDepartureVin &&
                    android.os.SystemClock.elapsedRealtime() - linkLostTick >= LINK_LOSS_LOCK_DELAY_MS) arrival.onDeparture()
                linkLostAtMs = 0L
                pendingDepartureVin = null
            }
            val tick = android.os.SystemClock.elapsedRealtime()
            if (justAuthenticated) observeUntil = tick + AUTH_APPROACH_MS
            val externalUntil = externalObserveUntil.getAndSet(0L)
            if (externalUntil > observeUntil) observeUntil = externalUntil
            if (observeUntil > tick && (!store.current().phoneUnlockEnabled || readings == null ||
                    !arrival.canApproach || motion.inVehicle.value || lockJob?.isActive == true)) {
                observeUntil = 0L
            }
            val observingArrival = tick < observeUntil
            if (linkState == DkBleManager.State.SESSION_READY && discoveryWalk != null) {
                val walk = discoveryWalk!!
                if (!observingArrival || !ble.carInRange || readings?.lockedThroughout != true ||
                    tick - walk.outsideAt !in 0L..AUTH_APPROACH_MS) {
                    discoveryWalk = null
                } else {
                    val report = ble.entryReportsFor(walk.key, store.current())?.value
                    if (report != null) {
                        discoveryWalk = null
                        if (report.lock?.locked == true && report.lock.freshAt(System.currentTimeMillis())) {
                            approachPath.onDiscovery(report, walk.outsideAt, tick)
                            Logx.d("prox", "walked into Bluetooth range before authentication")
                        }
                    }
                }
            }
            val idle = dropped == null && stillIdle()
            if (observingArrival) {
                _wakeLockNeeded.value = true
                if (justAuthenticated) Logx.d("prox", "key authenticated - tracking approach for up to " +
                    "${AUTH_APPROACH_MS}ms (motion=${motion.state.value})")
            } else if (idle) {
                idleUntilWalking(linkState)
                continue
            }
            val resuming = stillIdling
            if (resuming) {
                stillIdling = false
                coldPostWakeOrProbe = true
                val idleMs = if (stillIdleSinceTick > 0L) tick - stillIdleSinceTick else 0L
                stillIdleSinceTick = 0L
                if (linkState == DkBleManager.State.SESSION_READY) arrival.onResumedAfterIdle(idleMs)
                _wakeLockNeeded.value = true   // walking again: bring-up needs the CPU; onSample re-decides
                if (!observingArrival) Logx.d("prox", "walking - tracking resumed")
            }
            when (linkState) {
                DkBleManager.State.SESSION_READY -> {
                    // Unlocked at the car (NEAR): don't burn battery polling — idle until the car
                    // pushes a frame (activity = you moving/leaving) or the link drops. Hold the
                    // wakelock: this is the at-the-car case and the inbound-frame wake needs the CPU.
                    // pollRemoteRssi starts a read and returns the PREVIOUS callback.
                    // Prime on wake and authentication. A value buffered before
                    // either event cannot establish distance on this walk.
                    // A pending unlock already discards its first sample after waiting.
                    val firstRead = resuming || justAuthenticated
                    if (firstRead) {
                        if (justAuthenticated) coldPostWakeOrProbe = false
                        if (!approachUnlock.active) {
                            ble.pollRemoteRssiSample()
                            gattEma = null
                            rssiNullStreak = 0
                        }
                        // When waking for an active post-report approach wait, reprimeRemoteRssi()
                        // already initiated the fresh read; wait one fast poll for its callback.
                        nextIntervalMs = MONITOR_FAST_MS
                        delay(nextIntervalMs)
                        continue
                    }
                    if (armedUnlocked) { _wakeLockNeeded.value = true; armedWatch(); continue }
                    sampleLink(idleApproach = idle)
                }
                // Don't feed pre-authentication RSSI into the distance filter
                // or let it choose a long interval for the first usable sample.
                DkBleManager.State.CONNECTED -> nextIntervalMs = MONITOR_MID_MS
                else -> onSessionDown(dropped)
            }
            when {
                farAsleep -> sleepUntilMotion()
                (linkState == DkBleManager.State.IDLE || linkState == DkBleManager.State.ERROR) &&
                    !walkAwayArmed && !_wakeLockNeeded.value && motion.state.value == MotionMonitor.Motion.MOVING &&
                    store.current().presenceOffloadEnabled && !ble.carInRange -> waitForPresence(linkState)
                (linkState == DkBleManager.State.CONNECTED || linkState == DkBleManager.State.CONNECTING) &&
                    motion.state.value == MotionMonitor.Motion.MOVING &&
                    store.current().phoneUnlockEnabled -> withTimeoutOrNull(nextIntervalMs) {
                        ble.state.first { it != DkBleManager.State.CONNECTING && it != DkBleManager.State.CONNECTED }
                    }
                else -> delay(nextIntervalMs)
            }
        }
    }

    // The hardware scan owns discovery here. No pending departure or active connection
    // needs the 800 ms monitor. StateFlow replays changes made just before subscription.
    private suspend fun waitForPresence(linkState: DkBleManager.State) {
        // Entered only while moving with the car out of range. Remember the
        // walk for this key even if the last step arrives just before discovery.
        val cfg = store.current()
        val key = if (cfg.phoneUnlockEnabled && ble.presenceArmed && !motion.inVehicle.value)
            ble.passiveKeyTarget(cfg) else null
        val started = android.os.SystemClock.elapsedRealtime()
        val prior = discoveryWalk?.takeIf { it.key == key && started - it.outsideAt in 0L..AUTH_APPROACH_MS }
        val walk = key?.let { DiscoveryWalk(it, started) }
        discoveryWalk = walk
        withTimeoutOrNull(STILL_IDLE_SAFETY_MS) {
            val radio = launch {
                combine(ble.state, ble.presence, motion.state, store.config) { state, nearby, motion, config ->
                    state != linkState || nearby || motion != MotionMonitor.Motion.MOVING || !config.presenceOffloadEnabled
                }.first { it }
            }
            val parking = launch { awaitParkingStart(); radio.cancel() }
            try { radio.join() } finally { parking.cancel() }
        }
        val tick = android.os.SystemClock.elapsedRealtime()
        // A manual command can cancel this walk while the radio is waiting.
        if (walk == null || discoveryWalk !== walk) return
        discoveryWalk = when {
            !ble.presenceArmed || motion.inVehicle.value || !store.current().phoneUnlockEnabled -> null
            tick - started >= 1_000L -> DiscoveryWalk(walk.key, tick)
            prior != null && tick - prior.outsideAt in 0L..AUTH_APPROACH_MS -> prior
            else -> null
        }
    }

    /** Not walking (STILL, or UNKNOWN = no step since start) with a real motion source, and nothing
     *  safety-relevant in flight (see the loop). */
    private fun stillIdle(): Boolean =
        motion.hasSource && motion.state.value != MotionMonitor.Motion.MOVING &&
            !(motion.requiresMotionFallback && armedUnlocked) &&
            !arrival.probingDeparture(android.os.SystemClock.elapsedRealtime()) &&
            !walkAwayArmed && departureCheck?.isActive != true && lockJob?.isActive != true &&
            (!approachUnlock.active || approachUnlock.waitingForReport) &&
            !arrival.awaitingSample(android.os.SystemClock.elapsedRealtime())

    /**
     * STILL idle: release the wakelock and block until you walk ([onMovingEdge] completes [motionWake]),
     * or - while a link is up - until it drops, so the walk-away / cloud lock still arms without you
     * moving. A long safety timeout just re-checks (no wakelock is taken for it).
     */
    private suspend fun idleUntilWalking(linkState: DkBleManager.State) {
        val linkUp = linkState == DkBleManager.State.SESSION_READY || linkState == DkBleManager.State.CONNECTED
        if (!stillIdling) {
            val idleTick = android.os.SystemClock.elapsedRealtime()
            approachPath.pause(idleTick)
            stillIdleSinceTick = idleTick
            stillIdling = true
            Logx.d("prox", "still - idle (no polling, pings or wakelock) until you walk" +
                if (linkUp) " or the link drops" else "")
        }
        _wakeLockNeeded.value = false
        val wake = CompletableDeferred<Unit>()
        motionWake = wake
        if (externalObserveUntil.get() > android.os.SystemClock.elapsedRealtime()) wake.complete(Unit)
        // Catch authentication even if the phone has been still since the service started.
        // An idle phone does not need to wake for unsuccessful discovery or connection attempts.
        val linkWatch = scope.launch {
            ble.state.first { it != linkState && (linkUp || it == DkBleManager.State.SESSION_READY) }
            wake.complete(Unit)
        }
        // Passive / SIGMOTION sensors can miss screen-off walks. Recheck on the next
        // CPU opportunity without keeping a perpetual wake lock, or run a single probe
        // when presence re-enters while already connected.
        val idleRecheck = motion.requiresMotionFallback || motion.requiresIdleRecheck
        val timeout = if (idleRecheck && linkUp) 15_000L else STILL_IDLE_SAFETY_MS
        try {
            val timedOut = if (pendingIdleProbe) false else withTimeoutOrNull(timeout) { wake.await() } == null
            val singleProbe = pendingIdleProbe
            pendingIdleProbe = false
            if (((timedOut && idleRecheck) || singleProbe) && linkUp && !handedOver && !parkedInside.value &&
                !rpaBusy() && ble.state.value == DkBleManager.State.SESSION_READY) {
                val cfg = store.current()
                val lockedForApproach = !armedUnlocked && cfg.phoneUnlockEnabled &&
                    arrival.canApproach && !motion.inVehicle.value &&
                    ble.passiveKeyTarget(cfg)?.let { ble.entryReportsFor(it, cfg)?.value?.lock?.locked == true } == true
                _wakeLockNeeded.value = true
                coldPostWakeOrProbe = true
                gattEma = null
                ble.pollRemoteRssiSample()
                delay(MONITOR_FAST_MS)
                if (ble.state.value == DkBleManager.State.SESSION_READY) {
                    if (stillIdleSinceTick > 0L) {
                        // Preserve stillIdleSinceTick while stillIdling remains true so a later
                        // real wake still sees the cumulative idle duration.
                        arrival.onResumedAfterIdle(android.os.SystemClock.elapsedRealtime() - stillIdleSinceTick)
                    }
                    sampleLink(idleApproach = lockedForApproach)
                }
                val probeTick = android.os.SystemClock.elapsedRealtime()
                val sampled = _state.value.smoothedRssi
                if (lockedForApproach && sampled != null &&
                    sampled >= cfg.sensitivityUnlockRssi - PRESENCE_APPROACH_BAND_DB) {
                    extendExternalObserve(probeTick + AUTH_APPROACH_MS)
                    stillIdling = false
                    stillIdleSinceTick = 0L
                    Logx.d("prox", "idle probe approaching (rssi=$sampled) - tracking approach for ${AUTH_APPROACH_MS}ms")
                    // Wait one fast poll interval so the main loop collects a fresh confirming
                    // sample instead of immediately re-sampling 0 ms after the idle probe.
                    delay(MONITOR_FAST_MS)
                } else if (arrival.probingDeparture(probeTick)) {
                    // This is a freshly primed reading. Continue a possible departure at probe
                    // cadence, without priming again or counting the same reading twice.
                    stillIdling = false
                    stillIdleSinceTick = 0L
                    delay(MONITOR_NEAR_MID_MS)
                }
            }
        }
        finally { motionWake = null; linkWatch.cancel() }
    }

    /** Screen turned on or app foregrounded on a live locked link: observe proximity briefly
     *  so pulling out the phone on approach catches rising RSSI even if motion flips to STILL
     *  right as the driver pauses at the door. */
    fun onScreenOn(): Boolean {
        if (armedUnlocked || handedOver || parkedInside.value || rpaBusy()) return false
        if (ble.state.value != DkBleManager.State.SESSION_READY) return false
        val cfg = store.current()
        if (!cfg.phoneUnlockEnabled || !arrival.canApproach || motion.inVehicle.value) return false
        extendExternalObserve(android.os.SystemClock.elapsedRealtime() + SCREEN_ON_APPROACH_MS)
        val wasIdle = stillIdling
        Logx.d("prox", "screen-on while ${if (wasIdle) "idle" else "active"} - tracking approach for ${SCREEN_ON_APPROACH_MS}ms")
        motionWake?.complete(Unit)
        return true
    }

    /** Hardware presence FIRST_MATCH after MATCH_LOST while SESSION_READY is already up:
     *  when advert RSSI is already in the approach band, open an active observation window;
     *  when still weak, run a single 200 ms probe so indoor edge flapping stays near-zero cost. */
    fun onPresenceReenteredWhileConnected(rssi: Int): Boolean {
        if (!stillIdling || armedUnlocked || handedOver || parkedInside.value || rpaBusy()) return false
        if (ble.state.value != DkBleManager.State.SESSION_READY) return false
        val cfg = store.current()
        if (!cfg.phoneUnlockEnabled || !arrival.canApproach || motion.inVehicle.value) return false
        val approachHint = cfg.sensitivityUnlockRssi - PRESENCE_APPROACH_BAND_DB
        if (rssi >= approachHint) {
            extendExternalObserve(android.os.SystemClock.elapsedRealtime() + AUTH_APPROACH_MS)
            Logx.d("prox", "presence re-entered approaching (rssi=$rssi) while idle - tracking approach for ${AUTH_APPROACH_MS}ms")
        } else {
            pendingIdleProbe = true
            Logx.d("prox", "presence re-entered far (rssi=$rssi) while idle - single proximity probe")
        }
        motionWake?.complete(Unit)
        return true
    }

    /**
     * FAR + still: release the wakelock and block until the motion sensor reports movement ([onMovingEdge]
     * completes [motionWake]) or a loose safety timeout elapses. With the wakelock dropped the CPU can
     * suspend; the wake-up step detector still fires and wakes it. On wake we re-take the wakelock so the
     * follow-up RSSI read is reliable, and the next [onSample] re-decides the state.
     */
    private suspend fun sleepUntilMotion() {
        val wake = CompletableDeferred<Unit>()
        motionWake = wake
        if (externalObserveUntil.get() > android.os.SystemClock.elapsedRealtime()) wake.complete(Unit)
        val woke = try { withTimeoutOrNull(FAR_SLEEP_SAFETY_MS) { wake.await() } != null } finally { motionWake = null }
        _wakeLockNeeded.value = true
        farAsleep = false
        if (woke) Logx.d("prox", "far-idle -> woke on motion (re-poll)")
    }

    fun stop() {
        snapshotWatch?.cancel(); snapshotWatch = null
        recentMotion.reset()
        monitorJob?.cancel(); monitorJob = null
        resetEncounter()
        ble.onInboundActivity = null; activityWake?.complete(Unit); activityWake = null
        motion.onMovingEdge = null; motionWake?.complete(Unit); motionWake = null
        _wakeLockNeeded.value = false
        _state.value = State()
    }

    // ---------------- no live session ----------------

    private fun observeSeparateUnlock(vin: String, reading: BluetoothLockReading?, now: Long) {
        if (arrival.waitingForDepartureVin != vin || !lockEnabled(vin)) return
        if (arrival.observeUnlockAfterLock(vin, reading, now)) {
            clearUnresolvedOpenPanels(vin)
            lockFollowUp.cancel()
            Logx.d("prox", "new Bluetooth unlock after separate lock; check parked state on departure")
        }
    }

    private fun onSessionDown(
        dropped: WalkAwaySession.Drop?,
        reconnectTimedOut: Boolean = false,
        armedVin: String? = null,
    ) {
        approachPath.reset()
        val now = System.currentTimeMillis()
        val droppedVin = dropped?.vin
        if (dropped != null) {
            // An unlock can arrive while the phone is still, after its last RSSI sample.
            observeSeparateUnlock(dropped.vin, dropped.last, now)
            arrival.onAuthenticatedDrop(dropped.vin, android.os.SystemClock.elapsedRealtime(), LINK_LOSS_LOCK_DELAY_MS)
        }
        if (linkLostAtMs == 0L) {
            arrival.cancelRetry()
            arrival.clearRange()
            nearZoneJob?.cancel()
            firstNearZoneSample = true
            linkLostAtMs = now
            linkLostTick = android.os.SystemClock.elapsedRealtime()
            // Any drop WHILE UNLOCKED arms the walk-away lock: because the unlocked activity-watch stops
            // polling RSSI, a stale "near" sample can't be trusted, and a lost link that won't come back
            // means you left. LINK_LOSS_LOCK_DELAY_MS gives a transient/contention drop time to reconnect
            // (which resets this at the top of the loop); if it can't, we lock.
            pendingDepartureVin = droppedVin?.takeIf {
                !reconnectTimedOut && (it == arrival.unlockedVin || it == arrival.waitingForDepartureVin)
            }
            val decision = when {
                reconnectTimedOut -> "reconnect timed out; checking captured departure"
                droppedVin == null -> "no authenticated session ended; no walk-away"
                arrival.waitingForDeparture -> "waiting for departure after confirmed lock"
                walkAwayArmed -> "arming walk-away lock"
                else -> "scheduling cloud lock check"
            }
            Logx.d("prox", "link down (lastRssi=${_state.value.smoothedRssi} armed=$armedUnlocked) -> $decision")
            // Keep the cloud check for other keys and uncertain readings. A brief connection
            // to an already locked car at a distance need not send another lock.
            if (reconnectTimedOut && armedVin != null && arrival.unlockedVin == armedVin) {
                arrival.onDeparture()
                startLockLoop("walk-away-lock (link wedged)", armedVin)
            } else if (dropped != null && !walkAwayArmed) {
                if (reconnectTimedOut && !lockEnabled(dropped.vin) &&
                    (dropped.vin == arrival.waitingForDepartureVin || dropped.vin == arrival.unlockedVin)) {
                    arrival.onDeparture()
                }
                val reason = if (reconnectTimedOut) "link wedged" else "link lost"
                cloudLockSafetyNet("walk-away ($reason)", dropped)
            }
            gattEma = null
            lastSampleTick = 0L
            steadyRef = null; steadySinceMs = 0L; lastCadence = ""
            rssiNullStreak = 0
            _state.value = _state.value.copy(
                phase = Phase.PASSIVE, source = Source.NONE, zone = Zone.UNKNOWN,
                rawRssi = null, smoothedRssi = null, distanceM = null,
            )
        } else if (walkAwayArmed && android.os.SystemClock.elapsedRealtime() - linkLostTick >= LINK_LOSS_LOCK_DELAY_MS) {
            val vin = pendingDepartureVin ?: return
            pendingDepartureVin = null
            val alreadyLocked = vin == arrival.waitingForDepartureVin
            arrival.onDeparture()
            if (alreadyLocked) {
                Logx.d("prox", "departure confirmed after separate lock; approach ready")
                return
            }
            Logx.d("prox", "walk-away confirmed (link down ${LINK_LOSS_LOCK_DELAY_MS}ms) -> lock")
            startLockLoop("walk-away-lock (link down)", vin)
        }
        // No live session: never sleep-until-motion here (the sensor can't feed us RSSI). Hold the CPU
        // while a walk-away lock is pending OR while you're MOVING — a drop while walking up needs the CPU
        // held so keepConnected's aggressive foreground reconnect can run before you reach the car.
        // Otherwise let go — the offloaded presence scan owns the wakelock from here (parked-still).
        // The moving hold only applies inside the presence window (car's advert seen, no MATCH_LOST since):
        // after MATCH_LOST nothing is going to reconnect, so holding the CPU for it is pure drain.
        farAsleep = false
        _wakeLockNeeded.value = needsReconnectWake(
            walkAwayArmed, motion.state.value, ble.adapterEnabled.value, ble.hasCredential,
            com.openzeekr.app.wear.WearLinkArbiter.linkSuspended.value,
            store.current().presenceOffloadEnabled, ble.carInRange,
        )
        nextIntervalMs = MONITOR_MID_MS
    }

    /**
     * Unlocked "activity watch" (replaces polling while armed). The car pushes status frames only on
     * CHANGE — bursts while you move, long silence while parked-still — so:
     *  - SILENT (no inbound for ≥ ARMED_ACTIVE_MS): you're settled → wait for the car's next frame ([activityWake], completed by onInboundActivity for an instant
     *    wake) or a three-second RSSI check. A possible departure briefly shortens that check.
     *  - ACTIVE (a frame just arrived = you're moving / getting out): track at FULL SPEED — read RSSI
     *    and run the same sustained-departure check in [onSample].
     * A hard link drop is handled by [onSessionDown] (locks if it can't reconnect = out of range).
     */
    private suspend fun armedWatch() {
        val quietMs = System.currentTimeMillis() - ble.lastInboundMs
        if (quietMs >= ARMED_ACTIVE_MS) {
            val wake = CompletableDeferred<Unit>()
            activityWake = wake
            val waitMs = arrival.quietReadDelayMs(android.os.SystemClock.elapsedRealtime())
            val woke = try { withTimeoutOrNull(waitMs) { wake.await() } != null } finally { activityWake = null }
            if (woke) { Logx.d("prox", "armed idle -> woke on car activity (tracking full-speed)"); return }
            sampleLink()
            return
        }
        sampleLink()
        delay(MONITOR_FAST_MS)
    }

    private fun sampleLink(idleApproach: Boolean = false) {
        if (handedOver || parkedInside.value || rpaBusy()) return
        val sample = ble.pollRemoteRssiSample()
        if (sample != null) {
            rssiNullStreak = 0
            onSample(sample.rssi, idleApproach, sample.atTickMs, sample.seq)
            return
        }
        // A missing optional sample must not force a reconnect or wipe valid discovery-walk evidence.
        if (idleApproach) {
            nextIntervalMs = if (gattEma == null) MONITOR_FAST_MS else MONITOR_MID_MS
            return
        }
        approachUnlock.observeSignal(near = false, far = false, ready = false)
        arrival.clearRange()
        // A cold first read starts the asynchronous measurement and returns null.
        if (gattEma == null || approachUnlock.active) nextIntervalMs = if (rssiNullStreak == 0) MONITOR_FAST_MS else MONITOR_MID_MS
        if (++rssiNullStreak >= RSSI_NULL_RECONNECT && ble.state.value == DkBleManager.State.SESSION_READY) {
            rssiNullStreak = 0
            forceReconnect()
        }
    }

    // ---------------- RSSI → distance → decision ----------------

    private fun onSample(rssi: Int, idleApproach: Boolean, sampleTickMs: Long = 0L, sampleSeq: Long = 0L) {
        if (parkedInside.value || handedOver) return
        val cfg = store.current()
        val unlockThresh = cfg.sensitivityUnlockRssi
        val lockThresh = cfg.sensitivityLockRssi

        val prev = gattEma
        val coldPostReset = prev == null && coldPostWakeOrProbe
        coldPostWakeOrProbe = false
        val delta = if (prev != null) rssi - prev else 0.0
        val jumping = kotlin.math.abs(delta) >= JUMP_DB
        val probing = arrival.probingDeparture(android.os.SystemClock.elapsedRealtime())
        val alpha = if (nextIntervalMs <= MONITOR_FAST_MS || jumping || probing || (delta > 0 && !armedUnlocked)) ALPHA_FAST else ALPHA_SLOW
        val smoothedD = prev?.let { it + alpha * (rssi - it) } ?: rssi.toDouble()
        gattEma = smoothedD
        val smoothed = smoothedD.toInt()
        val dist = rssiToDistance(smoothed)

        // A single jump cannot establish an approach.
        val trend = if (prev != null) smoothedD - prev else 0.0

        val prevZone = _state.value.zone
        val zone = when {
            smoothed >= unlockThresh -> Zone.NEAR
            smoothed <= lockThresh -> Zone.FAR
            else -> prevZone
        }
        _state.value = _state.value.copy(
            phase = Phase.MONITORING, source = Source.GATT,
            rawRssi = rssi, smoothedRssi = smoothed, distanceM = dist, zone = zone, error = null,
        )

        val now = System.currentTimeMillis()
        val tick = android.os.SystemClock.elapsedRealtime()
        lastSampleTick = tick

        // RSSI-steadiness anchor — the FAR "still" signal ONLY on devices with no motion sensor at all.
        val ref = steadyRef
        if (ref == null || kotlin.math.abs(smoothed - ref) > STEADY_BAND_DB) { steadyRef = smoothedD; steadySinceMs = now }
        val steady = now - steadySinceMs >= STEADY_HOLD_MS

        // Switch straight to 200 ms tracking when raw RSSI enters approach range or jumps strongly
        // upward while walking toward a locked car — don't sleep through a brisk walk waiting for
        // the slower EMA to catch up.
        val rawApproachingNear = !armedUnlocked && (
            rssi >= unlockThresh - RAW_NEAR_APPROACH_BAND_DB ||
            (delta >= APPROACH_JUMP_MIN_DB && rssi >= unlockThresh - APPROACH_JUMP_FLOOR_DB)
        )
        val near = dist < NEAR_DIST_M || smoothed >= unlockThresh - 10 || rawApproachingNear
        // Outside a new connection or a pending action, STILL normally sleeps in idleUntilWalking.
        //   NEAR (< 6 m, engaged): wakelock HELD. Poll eases 200 → 500 → 1000 ms the longer you hold
        //     the same distance (within NEAR_STILL_BAND_M); any real move resets it to 200 ms.
        //   FAR (≥ 6 m) + walking: wakelock HELD for the whole walk, polling at dist / walking-speed
        //     (capped) - walking with the car in range is exactly when an unlock or a walk-away lock is
        //     about to be needed. With NO sensor we can't tell walking from still, so we fall back to
        //     blind walk-time polling with the wakelock held (degraded path).
        if (near) {
            _wakeLockNeeded.value = true
            farAsleep = false
            val nref = nearRefDist
            if (nref == null || kotlin.math.abs(dist - nref) > NEAR_STILL_BAND_M) { nearRefDist = dist; nearStillSinceMs = now }
            val stillFor = now - nearStillSinceMs
            nextIntervalMs = when {
                stillFor >= NEAR_EASE_SLOW_MS -> MONITOR_NEAR_SLOW_MS
                stillFor >= NEAR_EASE_MID_MS  -> MONITOR_NEAR_MID_MS
                else                          -> MONITOR_FAST_MS
            }
        } else {
            nearRefDist = null
            when {
                idleApproach -> {
                    _wakeLockNeeded.value = true
                    nextIntervalMs = MONITOR_NEAR_MID_MS
                }
                !motion.hasSource -> {
                    // No sensor to wake us: keep the wakelock; poll the blind walk-time formula (or the
                    // 30 s ceiling once RSSI says we've been steady for a while). Degraded path.
                    _wakeLockNeeded.value = true; farAsleep = false
                    nextIntervalMs = if (steady) MONITOR_STILL_NOSENSOR_MS else blindInterval(dist)
                }
                motion.state.value == MotionMonitor.Motion.MOVING -> {
                    // Walking with the car in range: approach / walk-away. Poll at dist / walking-speed
                    // capped at MONITOR_APPROACH_MAX_MS so we never sleep 3 s through a brisk walk-in
                    // or miss a marginal link drop.
                    _wakeLockNeeded.value = true; farAsleep = false
                    nextIntervalMs = (dist / WALK_SPEED_MPS * 1000.0).toLong()
                        .coerceIn(MONITOR_APPROACH_MIN_MS, MONITOR_APPROACH_MAX_MS)
                }
                motion.requiresMotionFallback && armedUnlocked -> {
                    _wakeLockNeeded.value = true
                    farAsleep = false
                    nextIntervalMs = MONITOR_NEAR_MID_MS
                }
                else -> {
                    // Sensor not yet reporting (UNKNOWN): drop the wakelock and sleep until it fires.
                    _wakeLockNeeded.value = false; farAsleep = true
                }
            }
        }
        val nearForZone = cfg.proximityExclusionZones.isNotEmpty() && smoothed >= unlockThresh &&
            ble.state.value == DkBleManager.State.SESSION_READY
        if (!nearForZone) {
            nearZoneJob?.cancel()
            if (zone == Zone.FAR || cfg.proximityExclusionZones.isEmpty()) firstNearZoneSample = true
        } else if (nearZoneJob?.isActive != true && (firstNearZoneSample || now - lastNearZoneCheckMs >= NEAR_ZONE_CHECK_MS)) {
            lastNearZoneCheckMs = now
            val requestFix = firstNearZoneSample && lastEntryLookupMs?.let { tick - it < NEAR_ENTRY_COOLDOWN_MS } != true
            firstNearZoneSample = false
            if (requestFix) lastEntryLookupMs = tick
            val check = if (requestFix) ParkingZoneCheck.NEAR_ENTRY else ParkingZoneCheck.NEAR_SAMPLE
            nearZoneJob = scope.launch { parkedZone(check) }
        }

        val cooling = lastTriggerMs != 0L && tick - lastTriggerMs < ACTION_COOLDOWN_MS
        val ready = ble.state.value == DkBleManager.State.SESSION_READY
        val blocked = handedOver || lockJob?.isActive == true || !ready
        val rawFar = rssi <= lockThresh
        val far = rawFar && smoothed <= lockThresh
        val deepFar = rssi <= lockThresh - DEEP_FAR_OFFSET_DB && smoothed <= lockThresh - DEEP_FAR_OFFSET_DB
        if (far) approachDeferUntil = 0L
        val weaker = minOf(rssi, smoothed)
        val close = weaker >= unlockThresh
        // Tolerate brief RSSI jitter while a walk-away vehicle check, verification, or open-door
        // relock watch is active, but cancel if consecutive readings show the driver genuinely
        // returned to the door (also retiring any prior walk-away's connected-lock follow-up).
        val establishedVin = if (ready) ble.session.establishedVin else null
        val watchingReturn = establishedVin != null && hasActiveRelockWatch(establishedVin)
        val pendingFollowUp = establishedVin?.let(lockFollowUp::connectedLockFor)
        if (blocked || !cfg.phoneLockEnabled) {
            departureCheck?.cancel()
            departureReturnCount = 0
        } else if (departureCheck?.isActive == true || watchingReturn || pendingFollowUp != null) {
            if (close) {
                if (++departureReturnCount >= DEPARTURE_RETURN_SAMPLES) {
                    val cancelledCheck = departureCheck?.isActive == true
                    val stillUnlocked = cancelledCheck || watchingReturn ||
                        (pendingFollowUp != null && pendingFollowUp.verifiedAt == null)
                    departureCheck?.cancel()
                    departureCheck = null
                    departureReturnCount = 0
                    if (watchingReturn) cancelRelockWatch()
                    if (watchingReturn || pendingFollowUp != null) lockFollowUp.cancel()
                    if (stillUnlocked) establishedVin?.let(arrival::restoreDepartureCheck)
                    Logx.d("prox", "${when {
                        cancelledCheck -> "walk-away check"
                        watchingReturn -> "relock watch"
                        else -> "walk-away follow-up"
                    }} cancelled (returned to door, rssi=$smoothed)")
                }
            } else {
                departureReturnCount = 0
            }
        } else {
            departureReturnCount = 0
        }
        if (ready) {
            val vin = ble.session.establishedVin
            if (vin != null) observeSeparateUnlock(vin, walkAwaySession.sample(vin, far), now)
        }
        val atDoor = smoothed >= unlockThresh && (prev == null || rssi >= unlockThresh - 2)
        approachUnlock.observeSignal(
            ready = ready,
            far = smoothed <= lockThresh,
            near = atDoor,
            sampleTickMs = sampleTickMs,
            sampleSeq = sampleSeq,
        )
        val eligible = cfg.phoneUnlockEnabled && !armedUnlocked && !approachUnlock.active
        val entry = if (eligible && !blocked) ble.passiveKeyTarget(cfg)?.let { ble.entryReportsFor(it, cfg)?.value } else null
        var doorConfirmed = false
        if (eligible && !blocked) {
            val walking = motion.hasSource && approachMotion()
            // Keep the existing 3 dB allowance for a key waking just inside the outer band,
            // and decouple from very distant lock sensitivities (e.g. "far" = -84 dBm).
            val outerEdge = maxOf(lockThresh + 3, unlockThresh - 8).coerceAtMost(unlockThresh - 4)
            val outside = if (walking) maxOf(rssi, smoothed) <= outerEdge else far
            // Without a step, require the full far threshold for both raw and
            // filtered readings. A connection already at the door cannot qualify.
            approachPath.observe(tick, now, entry, far = outside, moving = approachMotion(idleApproach),
                near = atDoor, rawNear = rssi >= unlockThresh,
                keepAtDoor = !motion.inVehicle.value && arrival.awaitingSample(tick))
            doorConfirmed = approachPath.observeDoorSignal(
                atDoor = atDoor, far = far, coldPostReset = coldPostReset,
            )
            // Gather the start of a walk before the next distant poll would normally run.
            if (walking && approachPath.samplingStart(tick)) {
                nextIntervalMs = minOf(nextIntervalMs, MONITOR_NEAR_MID_MS)
            }
        } else approachPath.reset()
        val cadence = when {
            near -> "near-${nextIntervalMs}ms"
            farAsleep -> "far-sleep"
            else -> "far-approach-${nextIntervalMs}ms"
        }
        if (cadence != lastCadence) {
            lastCadence = cadence
            Logx.d("prox", "cadence -> $cadence (~${"%.1f".format(dist)}m rssi=$smoothed motion=${motion.state.value} wl=${_wakeLockNeeded.value})")
        }
        if (Logx.isBleEnabled) Logx.d("prox", "rssi=$rssi ema=$smoothed ~${"%.1f".format(dist)}m " +
            "trend=${"%+.1f".format(trend)} zone=$zone armed=$armedUnlocked " +
            "thr(u/l)=$unlockThresh/$lockThresh motion=${motion.state.value} base=${nextIntervalMs}ms door=$unlockThresh")

        val waitingInitialReport = entry == null && discoveryWalk != null
        val deferred = tick < approachDeferUntil
        if (arrival.sample(tick, near = doorConfirmed, far = far, eligible = eligible,
                blocked = blocked || cooling || waitingInitialReport || deferred,
                vin = ble.session.establishedVin.orEmpty())) {
            val path = approachPath.current()
            Logx.d("prox", "approach-unlock check (rssi=$smoothed door=$unlockThresh " +
                "lastFarMs=${path?.let { tick - it.lastFar } ?: "none"} prevZone=$prevZone)")
            startApproachUnlock(path)
            return
        }
        if (arrival.awaitingSample(tick) || approachUnlock.active || departureCheck?.isActive == true) {
            farAsleep = false
            _wakeLockNeeded.value = true
            nextIntervalMs = minOf(nextIntervalMs, MONITOR_NEAR_MID_MS)
        }
        // Extra samples taken while the phone would otherwise sleep are for approach only.
        if (idleApproach) return
        if (blocked || (cooling && !armedUnlocked)) {
            arrival.clearRange()
            return
        }
        // A weak raw reading starts faster sampling. Two-tier signal confirmation (deep-far 1.5 s
        // or edge-far 4 s) must confirm the departure before the authenticated key can lock.
        val departure = arrival.connectedDeparture(
            tick, ble.session.establishedVin, near = close,
            far = far, rawFar = rawFar, cooling = cooling, lockEnabled = cfg.phoneLockEnabled,
            deepFar = deepFar,
        )
        if (departure == null) {
            val next = if (arrival.awaitingDepartureRearm && (far || rawFar)) {
                minOf(nextIntervalMs, MONITOR_NEAR_MID_MS)
            } else {
                arrival.quietReadDelayMs(tick, nextIntervalMs)
            }
            if (next < nextIntervalMs && arrival.probingDeparture(tick)) Logx.d("prox", "possible walk-away, next=${next}ms")
            nextIntervalMs = next
            if (arrival.probingDeparture(tick) || (motion.requiresMotionFallback && armedUnlocked)) {
                farAsleep = false
                _wakeLockNeeded.value = true
            }
            return
        }
        walkAwaySession.noteDeparture(departure.vin)
        Logx.d("prox", "walk-away detected (rssi=$smoothed, check vehicle=${departure.needsReport})")
        if (!departure.needsReport) {
            startLockLoop("walk-away-lock", departure.vin, openReturnWindow = true)
        } else {
            checkConnectedDeparture(departure.vin)
        }
    }

    /** Leaving after a drive or another key's unlock. Runs one parked-car check to completion
     * once sustained far readings confirm departure. A disconnect has its own independent handler. */
    private fun checkConnectedDeparture(vin: String) {
        val target = ParkingTarget.from(store.current(), requireZones = false) ?: return
        if (target.vin != vin || !lockEnabled(vin) || departureCheck?.isActive == true) return
        nextIntervalMs = minOf(nextIntervalMs, MONITOR_NEAR_MID_MS)
        farAsleep = false
        _wakeLockNeeded.value = true
        departureReturnCount = 0
        departureCheck = scope.launch {
            val response = refreshForKeyAction(vin)
            if (skipForExclusionZone("walk-away check")) {
                history.begin(vin, Trigger.WALK_AWAY)?.finish(Outcome.EXCLUDED)
                return@launch
            }
            val selected = store.current()
            if (!isActive || parkedInside.value || rpaBusy() || !selected.phoneLockEnabled ||
                ParkingTarget.from(selected, requireZones = false) != target ||
                ble.state.value != DkBleManager.State.SESSION_READY || ble.session.establishedVin != vin ||
                approachUnlock.active || armedUnlocked || arrival.waitingForDeparture || handedOver ||
                lockJob?.isActive == true) return@launch
            val now = System.currentTimeMillis()
            val state = ApproachVehicleCheck.departureState(vin, response, proximitySnapshot.value, now,
                lastLockAt = lockFollowUp.connectedLockFor(vin)?.acceptedAt)
            val reportAt = response?.status?.updateTime ?: now
            val cloudLock = response?.status?.walkAwayLockState(0L, now)
            val stillOpen = if (state == ApproachVehicleCheck.State.UNLOCKED && cloudLock != null) {
                updateUnresolvedOpenPanels(vin, cloudLock, reportAt)
            } else emptySet()
            if (state == ApproachVehicleCheck.State.DOOR_OPEN || stillOpen.isNotEmpty()) {
                if (hasActiveRelockWatch(vin)) {
                    Logx.d("prox", "walk-away deferred (DOOR_OPEN) - relock watch already active")
                    return@launch
                }
                val baseOpen = cloudLock ?: LockState(locked = false, openParts = listOf("door"))
                val trackedOpen = updateUnresolvedOpenPanels(vin, baseOpen, reportAt)
                val openParts = (baseOpen.openParts + trackedOpen).distinct().ifEmpty { listOf("door") }
                val openState = baseOpen.copy(openParts = openParts)
                Logx.w("prox", "walk-away deferred (DOOR_OPEN: ${openState.openParts.joinToString()}) -> watch-and-relock")
                arrival.onDeparture()
                sentryArmedThisLock = false
                val departure = lockFollowUp.forDeparture(monitorJob ?: return@launch)
                val connected = lockFollowUp.beginConnectedLock(vin)
                connected.watchingDoors = true
                val activity = history.begin(vin, Trigger.WALK_AWAY)
                val since = response?.status?.updateTime ?: now
                startRelockWatch("walk-away-lock", vin, openState, since, departure, activity, connected)
                return@launch
            }
            if (state != ApproachVehicleCheck.State.UNLOCKED) {
                history.begin(vin, Trigger.WALK_AWAY)?.finish(state.skipReason())
                val age = response?.status?.updateTime?.let { now - it }
                Logx.d("prox", "walk-away skipped ($state, report age ms=$age)")
                if (state == ApproachVehicleCheck.State.PARKED_LOCKED) {
                    clearUnresolvedOpenPanels(vin)
                    // Confirmed parked and locked while away from the door: release any prior
                    // departure hold so the next walk back can approach-unlock normally.
                    if (_state.value.zone != Zone.NEAR) arrival.onDeparture()
                } else if (state == ApproachVehicleCheck.State.IN_USE) {
                    clearUnresolvedOpenPanels(vin)
                } else {
                    showUnconfirmedLock(vin, now)
                }
                return@launch
            }
            clearUnresolvedOpenPanels(vin)
            arrival.onDeparture()
            sentryArmedThisLock = false
            startLockLoop("walk-away-lock", vin, openReturnWindow = true)
        }
    }

    private fun approachMotion(allowStill: Boolean = false) = !motion.inVehicle.value &&
        (!motion.hasSource || motion.state.value == MotionMonitor.Motion.MOVING || allowStill)

    /** One attempt per observed approach. A reconnect must establish its own
     * locked, distant-to-near path before it can cause another unlock. */
    private fun startApproachUnlock(evidence: ApproachPath.Evidence?) {
        val owner = store.current()
        val targetVin = owner.vin.takeIf { it.isNotBlank() } ?: return
        val key = ble.passiveKeyTarget(owner) ?: return
        val reports = ble.entryReportsFor(key, owner) ?: return
        val session = ble.session as? RealDkSession ?: return
        approachUnlock.start(scope, targetVin) {
            val attempt = history.begin(targetVin, Trigger.APPROACH)
            coroutineContext.job.invokeOnCompletion {
                attempt?.finish(when {
                    attempt.sent -> Outcome.NO_REPLY
                    parkedInside.value -> Outcome.EXCLUDED
                    else -> Outcome.INTERRUPTED
                })
            }
            val vehicle = ApproachVehicleCheck(targetVin, evidence)
            val started = android.os.SystemClock.elapsedRealtime()
            val startedAt = System.currentTimeMillis()
            var waitingSince: Long? = null
            // When only speed is missing, the current Bluetooth lock is still
            // usable until it expires. A stale lock needs a new confirmation.
            val initialLockFresh = reports.value?.lock?.freshAt(startedAt) == true
            fun remaining() = APPROACH_REPORT_WAIT_MS - (android.os.SystemClock.elapsedRealtime() - started)
            fun checkVehicle(stage: Stage): UnlockState {
                val selected = store.current()
                if (!isActive || !approachUnlock.wanted || !selected.phoneUnlockEnabled ||
                    ble.session !== session || ble.session.establishedVin != targetVin ||
                    ble.state.value != DkBleManager.State.SESSION_READY || ble.entryReportsFor(key, selected) !== reports ||
                    handedOver || lockJob?.isActive == true || parkedInside.value || rpaBusy()) return UnlockState.UNAVAILABLE
                if (waitingSince != null && remaining() <= 0) return UnlockState.STALE
                val now = System.currentTimeMillis()
                val snap = proximitySnapshot.value
                recentMotion.observe(snap, now)
                return vehicle.state(stage, reports.value, snap, approachMotion(evidence?.reachedDoor == true),
                    now, android.os.SystemClock.elapsedRealtime(), waitingSince.takeUnless { initialLockFresh },
                    recentMotionAt = recentMotion.recentMotionAt(targetVin, now),
                    bleLockedThroughout = session.walkAwayReadingsFor(key)?.lockedThroughout == true)
            }

            fun canUnlock(status: UnlockState): Boolean {
                // Only defer transient failures BEFORE the 10 s status wait timed out. A full
                // 10 s wait timing out ends this attempt so a much later dashboard update cannot
                // unexpectedly unlock without a fresh approach.
                val canDefer = waitingSince == null && evidence != null && reports.value?.let {
                    evidence.matches(it, android.os.SystemClock.elapsedRealtime())
                } == true
                if (arrival.permitsUnlock(targetVin, status, hasApproachEvidence = canDefer)) return true
                val deferred = canDefer && status in setOf(
                    UnlockState.STALE, UnlockState.INCOMPLETE, UnlockState.UNAVAILABLE,
                    UnlockState.MOTION_BLOCKED, UnlockState.WAITING_FOR_STATUS,
                )
                if (deferred) {
                    approachDeferUntil = android.os.SystemClock.elapsedRealtime() + APPROACH_DEFER_COOLDOWN_MS
                    Logx.d("prox", "approach-unlock deferred ($status); keeping approach armed for retry")
                } else {
                    approachPath.reset()
                    Logx.d("prox", "approach-unlock skipped ($status); waiting for departure")
                }
                // The first report may already be unlocked, with no observed state transition.
                attempt?.finish(if (parkedInside.value) Outcome.EXCLUDED else status.skipReason())
                if (status == UnlockState.UNLOCKED) onAlreadyUnlocked(targetVin)
                return false
            }

            suspend fun checkZoneAndVehicle(): UnlockState {
                if (skipForExclusionZone("approach-unlock", ParkingZoneCheck.APPROACH)) {
                    attempt?.finish(Outcome.EXCLUDED)
                    return UnlockState.UNAVAILABLE
                }
                // A lookup can replace the dashboard reading or outlast its remaining validity.
                return checkVehicle(Stage.RECHECK)
            }

            var status = checkVehicle(Stage.CHECK)
            if (status.confirmsApproach) status = checkZoneAndVehicle()
            if (status == UnlockState.WAITING_FOR_STATUS) {
                waitingSince = startedAt
                val updates = combine(reports, ble.state, motion.inVehicle, store.config, proximitySnapshot) { _, _, _, _, _ ->
                    checkVehicle(Stage.RECHECK)
                }
                // A connected 009 can stay silent until the lock actually changes. Request
                // one status read and let either source satisfy the original deadline.
                // Only the combined checks above can authorize a subsequent proximity check.
                val refresh = launch {
                    Logx.d("prox", "approach: checking speed and lock status")
                    val response = catchingFailure { refreshForKeyAction(targetVin) }.getOrNull()
                    val age = response?.status?.updateTime?.let { System.currentTimeMillis() - it }
                    Logx.d("prox", "approach status read: report age ms=${age ?: "unavailable"}")
                }
                status = try {
                    approachUnlock.awaitStatus(remaining(), updates)
                } finally {
                    refresh.cancel()
                }
                Logx.d("prox", "approach status wait ended ($status) after ${APPROACH_REPORT_WAIT_MS - remaining()}ms")
                if (!approachUnlock.wanted) return@start
                if (status.confirmsApproach) {
                    // Drain any pre-report buffered RSSI and immediately initiate a fresh
                    // post-report read right now so the very next monitor tick receives a
                    // guaranteed post-report measurement without wasting a full poll interval.
                    val reportDoneTick = android.os.SystemClock.elapsedRealtime()
                    val minSeq = ble.reprimeRemoteRssi()
                    motionWake?.complete(Unit)
                    if (!approachUnlock.awaitReturnSignal(
                            remaining(),
                            afterReport = true,
                            minTickMs = reportDoneTick,
                            minSeq = minSeq,
                        )) {
                        if (approachUnlock.wanted) canUnlock(UnlockState.NO_APPROACH)
                        return@start
                    }
                    status = withTimeoutOrNull(remaining()) { checkZoneAndVehicle() } ?: UnlockState.STALE
                }
            }
            if (!canUnlock(status)) return@start
            val signalWait = if (waitingSince == null) NEAR_SAMPLE_WAIT_MS else remaining()
            if (!approachUnlock.stillNear && !approachUnlock.awaitReturnSignal(signalWait)) {
                attempt?.finish(Outcome.NO_APPROACH)
                return@start
            }

            var sentAt = 0L
            suspend fun sendUnlockOnce(): ControlResult? = catchingFailure {
                session.unlockOnApproach(targetVin, UNLOCK_ACK_TIMEOUT_MS) {
                    if (!approachUnlock.stillNear || !canUnlock(checkVehicle(Stage.BEFORE_SEND))) false
                    else {
                        arrival.onUnlockAttempted(targetVin)
                        approachPath.reset()
                        cancelRelockWatch()
                        lockFollowUp.cancel()
                        Logx.d("ctl", "event=COMMAND_REQUEST source=APPROACH action=UNLOCK transport=bluetooth")
                        sentAt = System.currentTimeMillis()
                        attempt?.sent = true
                        true
                    }
                }
            }.getOrDefault(ControlResult.WRITE_FAILED)

            var result = sendUnlockOnce() ?: return@start
            currentCoroutineContext().ensureActive()
            if ((result == ControlResult.NO_RESPONSE || result == ControlResult.WRITE_FAILED) &&
                approachUnlock.stillNear && ble.state.value == DkBleManager.State.SESSION_READY) {
                Logx.w("prox", "unlock attempt -> $result; retrying once over Bluetooth")
                result = sendUnlockOnce() ?: return@start
                currentCoroutineContext().ensureActive()
            }
            if ((result == ControlResult.NO_RESPONSE || result == ControlResult.WRITE_FAILED) &&
                approachUnlock.wanted && !handedOver && !parkedInside.value && !rpaBusy()) {
                Logx.w("prox", "unlock attempt -> $result twice (stale session); resetting Bluetooth link once")
                recoveringApproachLink = true
                try {
                    walkAwaySession.takeDrop()
                    resetLink()
                } finally {
                    recoveringApproachLink = false
                }
                currentCoroutineContext().ensureActive()
                val recoveredSession = ble.session as? RealDkSession
                val selected = store.current()
                val recoveredReports = ble.entryReportsFor(key, selected)
                if (approachUnlock.wanted && !handedOver && !parkedInside.value && !rpaBusy() &&
                    selected.phoneUnlockEnabled && !motion.inVehicle.value &&
                    ble.state.value == DkBleManager.State.SESSION_READY &&
                    recoveredSession != null && recoveredSession.establishedVin == targetVin &&
                    recoveredReports != null) {
                    val freshEntry = recoveredReports.value
                        ?: withTimeoutOrNull(RECOVERY_STATUS_WAIT_MS) { recoveredReports.first { it != null } }
                    val lockedThroughout = recoveredSession.walkAwayReadingsFor(key)?.lockedThroughout == true
                    val freshLocked = lockedThroughout && freshEntry?.lock?.let {
                        it.locked && it.freshAt(System.currentTimeMillis())
                    } == true
                    val stillClose = freshLocked &&
                        approachUnlock.awaitReturnSignal(NEAR_SAMPLE_WAIT_MS, afterReport = true)
                    if (stillClose && !skipForExclusionZone("approach-unlock recovery", ParkingZoneCheck.APPROACH)) {
                        val recoveredAt = android.os.SystemClock.elapsedRealtime()
                        val recoveredFirst = freshEntry.firstLockedReading
                        val recoveredEvidence = recoveredFirst?.let {
                            ApproachPath.Evidence(it, recoveredAt).apply { reachedDoor = true }
                        }
                        val recoveredCheck = ApproachVehicleCheck(targetVin, recoveredEvidence)
                        val recoveredResult = catchingFailure {
                            recoveredSession.unlockOnApproach(targetVin, UNLOCK_ACK_TIMEOUT_MS) {
                                val latestCfg = store.current()
                                val valid = isActive && approachUnlock.stillNear && latestCfg.phoneUnlockEnabled &&
                                    ble.session === recoveredSession && recoveredSession.establishedVin == targetVin &&
                                    ble.state.value == DkBleManager.State.SESSION_READY &&
                                    ble.entryReportsFor(key, latestCfg) === recoveredReports &&
                                    recoveredSession.walkAwayReadingsFor(key)?.lockedThroughout == true &&
                                    !handedOver && lockJob?.isActive != true && !parkedInside.value && !rpaBusy()
                                if (!valid) false else {
                                    val now = System.currentTimeMillis()
                                    val snap = proximitySnapshot.value
                                    recentMotion.observe(snap, now)
                                    val st = recoveredCheck.state(
                                        Stage.BEFORE_SEND, recoveredReports.value, snap,
                                        approachMotion(allowStill = true), now,
                                        android.os.SystemClock.elapsedRealtime(),
                                        recentMotionAt = recentMotion.recentMotionAt(targetVin, now),
                                    )
                                    val effective = if (st == UnlockState.CLOUD_LOCKED) UnlockState.STALE else st
                                    if (!canUnlock(effective)) false else {
                                        cancelRelockWatch()
                                        lockFollowUp.cancel()
                                        Logx.d("ctl", "event=COMMAND_REQUEST source=APPROACH action=UNLOCK transport=bluetooth recovery=reset")
                                        sentAt = System.currentTimeMillis()
                                        attempt?.sent = true
                                        true
                                    }
                                }
                            }
                        }.getOrDefault(ControlResult.WRITE_FAILED) ?: return@start
                        currentCoroutineContext().ensureActive()
                        result = recoveredResult
                    }
                }
            }
            attempt?.finish(when (result) {
                ControlResult.CONFIRMED -> Outcome.UNLOCK_ACCEPTED
                ControlResult.REJECTED -> Outcome.REJECTED
                ControlResult.NO_RESPONSE -> Outcome.NO_REPLY
                ControlResult.WRITE_FAILED -> Outcome.WRITE_FAILED
            })
            Logx.d("prox", "unlock attempt -> $result")
            _state.value = _state.value.copy(lastAction = "unlock · $result")
            if (result == ControlResult.CONFIRMED) {
                clearUnresolvedOpenPanels(targetVin)
                arrival.onUnlockConfirmed(targetVin, sentAt)
                unconfirmedAlert = null
                clearLockAlert()
                sentryArmedThisLock = false
                onApproachUnlock(targetVin, sentAt)
                recordAcceptedKeyAction()
            }
        }
    }

    /**
     * Confirmed-lock loop (walk-away). Locking is MORE important than unlocking — we must never leave the
     * car open — so this is at least as aggressive: it retries the BLE lock reading the car's actual
     * answer ([DkSession.control]) up to MAX_LOCK_ATTEMPTS, reconnecting the known device between failures.
     * If BLE still won't confirm (link genuinely gone because you walked out of range), it falls back to a
     * CLOUD lock so the car locks regardless. Runs to completion — unlike unlock there's nothing to cancel.
     */
    private fun startLockLoop(reason: String, vin: String, openReturnWindow: Boolean = false) {
        if (lockJob?.isActive == true) return
        // Gated on the user's "Auto-lock on walk-away" sub-flag: with it off we never auto-lock over BLE.
        // (The out-of-range cloud backstop is gated the same way in [cloudLockSafetyNet].)
        if (!lockEnabled(vin)) {
            Logx.d("prox", "$reason: auto-lock-on-walk-away disabled - not locking")
            return
        }
        // A pending unlock or open-door watch is now superseded by a fresh lock loop.
        approachUnlock.cancel()
        cancelRelockWatch()
        val departure = lockFollowUp.forDeparture(monitorJob ?: return)
        val connected = if (openReturnWindow) lockFollowUp.beginConnectedLock(vin) else null
        val activity = history.begin(vin, if (openReturnWindow) Trigger.WALK_AWAY else Trigger.LINK_LOSS)
        lockJob = scope.launch(departure) {
            if (skipForExclusionZone(reason)) { activity?.finish(Outcome.EXCLUDED); return@launch }
            if (openReturnWindow) _walkAwayLocked.tryEmit(Unit)
            lastTriggerMs = android.os.SystemClock.elapsedRealtime()   // start the action cooldown
            var sentAt = System.currentTimeMillis()
            var confirmed = false
            var attempt = 0
            while (isActive && attempt < MAX_LOCK_ATTEMPTS) {
                attempt++
                if (ble.state.value != DkBleManager.State.SESSION_READY &&
                    !awaitState(setOf(DkBleManager.State.SESSION_READY), LOCK_SESSION_WAIT_MS)) {
                    // No live session this round — kick a reconnect to the known car and try the next attempt.
                    if (!ble.reconnectLast(background = true)) runCatching { ble.connect(null, background = true) }
                    continue
                }
                if (skipForExclusionZone(reason)) { activity?.finish(Outcome.EXCLUDED); return@launch }
                if (!lockEnabled(vin)) return@launch
                sentAt = System.currentTimeMillis()
                Logx.d("ctl", "event=COMMAND_REQUEST source=WALK_AWAY action=LOCK transport=bluetooth attempt=$attempt")
                val r = catchingFailure { ble.session.control(DkProtocol.CTRL_LOCK, LOCK_ACK_TIMEOUT_MS, expectedVin = vin) }
                    .getOrDefault(ControlResult.WRITE_FAILED)
                Logx.d("prox", "$reason: BLE lock attempt #$attempt -> $r")
                if (r == ControlResult.CONFIRMED) { confirmed = true; break }
                resetLink()   // write-fail / no-response / reject → clear the wedge and retry
                delay(LOCK_RETRY_DELAY_MS)
            }
            if (!confirmed) {
                if (skipForExclusionZone("$reason cloud fallback")) {
                    activity?.finish(Outcome.EXCLUDED)
                    return@launch
                }
                Logx.w("prox", "$reason: BLE lock unconfirmed after $attempt attempts - falling back to CLOUD lock")
                if (!lockEnabled(vin)) return@launch
                sentAt = System.currentTimeMillis()
                Logx.d("ctl", "event=COMMAND_REQUEST source=WALK_AWAY action=LOCK transport=cloud")
                val cloud = catchingFailure { cloudLock(vin) }.getOrDefault(false)
                Logx.d("prox", "$reason: cloud lock -> ${if (cloud) "ok" else "FAILED"}")
                if (cloud) {
                    _state.value = _state.value.copy(lastAction = "$reason · cloud-locked (verifying)")
                    connected?.acceptedAt = sentAt
                    connected?.cloudAccepted = true
                    val verification = verifyLockThenArm(reason, vin, sentAt, departure, activity, connected)
                    connected?.verification = verification
                } else {
                    activity?.finish(Outcome.LOCK_UNCONFIRMED)
                    if (lockEnabled(vin)) showUnconfirmedLock(vin, sentAt)
                    _state.value = _state.value.copy(lastAction = "$reason · lock unconfirmed")
                }
            } else {
                // BLE said CONFIRMED, but that is only "command received/acted" - verify it actually locked
                // (a door left open lets the lock confirm while the car stays open), then arm Sentry.
                _state.value = _state.value.copy(lastAction = "$reason · locked (verifying)")
                connected?.acceptedAt = sentAt
                val verification = verifyLockThenArm(reason, vin, sentAt, departure, activity, connected)
                connected?.verification = verification
            }
            lockJob = null
        }
    }

    /** Fire the walk-away-locked hook (auto-Sentry) once, fire-and-forget on its own job so a slow
     *  cloud call can't stall the lock loop. The hook itself is a no-op unless the user opted in. */
    private fun fireWalkAwayLocked(reason: String, vin: String) {
        // De-dupe: arm Sentry at most once per locked episode. Without this, every link-drop /
        // cloud-safety-net "already locked" pass / re-lock at the same spot re-armed Sentry and spammed a
        // notification. Cleared only when the car is next unlocked (see [startUnlockLoop]).
        if (unconfirmedAlert?.first == vin) {
            unconfirmedAlert = null
            clearLockAlert()
        }
        if (sentryArmedThisLock) {
            Logx.d("prox", "$reason: Sentry already armed for this lock - not re-arming")
            return
        }
        sentryArmedThisLock = true
        scope.launch(lockFollowUp.forDeparture(monitorJob ?: return)) {
            if (!lockEnabled(vin)) return@launch
            catchingFailure { onWalkAwayLocked(vin) }
                .onFailure { Logx.w("prox", "$reason: walk-away-locked hook failed: ${it.message}") }
        }
    }

    private fun lockEnabled(vin: String): Boolean {
        val config = store.current()
        return !handedOver && !rpaBusy() && config.phoneLockEnabled && walkAwayVinMatches(vin, config.vin)
    }

    private fun verifyLockThenArm(
        reason: String, vin: String, sentAt: Long, departure: Job, activity: AutomaticKeyHistory.Attempt?,
        connected: WalkAwayFollowUp.ConnectedLock? = null,
    ): Job {
        // The first BLE attempt may have been several seconds before the accepted lock.
        recordAcceptedKeyAction()
        return scope.launch(departure) {
            var st = cloudLockState(vin, sentAt)
            for (delayMs in listOf(1_500L, 3_000L, 5_000L)) {
                if (st != null || !lockEnabled(vin)) break
                delay(delayMs)
                st = cloudLockState(vin, sentAt)
            }
            ensureActive()
            if (!lockEnabled(vin)) return@launch
            when {
                st == null -> {
                    activity?.finish(Outcome.LOCK_UNCONFIRMED)
                    Logx.w("prox", "$reason: lock accepted, no current vehicle report")
                    _state.value = _state.value.copy(lastAction = "$reason · lock unconfirmed")
                    showUnconfirmedLock(vin, sentAt)
                }
                st.locked -> {
                    clearUnresolvedOpenPanels(vin)
                    activity?.finish(Outcome.LOCK_VERIFIED)
                    connected?.verifiedAt = System.currentTimeMillis()
                    Logx.d("prox", "$reason: lock verified LOCKED")
                    _state.value = _state.value.copy(lastAction = "$reason · locked ✓")
                    fireWalkAwayLocked(reason, vin)
                }
                st.inUse || motion.inVehicle.value -> {
                    clearUnresolvedOpenPanels(vin)
                    if (connected != null) lockFollowUp.finishConnectedLock(connected)
                    activity?.finish(Outcome.IN_USE)
                    Logx.d("prox", "$reason: vehicle in use during lock verify - skipping relock")
                }
                ble.state.value == DkBleManager.State.SESSION_READY &&
                    ble.session.establishedVin == vin && _state.value.zone == Zone.NEAR -> {
                    if (connected != null) lockFollowUp.finishConnectedLock(connected)
                    arrival.restoreDepartureCheck(vin)
                    Logx.d("prox", "$reason: driver returned near car during lock verify - skipping relock")
                }
                else -> {
                    Logx.w("prox", "$reason: verify says NOT locked (open: ${st.openParts.joinToString().ifEmpty { "none" }}) -> watch-and-relock")
                    connected?.watchingDoors = true
                    startRelockWatch(reason, vin, st, sentAt, departure, activity, connected)
                }
            }
        }
    }

    /**
     * Watch-and-relock (bounded [RELOCK_WATCH_MS]). Warns the user the car didn't lock and, while a door is
     * open, waits for it to close; once nothing is open it re-issues a lock (BLE if a session is up, else
     * cloud) and re-verifies. On success it clears the warning and arms Sentry; on timeout it leaves a
     * "still open" warning and does NOT arm. Single-flight. Holds a wakelock so the polls fire screen-off.
     */
    private fun hasActiveRelockWatch(vin: String) =
        relockWatch?.let { it.vin == vin && it.job.isActive } == true

    private fun updateUnresolvedOpenPanels(vin: String, state: LockState, observedAt: Long = System.currentTimeMillis()): Set<String> {
        if (state.locked || state.inUse) {
            clearUnresolvedOpenPanels(vin)
            return emptySet()
        }
        val pending = unresolvedOpenPanels.getOrPut(vin) { linkedSetOf() }
        pending += state.openParts
        pending.removeAll { part -> part !in state.openParts && part !in state.unknownParts }
        if (pending.isEmpty()) {
            clearUnresolvedOpenPanels(vin)
        } else {
            unresolvedOpenAt[vin] = maxOf(unresolvedOpenAt[vin] ?: 0L, observedAt)
        }
        return pending.toSet()
    }

    private fun startRelockWatch(
        reason: String, vin: String, initial: LockState, sentAt: Long,
        verification: Job, activity: AutomaticKeyHistory.Attempt?,
        connected: WalkAwayFollowUp.ConnectedLock? = null,
    ) {
        if (!verification.isActive || relockWatch?.job?.isActive == true) return
        if (initial.inUse || motion.inVehicle.value) {
            clearUnresolvedOpenPanels(vin)
            if (connected != null) lockFollowUp.finishConnectedLock(connected)
            activity?.finish(Outcome.IN_USE)
            clearLockAlert()
            Logx.d("prox", "$reason: vehicle in use before watch start - skipping relock")
            return
        }
        val id = java.util.UUID.randomUUID().toString()
        val retryJob = scope.launch(verification, start = CoroutineStart.LAZY) {
            val wl = acquireRelockWakelock()
            try {
                unconfirmedAlert = null
                val initialPending = updateUnresolvedOpenPanels(vin, initial, sentAt)
                val initialEffective = if (initialPending.size > initial.openParts.size) {
                    initial.copy(openParts = (initial.openParts + initialPending).distinct())
                } else initial
                activity?.report(if (initialEffective.anyOpen) Outcome.DOOR_OPEN else Outcome.STILL_UNLOCKED)
                notifyNotLocked(initialEffective, id)
                _state.value = _state.value.copy(
                    lastAction = "$reason · not locked (${initialEffective.openParts.joinToString().ifEmpty { "retrying" }})")
                val deadline = android.os.SystemClock.elapsedRealtime() + RELOCK_WATCH_MS
                var since = sentAt
                // Track previously open panels until explicitly confirmed closed (not merely missing/unknown).
                val pendingOpen = initialPending.toMutableSet()
                var st: LockState? = initialEffective
                while (isActive && android.os.SystemClock.elapsedRealtime() < deadline) {
                    if (!lockEnabled(vin)) { clearLockAlert(); return@launch }
                    if (st?.inUse == true || motion.inVehicle.value) {
                        Logx.d("prox", "$reason: vehicle in use (watch) - aborting relock")
                        clearUnresolvedOpenPanels(vin)
                        if (connected != null) lockFollowUp.finishConnectedLock(connected)
                        activity?.finish(Outcome.IN_USE)
                        clearLockAlert()
                        return@launch
                    }
                    val retry = st?.anyOpen == false && pendingOpen.isEmpty()
                    if (skipForExclusionZone("$reason relock")) {
                        if (connected != null) lockFollowUp.finishConnectedLock(connected)
                        activity?.finish(Outcome.EXCLUDED)
                        notifyLockAlert("Auto-lock paused", "Lock the car manually if needed.", null)
                        return@launch
                    }
                    if (retry) {
                        val attemptedAt = System.currentTimeMillis()
                        // A failed write is not a new confirmation boundary. Never
                        // retry blindly when the next read is unavailable.
                        if (relock(reason, vin)) since = attemptedAt
                        else notifyLockAlert("Lock unconfirmed", "Checking the car before trying again.", id)
                    }
                    if (withTimeoutOrNull(RELOCK_POLL_MS) { motion.inVehicle.first { it } } == true) {
                        Logx.d("prox", "$reason: in-vehicle motion detected (watch) - aborting relock")
                        clearUnresolvedOpenPanels(vin)
                        if (connected != null) lockFollowUp.finishConnectedLock(connected)
                        activity?.finish(Outcome.IN_USE)
                        clearLockAlert()
                        return@launch
                    }
                    st = cloudLockState(vin, since)
                    ensureActive()
                    if (!lockEnabled(vin)) { clearLockAlert(); return@launch }
                    if (st == null) continue
                    if (st.inUse || motion.inVehicle.value) {
                        Logx.d("prox", "$reason: vehicle now in use (watch) - aborting relock")
                        clearUnresolvedOpenPanels(vin)
                        if (connected != null) lockFollowUp.finishConnectedLock(connected)
                        activity?.finish(Outcome.IN_USE)
                        clearLockAlert()
                        return@launch
                    }
                    if (st.locked) {
                        Logx.d("prox", "$reason: car now LOCKED (watch) - done")
                        clearUnresolvedOpenPanels(vin)
                        connected?.apply {
                            watchingDoors = false
                            acceptedAt = since
                            verifiedAt = System.currentTimeMillis()
                        }
                        unconfirmedAlert = null
                        activity?.finish(Outcome.LOCK_VERIFIED)
                        notifyLocked()
                        _state.value = _state.value.copy(lastAction = "$reason · locked ✓ (after retry)")
                        fireWalkAwayLocked(reason, vin)
                        return@launch
                    }
                    val current = st
                    val updated = updateUnresolvedOpenPanels(vin, current, System.currentTimeMillis())
                    pendingOpen.clear()
                    pendingOpen += updated
                    val effectiveOpen = (current.openParts + pendingOpen).distinct()
                    st = if (effectiveOpen.size != current.openParts.size) current.copy(openParts = effectiveOpen) else current
                    notifyNotLocked(st, id)   // update which parts are still open
                }
                Logx.w("prox", "$reason: still not locked after ${RELOCK_WATCH_MS / 60_000} min - giving up")
                if (st == null) {
                    activity?.finish(Outcome.LOCK_UNCONFIRMED)
                    showUnconfirmedLock(vin, since)
                    _state.value = _state.value.copy(lastAction = "$reason · lock unconfirmed")
                    return@launch
                }
                activity?.finish(if (st.anyOpen) Outcome.DOOR_OPEN else Outcome.STILL_UNLOCKED)
                notifyGaveUp(st)
                _state.value = _state.value.copy(
                    lastAction = "$reason · NOT LOCKED (${st.openParts.joinToString().ifEmpty { "open" }}) ✗")
            } finally {
                releaseSafetyWakelock(wl)
                if (relockWatch?.id == id) {
                    relockWatch = null
                    if (!isActive) clearLockAlert()
                }
            }
        }
        relockWatch = RelockWatch(id, vin, retryJob)
        retryJob.start()
    }

    /** Try BLE and then cloud. Return false if an exclusion zone stops the retry. */
    private suspend fun relock(reason: String, vin: String): Boolean {
        currentCoroutineContext().ensureActive()
        if (!lockEnabled(vin) || motion.inVehicle.value) return false
        val bleOk = ble.state.value == DkBleManager.State.SESSION_READY &&
            catchingFailure {
                Logx.d("ctl", "event=COMMAND_REQUEST source=RELOCK action=LOCK transport=bluetooth")
                ble.session.control(DkProtocol.CTRL_LOCK, LOCK_ACK_TIMEOUT_MS, expectedVin = vin)
            }.getOrNull() == ControlResult.CONFIRMED
        currentCoroutineContext().ensureActive()
        if (bleOk) {
            recordAcceptedKeyAction()
            Logx.d("prox", "$reason: relock via BLE -> confirmed")
            return true
        }
        if (skipForExclusionZone("$reason relock fallback") || !lockEnabled(vin) || motion.inVehicle.value) return false
        currentCoroutineContext().ensureActive()
        Logx.d("ctl", "event=COMMAND_REQUEST source=RELOCK action=LOCK transport=cloud")
        val cloud = catchingFailure { cloudLock(vin) }.getOrDefault(false)
        if (cloud) recordAcceptedKeyAction()
        Logx.d("prox", "$reason: relock via cloud -> ${if (cloud) "ok" else "FAILED"}")
        return cloud
    }

    private suspend fun skipForExclusionZone(action: String, check: ParkingZoneCheck = ParkingZoneCheck.DECISION): Boolean {
        currentCoroutineContext().ensureActive()
        if (parkedInside.value) return true
        nearZoneJob?.join()
        val skip = shouldSkipProximityAction(parkedZone(check))
        if (skip) Logx.d("prox", "$action: skipped because the car is parked in an exclusion zone")
        return skip
    }

    private fun showUnconfirmedLock(vin: String, since: Long) {
        unconfirmedAlert = vin to since
        notifyLockAlert("Lock unconfirmed", "Check the car’s lock status.", null)
    }

    private fun notifyNotLocked(st: LockState, id: String) {
        val parts = st.openParts.joinToString(", ")
        val message = if (st.openParts.isEmpty()) "Trying to lock the car again."
            else "Close the $parts. ZeekrMate will try to lock the car again."
        notifyLockAlert("Car not locked", message, id)
    }

    private fun notifyLocked() = notifyLockAlert("Car locked", "The car is now locked.", null)

    private fun notifyGaveUp(st: LockState) {
        val parts = st.openParts.joinToString(", ").ifEmpty { "it's still open" }
        notifyLockAlert("Car still not locked", "Gave up after ${RELOCK_WATCH_MS / 60_000} min - $parts. Please lock it manually.", null)
    }

    /** A longer self-releasing wakelock than [acquireSafetyWakelock], so the bounded watch-and-relock polls
     *  keep firing while the screen is off. Auto-expires; also released in the watch's finally. */
    private fun acquireRelockWakelock(): android.os.PowerManager.WakeLock? = runCatching {
        val pm = appContext.getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager
        pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "openzeekr:relock-watch").apply {
            setReferenceCounted(false)
            acquire(RELOCK_WAKELOCK_MS)
        }
    }.getOrNull()

    /**
     * Out-of-range CLOUD lock backstop. Runs when the BLE link drops as a walk-away that the BLE
     * walk-away-lock path won't cover (we didn't unlock it). Holds a dedicated ~20s wakelock so the
     * check completes even as the CPU tries to suspend after the drop, waits [LINK_LOSS_LOCK_DELAY_MS]
     * to let a transient drop reconnect, then: if the link is back → skip; else read the cloud lock
     * state. On an inconclusive read, keep the fallback unless this was only a distant connection
     * to a locked car. That exception never verifies a lock or authorizes an unlock.
     */
    private fun cloudLockSafetyNet(reason: String, dropped: WalkAwaySession.Drop) {
        val vin = dropped.vin
        // Gated like the BLE walk-away lock: if the user turned "Auto-lock on walk-away" off, the
        // ranging-independent cloud backstop must not lock the car either.
        if (!lockEnabled(vin)) {
            Logx.d("prox", "$reason: auto-lock-on-walk-away disabled - skipping cloud backstop"); return
        }
        val lostAt = linkLostAtMs
        proximitySnapshot.value?.let(dropped::observeCloud)
        val connected = lockFollowUp.connectedLockFor(vin)
        val sending = lockJob?.takeIf { it.isActive }
        // A lock retry can itself drop the link. The sender already owns its cloud fallback.
        if (connected == null && sending != null) return
        val departure = lockFollowUp.forDeparture(monitorJob ?: return)
        fun stillAway() = lockEnabled(vin) && linkLostAtMs == lostAt &&
            ble.state.value != DkBleManager.State.SESSION_READY
        scope.launch(departure) {
            val wl = acquireSafetyWakelock()
            try {
                delay(LINK_LOSS_LOCK_DELAY_MS)   // give a genuine transient drop time to reconnect
                if (!stillAway()) {
                    Logx.d("prox", "$reason: link back before cloud check - skip"); return@launch
                }
                // With an older parking fix, let the existing departure read report any intervening
                // travel. Missing coordinates still leave a confirmed Home parking session intact.
                if (skipForExclusionZone("$reason cloud backstop", ParkingZoneCheck.BEFORE_CLOUD_READ)) {
                    history.begin(vin, Trigger.LINK_LOSS)?.finish(Outcome.EXCLUDED)
                    return@launch
                }
                // For the same walk-away, accept a report from after the lock, including
                // one timestamped before the link dropped. Give delayed telemetry time to arrive.
                connected?.awaitVerification(sending)
                if (!stillAway() || (connected != null && skipForExclusionZone("$reason verification"))) return@launch
                if (hasActiveRelockWatch(vin) || connected?.watchingDoors == true) {
                    if (connected != null) lockFollowUp.finishConnectedLock(connected)
                    return@launch
                }
                val since = connected?.acceptedAt ?: lostAt
                val state = if (connected?.acceptedAt == null) cloudLockState(vin, since) else
                    connectedLockReadback(
                        stillAway = ::stillAway,
                        read = { cloudLockState(vin, since) },
                    )
                val locked = state?.locked
                if (!stillAway()) return@launch
                if (skipForExclusionZone("$reason cloud backstop") || !stillAway()) return@launch
                Logx.d("prox", "$reason: cloud lock check -> " +
                    (locked?.let { if (it) "LOCKED" else "unlocked" } ?: "unknown"))
                arrival.onDeparture()
                if (connected != null) {
                    lockFollowUp.finishConnectedLock(connected)
                    if (state == null && !connected.needsCloudFallbackAfterUnknown(lostAt)) return@launch
                }
                if (locked == true) {
                    clearUnresolvedOpenPanels(vin)
                    // Decisive walk-away monitor line: the car was ALREADY locked by the time the link
                    // dropped, so the car-side auto-lock (or a prior lock) handled it and the cloud
                    // backstop is not needed. This is what confirms the car-side auto-lock fired.
                    if (connected?.verifiedAt == null) {
                        val result = if (connected?.acceptedAt != null) Outcome.LOCK_VERIFIED else Outcome.ALREADY_LOCKED
                        history.begin(vin, Trigger.LINK_LOSS)?.finish(result)
                    }
                    Logx.d("prox", "$reason: car already LOCKED on walk-away - car-side auto-lock (or a prior lock) got there first; no cloud lock needed")
                    _state.value = _state.value.copy(lastAction = "$reason · already locked ✓")
                    fireWalkAwayLocked(reason, vin)   // the car is locked on walk-away: arm Sentry if opted in
                    return@launch
                }
                val snapshotInUse = state == null &&
                    ApproachVehicleCheck.departureState(
                        vin, proximitySnapshot.value, proximitySnapshot.value, System.currentTimeMillis(),
                    ) == ApproachVehicleCheck.State.IN_USE
                if (motion.inVehicle.value || state?.inUse == true || snapshotInUse) {
                    clearUnresolvedOpenPanels(vin)
                    history.begin(vin, Trigger.LINK_LOSS)?.finish(Outcome.IN_USE)
                    Logx.d("prox", "$reason: vehicle in use on link loss - skipping cloud lock")
                    return@launch
                }
                if (state != null) {
                    val stillOpen = updateUnresolvedOpenPanels(vin, state, System.currentTimeMillis())
                    if (connected?.acceptedAt != null || stillOpen.isNotEmpty()) {
                        val watchState = if (stillOpen.size > state.openParts.size) {
                            state.copy(openParts = (state.openParts + stillOpen).distinct())
                        } else state
                        // A current unlocked report with prior lock or open panels resumes door-aware retries.
                        startRelockWatch(reason, vin, watchState, since, coroutineContext.job, history.begin(vin, Trigger.LINK_LOSS))
                        return@launch
                    }
                } else {
                    val pendingPanels = unresolvedOpenPanels[vin]?.toList().orEmpty()
                    if (pendingPanels.isNotEmpty()) {
                        // Inconclusive cloud read with unresolved open panels: watch instead of locking blindly.
                        startRelockWatch(
                            reason, vin, LockState(locked = false, openParts = pendingPanels),
                            since, coroutineContext.job, history.begin(vin, Trigger.LINK_LOSS),
                        )
                        return@launch
                    }
                }
                if (connected == null && state == null &&
                    dropped.distantLockedOnly(System.currentTimeMillis(), proximitySnapshot.value)) {
                    Logx.d("prox", "distant connection only; skipping duplicate cloud lock " +
                        "(last Bluetooth lock age ms=${dropped.last?.let { lostAt - it.reportedAtMs }})")
                    return@launch
                }
                val activity = history.begin(vin, Trigger.LINK_LOSS)
                val sentAt = System.currentTimeMillis()
                Logx.d("ctl", "event=COMMAND_REQUEST source=WALK_AWAY action=LOCK transport=cloud reason=link_loss")
                val ok = catchingFailure { cloudLock(vin) }.getOrDefault(false)
                ensureActive()
                Logx.d("prox", "$reason: car ${if (locked == false) "unlocked" else "state unknown"} " +
                    "-> cloud lock ${if (ok) "ok" else "FAILED"}")
                if (ok) {
                    // Verify the cloud lock actually took (door-open can leave it unlocked), then arm Sentry.
                    _state.value = _state.value.copy(lastAction = "$reason · cloud-locked (verifying)")
                    verifyLockThenArm(reason, vin, sentAt, departure, activity)
                } else {
                    activity?.finish(Outcome.LOCK_UNCONFIRMED)
                    if (lockEnabled(vin)) showUnconfirmedLock(vin, sentAt)
                    _state.value = _state.value.copy(lastAction = "$reason · lock unconfirmed")
                }
            } finally {
                releaseSafetyWakelock(wl)
            }
        }
    }

    /** A short, self-releasing partial wakelock so the out-of-range cloud check/lock survives the CPU
     *  trying to suspend right after a BLE drop. Times out on its own; we also release in a finally. */
    private fun acquireSafetyWakelock(): android.os.PowerManager.WakeLock? = runCatching {
        val pm = appContext.getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager
        pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "openzeekr:cloud-oor-lock").apply {
            setReferenceCounted(false)
            acquire(CLOUD_NET_WAKELOCK_MS)
        }
    }.getOrNull()

    private fun releaseSafetyWakelock(wl: android.os.PowerManager.WakeLock?) {
        runCatching { if (wl?.isHeld == true) wl.release() }
    }

    /** Tear the link down and re-establish it (reuse the KNOWN device, no rescan), for walk-away lock retries. */
    private suspend fun resetLink() {
        currentCoroutineContext().ensureActive()
        if (parkedInside.value) return
        if (rpaBusy()) { Logx.d("prox", "link reset skipped - remote parking active"); return }
        Logx.d("prox", "unlock: resetting the BLE link")
        runCatching { ble.disconnect() }
        awaitState(setOf(DkBleManager.State.IDLE, DkBleManager.State.ERROR), RESET_SETTLE_MS)
        currentCoroutineContext().ensureActive()
        if (parkedInside.value || handedOver) return
        if (!ble.reconnectLast(background = true)) runCatching { ble.connect(null, background = true) }
        awaitState(setOf(DkBleManager.State.SESSION_READY), RESET_RECONNECT_MS)
    }

    /** Suspend until [ble] state is one of [targets] or [timeoutMs] elapses; true if it reached one. */
    private suspend fun awaitState(targets: Set<DkBleManager.State>, timeoutMs: Long): Boolean {
        val state = withTimeoutOrNull(timeoutMs) { ble.state.first { it in targets || it == DkBleManager.State.ERROR } }
        return state != null && state in targets
    }

    /** Tear a wedged link down and re-establish it. We KNOW exactly which car we just dropped, so we
     *  reconnect straight to that device ([DkBleManager.reconnectLast], no scan); only if there's no
     *  cached device do we fall back to a scan. Skipped while an action is in flight so it can't fight
     *  a lock retry, and guarded so only one reconnect runs at a time. */
    private var reconnectJob: Job? = null
    private fun forceReconnect() {
        if (handedOver || lockJob?.isActive == true || reconnectJob?.isActive == true || rpaBusy() || parkedInside.value) return
        Logx.w("prox", "forcing reconnect to the known car (no rescan)")
        val drop = walkAwaySession.takeDrop()
        val armedVin = arrival.unlockedVin?.takeIf { it == drop?.vin }
        approachPath.reset()
        arrival.cancelRetry()
        _wakeLockNeeded.value = true
        reconnectJob = scope.launch {
            fun paused() = handedOver || parkedInside.value || rpaBusy()
            if (paused()) return@launch
            catchingFailure { ble.disconnect() }
            awaitState(setOf(DkBleManager.State.IDLE, DkBleManager.State.ERROR), RESET_SETTLE_MS)
            ensureActive()
            if (paused()) return@launch
            if (ble.state.value != DkBleManager.State.SESSION_READY) {
                catchingFailure { if (!ble.reconnectLast(background = true)) ble.connect(null, background = true) }
            }
            // ERROR can be transient while the connection manager retries. Give
            // authentication its full window before treating this as a departure.
            val restored = withTimeoutOrNull(RESET_RECONNECT_MS) {
                ble.state.first { it == DkBleManager.State.SESSION_READY }
            }
            ensureActive()
            if (restored != null || paused() || drop == null || lockJob?.isActive == true) return@launch
            // An actual departure can look like a wedged read. Keep the original VIN
            // and apply the same zone, handover and lock checks as a physical drop.
            onSessionDown(drop, reconnectTimedOut = true, armedVin = armedVin)
        }
    }

    /** FAR poll interval bounded by physics: dist / walking-speed, clamped so we neither hammer the link
     *  when nearly on top of the car nor doze past a BLE-range walk. */
    private fun blindInterval(dist: Double): Long =
        (dist / WALK_SPEED_MPS * 1000.0).toLong().coerceIn(MONITOR_BLIND_MIN_MS, MONITOR_STILL_NOSENSOR_MS)

    // ---------------- action gate ----------------

    private fun recordAcceptedKeyAction() {
        lastTriggerMs = android.os.SystemClock.elapsedRealtime()
    }

    companion object {
        private const val ACTION_COOLDOWN_MS = 5_000L
        private const val APPROACH_DEFER_COOLDOWN_MS = 3_000L
        private const val DEEP_FAR_OFFSET_DB = 8
        private const val DEPARTURE_RETURN_SAMPLES = 2
        private const val AUTH_APPROACH_MS = 12_000L
        private const val APPROACH_REPORT_WAIT_MS = 10_000L
        private const val NEAR_DIST_M = 6.0              // NEAR/FAR boundary for the state machine
        private const val MONITOR_MID_MS = 800L          // no-session fallback (onSessionDown)
        // NEAR (< 6 m): wakelock held, poll eases with hold-still time. "still" = distance within the band.
        private const val MONITOR_FAST_MS = 200L         // moving, or just entered NEAR
        private const val MONITOR_NEAR_MID_MS = 500L     // still ≥ NEAR_EASE_MID_MS
        private const val MONITOR_NEAR_SLOW_MS = 1_000L  // still ≥ NEAR_EASE_SLOW_MS
        private const val NEAR_STILL_BAND_M = 0.5        // distance change that counts as "moved" (near)
        private const val NEAR_EASE_MID_MS = 30_000L     // hold still this long → 500 ms
        private const val NEAR_EASE_SLOW_MS = 60_000L    // hold still this long → 1 s
        // FAR (≥ 6 m): poll interval = dist / WALK_SPEED_MPS, clamped; wakelock held only while a sensor
        // says MOVING (bounded by the 5× walk-time backstop), released to sleep otherwise.
        private const val WALK_SPEED_MPS = 1.4           // avg human walking speed
        private const val MONITOR_BLIND_MIN_MS = 2_000L   // no-sensor clamp floor
        private const val MONITOR_APPROACH_MIN_MS = 500L  // moving far-approach floor
        private const val MONITOR_APPROACH_MAX_MS = 1_000L // ceiling WHILE MOVING: track the walk + catch drops without 3 s blind gaps
        private const val RAW_NEAR_APPROACH_BAND_DB = 12   // raw RSSI within 12 dB of unlockThresh enters 200 ms tracking immediately
        private const val APPROACH_JUMP_MIN_DB = 5.0       // upward RSSI jump while approaching enters 200 ms tracking immediately
        private const val APPROACH_JUMP_FLOOR_DB = 16      // ignore noisy jumps far away (e.g. -95 -> -88)
        private const val MONITOR_STILL_NOSENSOR_MS = 30_000L // clamp ceiling / no-sensor idle
        private const val FAR_SLEEP_SAFETY_MS = 60_000L  // loose re-check if the sensor never fires
        private const val STILL_IDLE_SAFETY_MS = 10 * 60_000L // STILL idle: re-check this rarely (no wakelock)
        private const val SCREEN_ON_APPROACH_MS = 10_000L // screen-on while idle: brief approach check
        private const val PRESENCE_APPROACH_BAND_DB = 15  // unlockThresh - 15 dB (~7 m): wake active tracking early enough to observe FAR->NEAR
        // RSSI-steadiness fallback — only used on devices with NO motion sensor at all (can't sleep, so we
        // poll; steady RSSI just dials the no-sensor cadence back to the 30 s ceiling).
        private const val STEADY_BAND_DB = 4
        private const val STEADY_HOLD_MS = 12_000L
        // Liveness: consecutive null connected-RSSI reads on a READY session before we force a
        // reconnect. At the 200 ms approach cadence that's ~1 s of a wedged link.
        private const val RSSI_NULL_RECONNECT = 5
        private const val JUMP_DB = 4
        private const val ALPHA_FAST = 0.6
        private const val ALPHA_SLOW = 0.35
        private const val LINK_LOSS_LOCK_DELAY_MS = 5_000L
        private const val NEAR_ENTRY_COOLDOWN_MS = 60_000L
        private const val NEAR_ZONE_CHECK_MS = 5_000L
        // Out-of-range cloud lock backstop: hold the CPU up to ~20s (drop-settle delay + status GET +
        // lock command) so the check completes even as the phone tries to sleep after a walk-away drop.
        private const val CLOUD_NET_WAKELOCK_MS = 20_000L
        // Reconnect between walk-away lock attempts.
        private const val RESET_SETTLE_MS = 1_500L
        private const val RESET_RECONNECT_MS = 15_000L
        // Unlocked activity-watch: an inbound frame within this window = "active" (track full-speed);
        // silence longer than it = "settled" (idle, event-wait). And the safety re-check period while
        // idle — one RSSI read that catches a rare drift-away with no car pushes.
        private const val ARMED_ACTIVE_MS = 4_000L
        private const val NEAR_SAMPLE_WAIT_MS = 8_000L  // allow a marginal near signal to recover
        private const val RECOVERY_STATUS_WAIT_MS = 2_000L // wait for fresh 0x0121 after a stale-link reset
        private const val UNLOCK_ACK_TIMEOUT_MS = 2_500L   // wait for the car's 0x0111 receipt
        private const val LOCK_RETRY_DELAY_MS = 400L     // pause between attempts after a reset
        // Confirmed-lock loop (walk-away). After MAX_LOCK_ATTEMPTS unconfirmed BLE tries, fall back to
        // cloud. Shorter session-wait than unlock: if BLE won't come up we want cloud sooner (car open).
        private const val MAX_LOCK_ATTEMPTS = 5
        private const val LOCK_SESSION_WAIT_MS = 3_000L    // brief wait for SESSION_READY per attempt
        private const val LOCK_ACK_TIMEOUT_MS = 1_500L     // wait for the car's lock receipt
        // Post-lock verification watch-and-relock (walk-away): poll the cloud lock/door state for this long,
        // re-locking once an open door closes. Bounded so a door left open forever can't watch indefinitely.
        private const val RELOCK_WATCH_MS = 5 * 60_000L
        private const val RELOCK_POLL_MS = 25_000L
        private const val RELOCK_WAKELOCK_MS = RELOCK_WATCH_MS + 15_000L

        // Nominal RSSI-at-1m and path-loss exponent for the metre estimate (DISPLAY ONLY).
        private const val TX_POWER_1M = -59
        private const val PATH_LOSS_N = 2.5

        /** Log-distance path loss: d = 10^((txPower@1m − rssi)/(10·n)). Display/log only — calibrate. */
        fun rssiToDistance(rssi: Int): Double =
            10.0.pow((TX_POWER_1M - rssi) / (10.0 * PATH_LOSS_N))
    }
}

/** A walk-away requires an authenticated session before the disconnect. */
internal class WalkAwaySession {
    private var authenticatedVin: String? = null
    private var readings: WalkAwayReadings? = null
    private var farSamples = 0
    private var possibleDeparture = false
    private var pendingDrop: Drop? = null

    class Drop(val vin: String, val last: BluetoothLockReading?, private var distantLockedSince: Long?) {
        fun observeCloud(snapshot: VehicleSnapshot) {
            val since = distantLockedSince ?: return
            if (snapshot.vin == vin && snapshot.contradictsLockSince(since)) distantLockedSince = null
        }

        // Freshness was checked when the status arrived. Silence during this same
        // distant encounter (or a slow cloud check) cannot turn it into a departure.
        fun distantLockedOnly(now: Long, latest: VehicleSnapshot?): Boolean {
            val since = distantLockedSince ?: return false
            if (last?.locked != true || last.reportedAtMs > now) return false
            return latest?.vin != vin || !latest.contradictsLockSince(since)
        }
    }

    // A departure after a drive may be detected even if ranging only began on exit.
    fun noteDeparture(vin: String) {
        if (vin == authenticatedVin) possibleDeparture = true
    }

    // Keep an intervening unlock even if a later partial status replaces the snapshot.
    fun observeCloud(snapshot: VehicleSnapshot) {
        pendingDrop?.observeCloud(snapshot)
        val since = readings?.firstLockedAtMs ?: return
        if (snapshot.vin == authenticatedVin && snapshot.contradictsLockSince(since)) possibleDeparture = true
    }

    fun sample(vin: String, far: Boolean): BluetoothLockReading? {
        if (vin != authenticatedVin) return null
        if (!far) possibleDeparture = true
        else if (readings?.firstLockedAtMs != null) farSamples++
        return readings?.last
    }

    fun observe(state: DkBleManager.State, establishedVin: String?, reports: WalkAwayReadings? = null): Drop? {
        when (state) {
            DkBleManager.State.SESSION_READY -> {
                if (authenticatedVin != establishedVin || readings !== reports) reset()
                authenticatedVin = establishedVin?.takeIf { it.isNotBlank() }
                readings = reports
            }
            DkBleManager.State.CONNECTED -> Unit
            else -> return takeDrop()
        }
        return null
    }

    fun takeDrop(): Drop? {
        val vin = authenticatedVin ?: return null
        val reports = readings
        val since = reports?.firstLockedAtMs?.takeIf {
            farSamples >= 2 && !possibleDeparture && reports.lockedThroughout
        }
        val drop = Drop(vin, reports?.last, since)
        reset()
        // Retain only the evidence for this drop through the reconnect wait.
        pendingDrop = drop
        return drop
    }

    fun reset() {
        pendingDrop = null
        authenticatedVin = null
        readings = null
        farSamples = 0
        possibleDeparture = false
    }
}

private fun VehicleSnapshot.contradictsLockSince(since: Long): Boolean {
    // Bluetooth timestamps have whole-second precision. An unlock wins a tie.
    val at = status?.updateTime
    if (at != null && at > 0 && at / 1000 < since / 1000) return false
    val doors = status?.additionalVehicleStatus?.drivingSafetyStatus
    return locked == false || doors?.doorsLocked() == false || doors?.anyDoorOpen() == true
}

internal fun walkAwayVinMatches(encounterVin: String, selectedVin: String) =
    encounterVin.isNotBlank() && encounterVin == selectedVin

internal fun shouldSkipProximityAction(parkedInside: Boolean?): Boolean = parkedInside == true

/** A pending lock must survive loss of Bluetooth. Idle discovery only needs CPU for a real retry. */
internal fun needsReconnectWake(
    lockPending: Boolean,
    motion: MotionMonitor.Motion,
    bluetooth: Boolean,
    hasKey: Boolean,
    borrowed: Boolean,
    offload: Boolean,
    inRange: Boolean,
): Boolean = lockPending || (motion == MotionMonitor.Motion.MOVING && bluetooth && hasKey &&
    !borrowed && (!offload || inRange))
