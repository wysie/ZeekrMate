package com.openzeekr.app.ble

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.openzeekr.app.Deps
import com.openzeekr.app.DepsHolder
import com.openzeekr.app.wear.WearLinkArbiter
import com.openzeekr.app.remote.HomeDepartureWatch
import com.openzeekr.app.util.CarNotifier
import com.openzeekr.app.util.Logx
import com.openzeekr.core.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import com.openzeekr.app.net.model.InboxPoll
import com.openzeekr.app.net.model.InboxWatermark
import com.openzeekr.app.net.model.notificationDigest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Foreground service that keeps the digital key live once the phone is provisioned:
 *
 *  1. **Keep-alive** — holds the DK BLE session connected to the car (reconnecting
 *     whenever it drops) so manual and approach lock/unlock are instant.
 *  2. **Approach** — when the "lock/unlock on approach" setting is on, runs the
 *     RSSI proximity controller (approach-unlock / walk-away-lock).
 *
 * Started by the app once logged in + provisioned (see AppBootstrap); pair with a
 * battery-optimization exemption for reliability. Runs as a connectedDevice FGS.
 */
class ProximityService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var loops: Job? = null

    // A FGS keeps the PROCESS alive but does NOT keep the CPU awake, and screen-off BLE work (RSSI
    // polling, GATT callbacks, the handshake) needs the CPU up. Ownership is centralised in
    // [manageWakeLock]: we hold it while BRINGING A SESSION UP (scanning/connecting/handshaking) and
    // while the proximity controller says it needs the CPU (NEAR, or a FAR approach burst). We RELEASE
    // it when parked-idle (offloaded presence scan wakes us CPU-asleep) and — crucially — while the car
    // is connected but FAR + still, where the step detector wakes us the instant you start walking.
    private var wakeLock: android.os.PowerManager.WakeLock? = null
    private var heldSinceMs: Long? = null

    // SIGMOTION tier (no wake-up motion sensor): true while an ACTIVE window is open (a wakelock is held so
    // the non-wake-up step detector + the monitor loop run, and the presence scan is escalated). Feeds
    // [manageWakeLock] as a third hold condition. The window is opened by significant motion, a walk-away
    // lock, or a car-BT (HFP) disconnect on exit, and closes on continuous STILL or a cap. See [enterSigActive].
    private val sigMotionActive = MutableStateFlow(false)
    @Volatile private var sigActiveJob: Job? = null
    // Runtime receiver for the car hands-free (HFP) disconnect = "got out of the car" (SIGMOTION phones).
    private var btExitReceiver: BroadcastReceiver? = null
    // Runtime receiver for ACTION_SCREEN_ON: wakes a STILL-idling connected approach session (zero battery cost).
    private var screenOnReceiver: BroadcastReceiver? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            startInForeground()
        } catch (denied: RuntimeException) {
            Logx.w("svc", "Bluetooth service unavailable: ${denied.javaClass.simpleName}")
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val deps = (application as? DepsHolder)?.deps ?: return START_STICKY

        // Presence signals delivered by BleScanReceiver (offloaded scan woke us).
        when (intent?.action) {
            ACTION_PRESENT -> {
                val mac = intent.getStringExtra(EXTRA_MAC)
                // NOTE: do NOT connect(mac) directly. The car advertises a Resolvable Private
                // Address, so the MAC from the offloaded result is a RANDOM address; a direct
                // getRemoteDevice(mac).connectGatt treats it as PUBLIC and times out (status=147).
                // BleScanReceiver has already primed the BluetoothDevice + broadcast-random from the
                // offloaded ScanResult (correct address type), so engage connects with no scan.
                // The presence scan stays ARMED (see DkBleManager.carInRange): its MATCH_LOST is what
                // ends the walk/idle reconnect window, so stopping it here would lose that signal.
                // engageFromPresence (not connect): the offloaded match is authoritative, so it can
                // PREEMPT a stuck screen-off active scan and connect straight to the cached device -
                // otherwise connect() bails with "already SCANNING" and this match is dropped.
                if (deps.parkedInKeyExclusion.value) {
                    deps.recheckParkingOnEncounter()
                } else if (deps.config.current().canConnectFromPresence(WearLinkArbiter.linkSuspended.value)) {
                    Logx.d("svc", "presence: car in range — engaging")
                    runCatching { deps.ble.engageFromPresence(mac) }
                }
            }
        }

        ensureBtExitReceiver(deps)   // SIGMOTION: car-BT disconnect = exited the car
        ensureScreenOnReceiver(deps) // wake STILL-idle approach on screen-on (zero battery cost)

        if (loops?.isActive != true) {
            // The manager may have been created before the user granted Bluetooth permission.
            deps.ble.refreshAdapterState()
            loops = scope.launch {
                launch {
                    // Also covers the foreground scan and known-device reconnection paths.
                    deps.ble.state.collect { state ->
                        if (state == DkBleManager.State.CONNECTING) deps.recheckParkingOnEncounter()
                        // The service may already be holding the CPU when a new match arrives.
                        finishWakeHandover(state)
                    }
                }
                launch { deps.ble.adapterEnabled.whileBluetoothOn { keepConnected(deps) } }
                launch { runApproach(deps) }
                launch {
                    // The same advertiser can stay in range for the entire drive.
                    val targets = combine(deps.config.config, deps.vehicleState.snapshot, deps.parkedInKeyExclusion,
                        deps.ble.adapterEnabled, deps.ble.presence) { cfg, report, inside, enabled, nearby ->
                        HomeDepartureWatch.target(cfg, inside, enabled && deps.ble.hasKeyFor(cfg.vin), nearby, report)
                    }
                    HomeDepartureWatch.observe(targets, deps.sentryAutoArm::passiveZoneFixes, deps::verifyDeparture)
                }
                launch {
                    combine(deps.parkedInKeyExclusion, deps.motion.state, deps.config.config, deps.ble.adapterEnabled) { inside, motion, cfg, enabled ->
                        inside && enabled && cfg.isAutoProximityEnabled && motion == MotionMonitor.Motion.MOVING
                    }.distinctUntilChanged().collect { walkingAtHome ->
                        // Walking around the house without the car nearby needs no vehicle read.
                        // A new Bluetooth match has its own trigger. Keep the legacy scan fallback.
                        if (walkingAtHome && (deps.ble.carInRange || !deps.config.current().presenceOffloadEnabled)) {
                            deps.recheckParkingOnEncounter()
                        }
                    }
                }
                launch { presenceByWalking(deps) }
                launch { deps.motion.significantMotion.collect { enterSigActive(deps, lowLatency = true, "sig-motion") } }
                launch { deps.proximity.walkAwayLocked.collect { enterSigActive(deps, lowLatency = false, "walk-away-lock") } }
                // A demand connect (e.g. "At the car") that found nothing hands off here: open an active
                // WALKING window so we keep listening and connect the instant the car starts advertising,
                // instead of leaving the user at a dead-end. The surrounding machine still follows the
                // sensor-dependent path (wake-up step detector vs sig-motion vs always-on baseline).
                launch { deps.ble.demandScanMiss.collect { enterSigActive(deps, lowLatency = true, "scan-miss") } }
                launch { manageWakeLock(deps) }
                launch { pollCarMessages(deps) }
            }
        }
        return START_STICKY
    }

    /**
     * Single owner of the keep-alive wakelock. Hold it while BRINGING A SESSION UP (scan → connect →
     * handshake all need the CPU) OR while the proximity controller needs it (NEAR, or a FAR approach
     * burst). Release it otherwise — parked-idle (offload scan wakes us) and, importantly, connected but
     * FAR + still, where the wake-up step detector is what breaks the sleep. [distinctUntilChanged] keeps
     * us from re-acquiring/re-releasing on every tick.
     */
    private suspend fun manageWakeLock(deps: Deps) {
        combine(deps.ble.state, deps.proximity.wakeLockNeeded, sigMotionActive, deps.calibTest.state) { st, controllerNeeds, sigActive, calib ->
            val establishing = st == DkBleManager.State.SCANNING ||
                st == DkBleManager.State.CONNECTING ||
                st == DkBleManager.State.CONNECTED   // not yet SESSION_READY: still handshaking
            // sigActive: a SIGMOTION ACTIVE window needs the CPU up so the non-wake-up step detector + the
            // monitor loop run while you walk (no wake-up sensor to do it for us).
            // calib.isCalibrating: keep CPU awake during pocket countdown/sampling even in Car/Manual mode.
            establishing || controllerNeeds || sigActive || calib.isCalibrating
        }.distinctUntilChanged().collectLatest { hold ->
            if (!hold) return@collectLatest
            try {
                acquireWakeLock()
                finishWakeHandover(deps.ble.state.value)
                while (currentCoroutineContext().isActive) {
                    delay(4 * 60_000L)
                    wakeLock?.acquire(5 * 60_000L)
                }
            } finally {
                releaseWakeLock()
            }
        }
    }

    override fun onDestroy() {
        loops?.cancel(); loops = null
        (application as? DepsHolder)?.deps?.let {
            it.ble.passiveListening = false
            it.ble.cancelWalkDiscovery()
            it.proximity.stop()
            it.motion.stop()
            runCatching { it.ble.disarmPresenceScan() }
        }
        sigActiveJob?.cancel(); sigActiveJob = null; sigMotionActive.value = false
        btExitReceiver?.let { runCatching { unregisterReceiver(it) } }; btExitReceiver = null
        screenOnReceiver?.let { runCatching { unregisterReceiver(it) } }; screenOnReceiver = null
        releaseWakeLock()
        scope.cancel()
        super.onDestroy()
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager ?: return
        wakeLock = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, WAKELOCK_TAG).apply {
            setReferenceCounted(false)
            runCatching { acquire(5 * 60_000L) }
        }
        if (wakeLock?.isHeld == true) {
            heldSinceMs = SystemClock.elapsedRealtime()
            Logx.d("svc", "Key CPU lock acquired")
        }
    }

    private fun finishWakeHandover(state: DkBleManager.State) {
        if (canReleaseBridge(state, wakeLock?.isHeld == true)) BleScanReceiver.releaseBridge()
    }

    private fun releaseWakeLock() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
        heldSinceMs?.let { Logx.d("svc", "Key CPU lock released after " + (SystemClock.elapsedRealtime() - it) + " ms") }
        heldSinceMs = null
    }

    /**
     * Hold the DK BLE session connected; reconnect whenever it goes idle/errored (see also
     * [autoProximityWanted]).
     *
     * This is the SOLE owner of the connection. It runs while at least one auto-proximity option is on
     * ([autoProximityWanted]); with all of them off it stops scanning/reconnecting entirely (0 battery) and
     * manual lock/unlock connects on demand. The [ProximityController] only reads RSSI off this live
     * session; it never connects or disconnects, so the two can't fight over the GATT.
     */
    private fun autoProximityWanted(deps: Deps): Boolean = deps.config.config.value.isAutoProximityEnabled

    internal suspend fun keepConnected(deps: Deps) {
        // A car already in range may not generate a new presence edge when Bluetooth returns.
        var probedVin: String? = null
        val scanMissing = missingPresenceScan(desiredScan, deps.ble.registeredScan)
        while (currentCoroutineContext().isActive) {
            // The watch is borrowing the car link (only one BLE peer allowed): stand down —
            // release our session and don't reconnect until it resumes us (or the fail-safe
            // deadline passes, in case the watch app died mid-handover).
            if (WearLinkArbiter.linkSuspended.value) {
                if (WearLinkArbiter.resumeIfExpired()) {
                    Logx.d("svc", "keep-alive: watch link-borrow expired — reclaiming")
                    continue
                }
                if (!deps.ble.state.value.idle) {
                    Logx.d("svc", "keep-alive: releasing link for watch")
                    runCatching { deps.ble.disconnect(preserveRangeHint = true) }
                }
                WearLinkArbiter.linkSuspended.awaitWatchReturn(deps.ble.state, WearLinkArbiter.remainingMs())
                continue
            }
            // Manual controls borrow the link on demand. The key policy releases background
            // connections as soon as automatic mode is disabled.
            if (!autoProximityWanted(deps)) {
                probedVin = null
                if (deps.ble.hasPresenceRegistration) runCatching { deps.ble.disarmPresenceScan() }
                desiredScan.value = null
                combine(deps.config.config, WearLinkArbiter.linkSuspended) { cfg, watchHasLink ->
                    cfg.isAutoProximityEnabled || watchHasLink
                }.first { it }
                continue
            }
            val offload = deps.config.config.value.presenceOffloadEnabled
            if (deps.parkedInKeyExclusion.value) {
                // Leaving an exclusion is a new encounter even if we scanned once before
                // arriving home and the presence scan never produces a second FIRST_MATCH.
                probedVin = null
                // An initial read also covers a restarted service with the car already in range.
                deps.recheckParkingOnEncounter()
                // Offload may listen for a return, but must never present a key at home.
                val resume = combine(deps.parkedInKeyExclusion, WearLinkArbiter.linkSuspended, deps.config.config) { inside, borrowed, cfg ->
                    !inside || borrowed || !cfg.isAutoProximityEnabled || cfg.presenceOffloadEnabled != offload
                }
                resume.awaitParkedKeyChange(RECONNECT_INTERVAL_MS, if (offload) scanMissing else flowOf(false)) {
                    !offload || ensurePresenceArmed(deps)
                }
                continue
            }
            val radio = deps.ble
            val key = radio.keyVin.value
            val policyChanged = combine(
                deps.config.config, WearLinkArbiter.linkSuspended, deps.parkedInKeyExclusion, radio.keyVin,
            ) { cfg, borrowed, inside, currentKey ->
                !cfg.isAutoProximityEnabled || cfg.presenceOffloadEnabled != offload || borrowed || inside || key != currentKey
            }
            if (key == null) {
                probedVin = null
                policyChanged.first { it }
                continue
            }

            val probe = probedVin != key && offload
            val connect = needsKeyConnection(radio.state.value, offload, probe, deps.motion.state.value, radio.carInRange)
            val connectStartedAt = if (connect && radio.bluetoothAvailable) SystemClock.elapsedRealtime() else 0L
            if (connect && radio.bluetoothAvailable) {
                if (probe) probedVin = key
                Logx.d("svc", "keep-alive: " + when {
                    !offload -> "legacy reconnect"
                    probe -> "initial presence probe"
                    else -> "walking with car in range"
                })
                runCatching { radio.connect(null, background = true) }
            }
            val listening = !offload || ensurePresenceArmed(deps)
            // Wait for an async connect/scan we just started to settle BEFORE applying the retry
            // backoff — otherwise the 8 s delay elapses during a 20 s scan and retries fire at 0 ms.
            // Re-arm a controller-dropped presence scan in-place without losing connectStartedAt.
            var backoffMs = if (!listening) RECONNECT_INTERVAL_MS else 0L
            if (connect && radio.bluetoothAvailable) {
                var policyBroke = false
                var watchMissing = offload && listening
                var settled: DkBleManager.State? = null
                while (settled == null) {
                    val current = radio.state.value
                    if (current.idle || current == DkBleManager.State.SESSION_READY) {
                        settled = current
                        break
                    }
                    val event = combine(
                        policyChanged, radio.state, if (watchMissing) scanMissing else flowOf(false),
                    ) { changed, state, missing ->
                        when {
                            changed -> 1
                            state.idle || state == DkBleManager.State.SESSION_READY -> 2
                            missing -> 3
                            else -> 0
                        }
                    }.first { it != 0 }
                    if (event == 1) {
                        policyBroke = true
                        break
                    }
                    if (event == 3 && !ensurePresenceArmed(deps)) {
                        backoffMs = RECONNECT_INTERVAL_MS
                        watchMissing = false
                    }
                }
                if (policyBroke) continue
                backoffMs = if (settled!!.idle) {
                    RECONNECT_INTERVAL_MS
                } else {
                    // Throttle short sessions (< 8 s) that authenticate and immediately drop.
                    val elapsed = (SystemClock.elapsedRealtime() - connectStartedAt).coerceAtLeast(0L)
                    maxOf(backoffMs, (RECONNECT_INTERVAL_MS - elapsed).coerceAtLeast(0L))
                }
            }
            // Wake on actionable events only. A healthy session or an armed scanner waiting for
            // the car needs no periodic check. Back off after a failed scan/connection.
            val needed = combine(radio.state, deps.motion.state, radio.presence, scanMissing) { state, motion, nearby, missing ->
                needsKeyConnection(state, offload, probedVin != key, motion, nearby) || (offload && missing)
            }
            policyChanged.awaitKeyWork(needed, backoffMs)
        }
    }

    /** Movement wakes Bluetooth discovery for either automatic mode. Only Phone issues commands. */
    private suspend fun runApproach(deps: Deps) {
        deps.config.config.collect { cfg ->
            val running = deps.proximity.state.value.running
            val wanted = cfg.phoneProximityEnabled
            deps.ble.passiveListening = cfg.isAutoProximityEnabled
            if (cfg.isAutoProximityEnabled) deps.motion.start() else deps.motion.stop()
            if (wanted && !running) runCatching { deps.proximity.start() }
            else if (!wanted && running) runCatching { deps.proximity.stop() }
        }
    }

    /** Presence-scan mode the walk logic wants right now (null = off); re-applied by [ensurePresenceArmed]
     *  after Bluetooth comes back or the controller drops the scan. */
    private val desiredScan = MutableStateFlow<DkBleManager.PresenceMode?>(null)

    private fun ensurePresenceArmed(deps: Deps): Boolean {
        val mode = desiredScan.value ?: return true
        return deps.ble.presenceMode == mode || (deps.ble.bluetoothAvailable && deps.ble.armPresenceScan(mode))
    }

    /**
     * Walk-driven presence scan on phones with a wake-up movement or step sensor:
     *  1. you start walking -> presence scan LOW_LATENCY (+ aggressive matching): Android keeps it running
     *     screen-off, so the car is found within ~1 s of coming in range, phone in the pocket or not;
     *  2. still walking after [LONG_WALK_AFTER_MS] (5 min) -> BALANCED (183 ms / 730 ms, ~1-2 s detection);
     *  3. still for [WALK_END_STILL_MS] (30 s) -> scan stopped completely. Nothing scans, reconnects or
     *     holds the CPU until you walk again. The step detector's 5 s no-step lag + this 30 s ride
     *     through door/crossing pauses, so a walk is ~2 scan registrations, far under Android's 5/30 s cap.
     * The only wakelock it takes is a timed one for that 30 s countdown, so it fires on time instead of
     * leaving LOW_LATENCY running until the CPU next happens to wake.
     * No motion source (approach-unlock off, or no sensor): walking can't be detected, so fall back to the
     * always-armed LOW_POWER background scan. Offload disabled: no presence scan at all (legacy keep-alive).
     */
    internal suspend fun presenceByWalking(deps: Deps, elapsedMs: () -> Long = SystemClock::elapsedRealtime) {
        var walking = false
        var previousMotion = MotionMonitor.Motion.UNKNOWN
        var lastRecovery: Long? = null
        var longWalkJob: Job? = null
        var endJob: Job? = null
        fun want(mode: DkBleManager.PresenceMode?, retainRangeHint: Boolean = false) {
            desiredScan.value = mode
            if (mode == null) deps.ble.disarmPresenceScan()
            else if (deps.ble.bluetoothAvailable) deps.ble.armPresenceScan(mode, retainRangeHint = retainRangeHint)
        }
        fun stopWalk() {
            walking = false
            longWalkJob?.cancel(); longWalkJob = null
            endJob?.cancel(); endJob = null
        }
        val policy = combine(deps.config.config, deps.ble.adapterEnabled, deps.ble.keyVin,
            deps.parkedInKeyExclusion, WearLinkArbiter.linkSuspended) { cfg, bluetooth, key, home, borrowed ->
            presencePolicy(cfg.isAutoProximityEnabled && cfg.presenceOffloadEnabled, bluetooth,
                key != null, home, borrowed)
        }.distinctUntilChanged()
        var previous: PresencePolicy? = null
        val changes = combine(deps.motion.state, deps.motion.sources, policy, ::Triple)
        changes.distinctUntilChanged().collect { (m, source, demand) ->
            val resumed = previous != null && previous != PresencePolicy.WALK && demand == PresencePolicy.WALK
            val newWalk = previousMotion == MotionMonitor.Motion.STILL && m == MotionMonitor.Motion.MOVING
            previousMotion = m
            previous = demand
            // On these phones a step can wake the proximity loop without firing the separate
            // significant-motion trigger. Give the walk its own bounded discovery opportunity.
            // Keep the existing low-power scan registered. Never promote footsteps to presence.
            val stepOnly = source == MotionMonitor.Source.SIGMOTION ||
                (!source.wakesPhone && source != MotionMonitor.Source.NONE)
            if (!stepOnly || demand != PresencePolicy.WALK) {
                deps.ble.cancelWalkDiscovery()
            } else if (newWalk && !resumed && deps.ble.state.value.idle && !deps.ble.carInRange) {
                val now = elapsedMs()
                if (lastRecovery?.let { now - it < WALK_REARM_MS } != true) {
                    val owner = deps.config.current()
                    val started = deps.ble.discoverOnWalk(owner.vin) {
                        val cfg = deps.config.current()
                        cfg.canConnectFromPresence(WearLinkArbiter.linkSuspended.value) &&
                            !deps.parkedInKeyExclusion.value && deps.ble.adapterEnabled.value &&
                            cfg.vin == owner.vin && cfg.userId == owner.userId &&
                            cfg.accountUuid == owner.accountUuid && cfg.baseUrl == owner.baseUrl
                    }
                    if (started) lastRecovery = now
                }
            }
            if (source != MotionMonitor.Source.SIGMOTION || demand != PresencePolicy.WALK) {
                sigActiveJob?.cancel()
                sigActiveJob = null
                sigMotionActive.value = false
            }
            when {
                demand != PresencePolicy.WALK -> {
                    stopWalk()
                    // At Home and during a watch loan retain FIRST_MATCH and the range hint.
                    val mode = if (demand == PresencePolicy.BACKGROUND) DkBleManager.PresenceMode.BACKGROUND else null
                    if (desiredScan.value != mode || (mode == null && deps.ble.hasPresenceRegistration)) {
                        want(mode, retainRangeHint = mode == DkBleManager.PresenceMode.BACKGROUND)
                    }
                }
                // Significant motion wakes the phone. If walking began during a pause, the
                // one-shot signal has already fired. Pick it up when the phone takes over again.
                source == MotionMonitor.Source.SIGMOTION -> {
                    stopWalk()
                    if (resumed && m == MotionMonitor.Motion.MOVING) {
                        enterSigActive(deps, lowLatency = true, "walking resumed", retainRangeHint = true)
                    } else if (sigActiveJob?.isActive != true && desiredScan.value != DkBleManager.PresenceMode.BACKGROUND) {
                        want(DkBleManager.PresenceMode.BACKGROUND)
                    }
                }
                // A motion source that merely EXISTS isn't enough: non-wake-up motion/step detectors
                // (Galaxy Z Fold8, Pixel 10a - issue #21) never fire with the screen off, so the
                // walk-gated scan would never re-arm in Doze. Treat "no WAKE-UP source" like "no
                // source": keep the offloaded presence scan always on (controller-level, wakes on
                // FIRST_MATCH regardless of motion/screen).
                !source.wakesPhone -> {
                    stopWalk()
                    if (desiredScan.value != DkBleManager.PresenceMode.BACKGROUND) {
                        Logx.d("svc", "walk: no WAKE-UP motion source (screen-off motion can't re-arm) — always-on background presence scan")
                        want(DkBleManager.PresenceMode.BACKGROUND)
                    }
                }
                m == MotionMonitor.Motion.MOVING -> {
                    endJob?.cancel(); endJob = null   // walking again within the 30 s: same walk
                    if (!walking) {
                        walking = true
                        Logx.d("svc", "walk: started — presence scan LOW_LATENCY")
                        want(DkBleManager.PresenceMode.WALKING, retainRangeHint = resumed)
                        longWalkJob = scope.launch {
                            delay(LONG_WALK_AFTER_MS)
                            Logx.d("svc", "walk: ${LONG_WALK_AFTER_MS / 60_000} min — presence scan BALANCED")
                            want(DkBleManager.PresenceMode.LONG_WALK)
                        }
                    }
                }
                else -> if (walking && endJob?.isActive != true) {
                    endJob = scope.launch {
                        val wl = runCatching {
                            (getSystemService(Context.POWER_SERVICE) as android.os.PowerManager)
                                .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, WALK_END_WAKELOCK_TAG)
                                .apply { setReferenceCounted(false); acquire(WALK_END_STILL_MS + 5_000L) }
                        }.getOrNull()
                        try {
                            delay(WALK_END_STILL_MS)
                            walking = false
                            longWalkJob?.cancel(); longWalkJob = null
                            Logx.d("svc", "walk: ended (still ${WALK_END_STILL_MS / 1000}s) — presence scan stopped")
                            want(null)
                        } finally {
                            runCatching { if (wl?.isHeld == true) wl.release() }
                        }
                    }
                } else if (!walking && (desiredScan.value != null || deps.ble.hasPresenceRegistration)) {
                    // Resumed WALK policy (or restarted process) while STILL on a wake-up-sensor phone: disarm.
                    want(null)
                }
            }
        }
    }

    /**
     * Open a SIGMOTION ACTIVE window (no-wake-up phones). Entered by significant motion ([lowLatency] =
     * true: approach - LOW_LATENCY for [SIG_LOWLAT_MS] then BALANCED), by a walk-away lock, or by a car-BT
     * (HFP) disconnect on exit ([lowLatency] = false: BALANCED throughout).
     *
     * The window HOLDS the keep-alive wakelock (via [sigMotionActive]) so the non-wake-up step detector and
     * the monitor loop run - i.e. the monitor polls RSSI / unlocks / locks exactly as on a wake-up phone;
     * this coroutine only keeps the CPU up and drives the presence-scan mode. It closes on [SIG_STILL_STOP_MS]
     * of continuous STILL (you've stopped - the sensor / a BT event will wake us next time) or a
     * [SIG_ACTIVE_MAX_MS] cap, then drops back to the LOW_POWER baseline. Single-flight: a re-trigger while a
     * window is already open is ignored and the open window keeps running.
     */
    private fun enterSigActive(deps: Deps, lowLatency: Boolean, reason: String, retainRangeHint: Boolean = false) {
        if (deps.motion.source != MotionMonitor.Source.SIGMOTION) return
        // A motion or headset callback can race the policy collector. Check at entry as well.
        val cfg = deps.config.current()
        if (presencePolicy(cfg.isAutoProximityEnabled && cfg.presenceOffloadEnabled,
                deps.ble.adapterEnabled.value, deps.ble.keyVin.value != null,
                deps.parkedInKeyExclusion.value, WearLinkArbiter.linkSuspended.value) != PresencePolicy.WALK) return
        if (sigActiveJob?.isActive == true) return
        sigActiveJob = scope.launch {
            sigMotionActive.value = true   // manageWakeLock holds the CPU for the whole window
            val mode = if (lowLatency) DkBleManager.PresenceMode.WALKING else DkBleManager.PresenceMode.LONG_WALK
            desiredScan.value = mode
            if (deps.ble.bluetoothAvailable) deps.ble.armPresenceScan(mode, retainRangeHint = retainRangeHint)
            Logx.d("svc", "sig-active ENTER ($reason) scan=$mode")
            val easeScan = if (lowLatency) launch {
                delay(SIG_LOWLAT_MS)
                desiredScan.value = DkBleManager.PresenceMode.LONG_WALK
                if (deps.ble.bluetoothAvailable) deps.ble.armPresenceScan(DkBleManager.PresenceMode.LONG_WALK)
                Logx.d("svc", "sig-active: scan BALANCED")
            } else null
            try {
                val still = withTimeoutOrNull(SIG_ACTIVE_MAX_MS) {
                    deps.motion.state.awaitSustainedStillness(SIG_STILL_STOP_MS)
                }
                Logx.d("svc", "sig-active: closing on " + if (still == null) "time limit" else "sustained stillness")
            } finally {
                easeScan?.cancel()
                if (sigActiveJob === coroutineContext[Job]) {
                    sigMotionActive.value = false
                    if (isActive && autoProximityWanted(deps) && deps.config.config.value.presenceOffloadEnabled) {
                        desiredScan.value = DkBleManager.PresenceMode.BACKGROUND
                        if (deps.ble.bluetoothAvailable) deps.ble.armPresenceScan(DkBleManager.PresenceMode.BACKGROUND)
                    }
                    sigActiveJob = null
                }
                Logx.d("svc", "sig-active EXIT ($reason)")
            }
        }
    }

    /**
     * Register the car hands-free (HFP) disconnect receiver (SIGMOTION phones). When you drive, you sit
     * STILL in the car with no wakelock held; significant motion is slow to notice you getting out. The
     * car's HFP link dropping is an instant, reliable "exited the car" signal - so, while the car is
     * unlocked-by-us (between an unlock and the next lock), we open an ACTIVE window to catch the walk-away
     * lock without having held a wakelock the whole drive. Idempotent.
     */
    private fun ensureBtExitReceiver(deps: Deps) {
        if (btExitReceiver != null) return
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) {
                if (i?.action != BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED) return
                if (i.getIntExtra(BluetoothProfile.EXTRA_STATE, -1) != BluetoothProfile.STATE_DISCONNECTED) return
                @Suppress("DEPRECATION")
                val device = i.getParcelableExtra<android.bluetooth.BluetoothDevice>(android.bluetooth.BluetoothDevice.EXTRA_DEVICE)
                val carAudio = try {
                    device?.bluetoothClass?.deviceClass == android.bluetooth.BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO
                } catch (denied: SecurityException) { false }
                if (carAudio && deps.motion.source == MotionMonitor.Source.SIGMOTION && deps.proximity.isUnlocked) {
                    Logx.d("svc", "car BT (HFP) disconnected while unlocked - sig-active (car exit)")
                    enterSigActive(deps, lowLatency = false, "car-bt-disconnect")
                }
            }
        }
        val filter = IntentFilter(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
                registerReceiver(r, filter, android.Manifest.permission.BLUETOOTH_PRIVILEGED, null, Context.RECEIVER_EXPORTED)
            else @Suppress("UnspecifiedRegisterReceiverFlag") registerReceiver(r, filter)
            btExitReceiver = r
        }.onFailure { Logx.w("svc", "bt-exit receiver register failed: ${it.message}") }
    }

    /** Wake a STILL-idling locked BLE session when the user turns the screen on (zero battery cost). */
    private fun ensureScreenOnReceiver(deps: Deps) {
        if (screenOnReceiver != null) return
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) {
                if (i?.action != Intent.ACTION_SCREEN_ON) return
                deps.proximity.onScreenOn()
            }
        }
        val filter = IntentFilter(Intent.ACTION_SCREEN_ON)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
                registerReceiver(r, filter, Context.RECEIVER_NOT_EXPORTED)
            else @Suppress("UnspecifiedRegisterReceiverFlag") registerReceiver(r, filter)
            screenOnReceiver = r
        }.onFailure { Logx.w("svc", "screen-on receiver register failed: ${it.message}") }
    }

    /** Inbox fallback. Seed the first successful page of each feed without replaying history. */
    private suspend fun pollCarMessages(deps: Deps) {
        val prefs = getSharedPreferences(CAR_MSG_PREFS, Context.MODE_PRIVATE)
        deps.config.config.map { cfg ->
            if (cfg.overseasReady && cfg.accessToken.isNotBlank()) CarNotifier.accountKey(cfg) to cfg.vin else null
        }.distinctUntilChanged().collectLatest { target ->
            val (account, vin) = target ?: return@collectLatest
            var poll = InboxPoll()
            while (currentCoroutineContext().isActive) {
                com.openzeekr.app.util.catchingFailure {
                    val firstPoll = System.currentTimeMillis()
                    val result = deps.inbox.pollMessages(poll)
                    if (result !is com.openzeekr.app.remote.CallResult.Ok) return@catchingFailure
                    val current = deps.config.current()
                    if (!current.overseasReady || current.accessToken.isBlank() || current.vin != vin ||
                        CarNotifier.accountKey(current) != account) return@catchingFailure
                    Logx.d("messages", "Inbox summary checked, feeds read=" + result.value.feeds.size)
                    val baselineKey = "since_$account"
                    val initialPoll = !prefs.contains(baselineKey)
                    val baseline = prefs.getLong(baselineKey, firstPoll)
                    if (initialPoll) prefs.edit().putLong(baselineKey, baseline).apply()
                    for ((feed, rows) in result.value.feeds) {
                        val key = account + "_" + notificationDigest(feed)
                        val known = prefs.contains(key)
                        val last = InboxWatermark(prefs.getLong(key, baseline), prefs.getStringSet(key + "_ids", null).orEmpty())
                        if (known || !initialPoll) {
                            rows.filter(last::isNew).sortedBy { it.timeMs }.forEach {
                                CarNotifier.notify(this@ProximityService, CarNotifier.Source.INBOX, it, account)
                            }
                        }
                        val next = if (known) last.advance(rows) else InboxWatermark.seed(rows)
                        if (!known || next != last) {
                            prefs.edit().putLong(key, next.time).putStringSet(key + "_ids", next.ids).apply()
                        }
                    }
                }.onFailure {
                    poll = InboxPoll()
                    Logx.w("messages", "Inbox refresh failed")
                }
                delay(CAR_MSG_POLL_MS)
            }
        }
    }

    private fun startInForeground() {
        createChannel()
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.proximity_notif_title))
            .setContentText(getString(R.string.proximity_notif_text))
            .setSmallIcon(R.drawable.ic_zeekrmate_notification)
            .setOngoing(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
        ServiceCompat.startForeground(this, NOTIF_ID, notification, type)
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(NotificationManager::class.java)
            if (mgr.getNotificationChannel(CHANNEL_ID) == null) {
                mgr.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, getString(R.string.proximity_channel_name), NotificationManager.IMPORTANCE_LOW)
                )
            }
        }
    }

    companion object {
        private const val WAKELOCK_TAG = "openzeekr:dk-keepalive"
        private const val CHANNEL_ID = "proximity"
        private const val NOTIF_ID = 42
        private const val RECONNECT_INTERVAL_MS = 8_000L
        // Coalesce stop/start noise. Only another real walk can begin a scan after this interval.
        private const val WALK_REARM_MS = 20_000L
        /** Walk-driven presence scan: LOW_LATENCY for this long, then BALANCED. */
        private const val LONG_WALK_AFTER_MS = 5 * 60_000L
        /** Still for this long (after the step detector's own ~5 s) = walk over: presence scan stopped. */
        private const val WALK_END_STILL_MS = 30_000L
        private const val WALK_END_WAKELOCK_TAG = "openzeekr:walk-end"
        /** Inbox fallback also covers missed push alerts. */
        private const val CAR_MSG_POLL_MS = 5 * 60 * 1000L
        private const val CAR_MSG_PREFS = "car_notify"

        /** BleScanReceiver → service: the car's advert just entered range (FIRST_MATCH). */
        const val ACTION_PRESENT = "com.openzeekr.app.ble.PROX_PRESENT"
        const val EXTRA_MAC = "mac"

        // SIGMOTION ACTIVE window (no wake-up motion sensor):
        /** Approach entry: LOW_LATENCY for this long, then ease to BALANCED. */
        private const val SIG_LOWLAT_MS = 5 * 60_000L
        /** Hard cap on an ACTIVE window (walking non-stop); then drop the wakelock + LOW_POWER baseline. */
        private const val SIG_ACTIVE_MAX_MS = 30 * 60_000L
        /** Continuous STILL this long inside an ACTIVE window closes it. */
        private const val SIG_STILL_STOP_MS = 30_000L

        fun start(context: Context) {
            val i = Intent(context, ProximityService::class.java)
            runCatching { ContextCompat.startForegroundService(context, i) }
                .onFailure { Logx.w("svc", "Key service unavailable: ${it.javaClass.simpleName}") }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ProximityService::class.java))
        }

        /** Woken by the offloaded scan: car is nearby — engage (connect + approach). Returns false if
         *  the system refused the service start (e.g. background FGS-start restriction). */
        fun notifyPresent(context: Context, mac: String?): Boolean {
            val i = Intent(context, ProximityService::class.java)
                .setAction(ACTION_PRESENT)
                .putExtra(EXTRA_MAC, mac)
            return runCatching { ContextCompat.startForegroundService(context, i) }
                .onFailure { Logx.w("svc", "presence: startForegroundService failed: ${it.javaClass.simpleName}: ${it.message}") }
                .isSuccess
        }

    }
}

@OptIn(FlowPreview::class)
internal suspend fun Flow<MotionMonitor.Motion>.awaitSustainedStillness(dwellMs: Long) =
    debounce(dwellMs).first { it == MotionMonitor.Motion.STILL }

/** Turning the radio off invalidates every scan, including one waiting for Home to clear. */
internal suspend fun Flow<Boolean>.whileBluetoothOn(keepConnected: suspend () -> Unit) =
    distinctUntilChanged().collectLatest { enabled -> if (enabled) keepConnected() }

/** Hold through service startup. A pre-existing motion lock alone cannot bridge a new connection. */
internal fun canReleaseBridge(state: DkBleManager.State, serviceAwake: Boolean): Boolean = when (state) {
    DkBleManager.State.SESSION_READY -> true
    DkBleManager.State.CONNECTING, DkBleManager.State.CONNECTED -> serviceAwake
    else -> false
}

internal enum class PresencePolicy { OFF, BACKGROUND, WALK }

internal fun presencePolicy(enabled: Boolean, bluetooth: Boolean, hasKey: Boolean, home: Boolean, borrowed: Boolean) = when {
    !enabled || !bluetooth || !hasKey -> PresencePolicy.OFF
    home || borrowed -> PresencePolicy.BACKGROUND
    else -> PresencePolicy.WALK
}

internal fun missingPresenceScan(
    desired: Flow<DkBleManager.PresenceMode?>,
    registered: Flow<DkBleManager.PresenceMode?>,
): Flow<Boolean> = combine(desired, registered) { wanted, active -> wanted != null && wanted != active }
    .distinctUntilChanged()

/** A scanner failure at Home needs local recovery only. Never exit the pause to reconnect or read the car. */
internal suspend fun Flow<Boolean>.awaitParkedKeyChange(
    retryMs: Long,
    scanMissing: Flow<Boolean> = flowOf(false),
    restoreScan: () -> Boolean,
) {
    var failures = 0
    while (true) {
        if (restoreScan()) {
            failures = 0
            val event = combine(this, scanMissing) { resume, missing -> resume to missing }
                .first { (resume, missing) -> resume || missing }
            if (event.first) return
        } else if (++failures >= 3) {
            first { it }
            return
        }
        if (withTimeoutOrNull(retryMs) { first { it } } == true) return
    }
}

private val DkBleManager.State.idle get() = this == DkBleManager.State.IDLE || this == DkBleManager.State.ERROR

internal fun needsKeyConnection(
    state: DkBleManager.State, offload: Boolean, initialProbe: Boolean, motion: MotionMonitor.Motion, nearby: Boolean,
): Boolean = state.idle && (!offload || initialProbe || (motion == MotionMonitor.Motion.MOVING && nearby))

/** Policy changes interrupt even the retry delay. Recheck the current state after backing off. */
internal suspend fun Flow<Boolean>.awaitKeyWork(needed: Flow<Boolean>, retryMs: Long) {
    if (retryMs > 0 && withTimeoutOrNull(retryMs) { first { it } } == true) return
    combine(this, needed) { changed, work -> changed || work }.first { it }
}

/** A new connection during a handover must yield too. The deadline covers a watch that never resumes. */
internal suspend fun Flow<Boolean>.awaitWatchReturn(link: StateFlow<DkBleManager.State>, remainingMs: Long) {
    val afterRelease = link.value
    withTimeoutOrNull(remainingMs) {
        combine(this@awaitWatchReturn, link) { suspended, state ->
            !suspended || (!state.idle && state != afterRelease)
        }.first { it }
    }
}
