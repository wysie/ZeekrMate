package com.openzeekr.app.ble

/** Keep sampling briefly if an arrival coincides with the previous action. Only a fresh near
 * sample can start an unlock. A timer or a Bluetooth connection alone cannot do so. */
internal class ApproachArrival {
    private val nearbySignal = SignalDwell(durationMs = NEARBY_DWELL_MS, maxGapMs = NEARBY_GAP_MS)
    private val departureSignal = SignalDwell(durationMs = DEPARTURE_DWELL_MS, maxGapMs = 4_500)
    // Two-tier walk-away confirmation: edge-far (<= lockThresh) requires 4 s sustained weakness
    // to reject body-shadowing around a large car; deep-far (<= lockThresh - 8 dB) locks in 1.5 s
    // once at least 4 rapid samples confirm a clear departure. Independent counters ensure a single
    // deep blip followed by marginal readings cannot inherit the fast path.
    private val edgeWalkAway = SignalDwell(durationMs = EDGE_WALK_AWAY_MS, maxGapMs = WALK_AWAY_GAP_MS)
    private val deepWalkAway = SignalDwell(
        durationMs = DEEP_WALK_AWAY_MS,
        maxGapMs = WALK_AWAY_GAP_MS,
        minSamples = DEEP_WALK_AWAY_MIN_SAMPLES,
    )
    private var departureProbeAt: Long? = null
    private var lastDistantAt: Long? = null
    private var idleDepartureReady = false
    var unlockedVin: String? = null
        private set
    private var unlockSentAt = 0L
    private var lastLockAt = 0L
    val unlockedByApproach get() = unlockedVin != null
    var waitingForDepartureVin: String? = null
        private set
    val waitingForDeparture get() = waitingForDepartureVin != null
    // Connecting to the key while leaving an exclusion is not walking up to the car.
    // The trip can justify a departure check, never a command by itself.
    private var ridingVin: String? = null
    private var rangeVin: String? = null
    // Consumed by one status check. The trip guard can outlive that check.
    private var checkOnDepartureVin: String? = null
    private var reconnectUntil: Long? = null
    private var actedVin: String? = null
    private var retryUntil = 0L

    val canApproach get() = !waitingForDeparture && ridingVin == null && actedVin == null && !unlockedByApproach
    val awaitingDepartureRearm get() = !unlockedByApproach && (waitingForDeparture || ridingVin != null || actedVin != null)

    /** Waking from a sustained STILL period directly into sustained far readings confirms the
     * phone was away while polling was paused, without allowing a single RSSI spike to rearm. */
    fun onResumedAfterIdle(idleMs: Long) {
        if (awaitingDepartureRearm && idleMs >= DEPARTURE_DWELL_MS) idleDepartureReady = true
    }

    fun reset() {
        onDeparture()
        unlockSentAt = 0L
        lastLockAt = 0L
    }

    fun onTripFromHome(vin: String, now: Long) {
        if (unlockedVin != null || waitingForDeparture) return
        holdUntilDeparture(vin)
        // Don't suppress a later approach if this phone never connects during the trip.
        reconnectUntil = now + FIRST_TRIP_LINK_MS
    }

    /** A strong signal inside the car is not another arrival. Reuse the trip guard without
     * pretending we sent an unlock or taking ownership of walk-away locking. */
    private fun holdUntilDeparture(vin: String) {
        ridingVin = vin
        checkOnDepartureVin = vin
        reconnectUntil = null
        cancelRetry()
        clearRange()
    }

    /** A BLE relock after our approach unlock (e.g. drive-away auto-lock) or credible in-vehicle
     * motion retires the privileged fast-path unlock latch while keeping departure monitoring active
     * so the post-drive exit still runs a fresh parked-car check. */
    fun observeBluetoothLockAfterUnlock(vin: String, lockedAtMs: Long): Boolean {
        if (unlockedVin != vin || lockedAtMs <= unlockSentAt || lockedAtMs <= lastLockAt) return false
        unlockedVin = null
        lastLockAt = lockedAtMs
        holdUntilDeparture(vin)
        return true
    }

    /** Persist a driving guard when Activity Recognition detects IN_VEHICLE even if STILL later
     * clears MotionMonitor.inVehicle. */
    fun onInVehicle(vin: String): Boolean {
        if (vin.isBlank() || (unlockedVin == null && ridingVin == vin)) return false
        if (unlockedVin == vin) unlockedVin = null
        if (waitingForDepartureVin == vin) waitingForDepartureVin = null
        holdUntilDeparture(vin)
        return true
    }

    /** Consume this arrival only when an unlock command is actually attempted (sent or recovered). */
    fun onUnlockAttempted(vin: String) {
        if (vin.isNotBlank()) actedVin = vin
    }

    /** Recheck after any asynchronous work. Real vehicle contradictions inhibit until departure;
     * transient states (STALE, INCOMPLETE, UNAVAILABLE, MOTION_BLOCKED) defer without consuming
     * a qualified approach so a later fresh reading can retry cleanly. */
    fun permitsUnlock(
        vin: String,
        state: ApproachVehicleCheck.State,
        hasApproachEvidence: Boolean = false,
    ): Boolean {
        if (ridingVin != null || waitingForDeparture || unlockedByApproach) return false
        if (state.confirmsApproach) return true
        if (hasApproachEvidence && state in TRANSIENT_APPROACH_STATES) {
            if (actedVin == vin || actedVin == "") actedVin = null
            cancelRetry()
            return false
        }
        holdUntilDeparture(vin)
        return false
    }

    fun onAuthenticatedDrop(vin: String, now: Long, lossDelay: Long) {
        rangeVin = null
        // A cancelled or unacknowledged attempt still consumes this arrival.
        // A sustained disconnect permits a new approach, a brief dropout does not.
        val sameActed = actedVin != null && (actedVin == vin || actedVin == "")
        if (ridingVin == vin || (sameActed && !unlockedByApproach)) reconnectUntil = now + lossDelay
        if (ridingVin != vin) checkOnDepartureVin = null
    }

    fun onAuthenticatedLink(vin: String, now: Long) {
        val changedCar = (ridingVin != null && ridingVin != vin) ||
            (actedVin != null && actedVin != "" && actedVin != vin)
        if (changedCar || reconnectUntil?.let { now >= it } == true) onDeparture()
        reconnectUntil = null
    }

    fun onDeparture() {
        checkOnDepartureVin = null
        ridingVin = null
        reconnectUntil = null
        unlockedVin = null
        waitingForDepartureVin = null
        actedVin = null
        clearRange()
        cancelRetry()
    }

    fun onUnlockConfirmed(vin: String, sentAt: Long) {
        unlockedVin = vin
        actedVin = vin
        reconnectUntil = null
        unlockSentAt = sentAt
        clearRange()
    }

    /** A door-state transition belongs to this approach only if the car reported it after our
     * unlock. An explicitly confirmed manual lock also takes precedence before the first approach. */
    fun onVehicleLocked(vin: String, lockedAt: Long, now: Long, manual: Boolean): Boolean {
        if (lockedAt <= lastLockAt || lockedAt <= unlockSentAt) return false
        if (unlockedVin != vin && !(manual && unlockedVin == null)) return false
        val alreadyAway = lastDistantAt?.let { now - it in 0L..NEARBY_GAP_MS } == true
        onDeparture()
        lastLockAt = lockedAt
        waitingForDepartureVin = vin.takeUnless { alreadyAway }
        return true
    }

    /** A separate unlock can follow a lock without the phone ever leaving the cabin.
     * Restore one parked-car check on departure. Keep approach inhibited and never
     * treat the report as a successful unlock command from this phone. */
    fun observeUnlockAfterLock(vin: String, reading: BluetoothLockReading?, now: Long): Boolean {
        if (waitingForDepartureVin != vin || reading == null || reading.locked ||
            !reading.freshAt(now) || reading.reportedAtMs <= lastLockAt) return false
        waitingForDepartureVin = null
        holdUntilDeparture(vin)
        return true
    }

    fun clearRange() {
        nearbySignal.reset()
        departureSignal.reset()
        edgeWalkAway.reset()
        deepWalkAway.reset()
        lastDistantAt = null
        departureProbeAt = null
        idleDepartureReady = false
    }

    fun probingDeparture(now: Long) = departureProbeAt?.let { now - it in 0L until PROBE_WINDOW_MS } == true

    fun quietReadDelayMs(now: Long, normalMs: Long = QUIET_READ_MS): Long {
        return if (probingDeparture(now)) minOf(PROBE_READ_MS, normalMs) else normalMs
    }

    data class Departure(val vin: String, val needsReport: Boolean)

    /** A trip or sustained authenticated proximity allows one check on departure.
     * Only our own confirmed unlock can skip the vehicle check. */
    fun connectedDeparture(
        now: Long, vin: String?, near: Boolean, far: Boolean, rawFar: Boolean,
        cooling: Boolean, lockEnabled: Boolean, deepFar: Boolean = false,
    ): Departure? {
        if (rangeVin != vin) {
            rangeVin = vin
            if (checkOnDepartureVin != vin) checkOnDepartureVin = null
            clearRange()
        }
        val canObserve = lockEnabled && !vin.isNullOrBlank() && !waitingForDeparture
        if (!canObserve) checkOnDepartureVin = null
        if (nearbySignal.sample(now, canObserve && near)) checkOnDepartureVin = vin
        // observeRange clears the trip guard when the departure completes.
        val confirmed = unlockedVin
        val candidate = confirmed ?: checkOnDepartureVin
        val eligible = canObserve && candidate == vin
        val departed = observeRange(now, near, far, probeOnWeakSignal = rawFar,
            actionCoolingDown = cooling, walkAwayEnabled = eligible, deepFar = deepFar)
        if (!departed || candidate == null) return null
        if (ridingVin == null) {
            onDeparture()
        } else {
            // A short dip can start a check, but must not rearm approach inside the car.
            // Keep the longer departure evidence if the check is cancelled or inconclusive.
            checkOnDepartureVin = null
            departureProbeAt = null
            edgeWalkAway.reset()
            deepWalkAway.reset()
        }
        if (!eligible) return null
        return Departure(candidate, needsReport = confirmed == null)
    }

    /** An unlocked car locks after sustained weak readings (two-tier: 1.5 s deep-far or 4 s
     * edge-far). After a lock at the door, rearming approach still requires a sustained departure.
     * A cooldown gates actions while allowing the phone to collect fresh readings. */
    fun observeRange(now: Long, near: Boolean, far: Boolean, probeOnWeakSignal: Boolean = false,
                     actionCoolingDown: Boolean = false, walkAwayEnabled: Boolean = unlockedByApproach,
                     deepFar: Boolean = false): Boolean {
        // The first weak raw sample can precede the filtered crossing by a whole quiet read.
        // It can speed up observation, but only consecutive confirmed far samples count below.
        if (near || !walkAwayEnabled) {
            departureProbeAt = null
        } else if (probeOnWeakSignal) {
            val start = departureProbeAt
            if (start == null || now - start >= PROBE_WINDOW_MS + QUIET_READ_MS) departureProbeAt = now
        }
        if (!far) idleDepartureReady = false
        val sustainedDeparture = departureSignal.sample(now, far)
        // The 1 s post-idle shortcut may only rearm an inhibited approach when no walk-away
        // lock check is active — never bypass the two-tier walk-away dwell to initiate a lock.
        val idleRearm = idleDepartureReady && far && departureSignal.heldFor(now) >= NEARBY_DWELL_MS
        val departed = sustainedDeparture || idleRearm
        val edgeConfirmed = edgeWalkAway.sample(now, walkAwayEnabled && far)
        val deepConfirmed = deepWalkAway.sample(now, walkAwayEnabled && far && deepFar)
        val walkedAway = edgeConfirmed || deepConfirmed
        if (near) lastDistantAt = null
        if (far && departureSignal.heldFor(now) >= NEARBY_DWELL_MS) lastDistantAt = now
        if (actionCoolingDown) return false
        if (sustainedDeparture && awaitingDepartureRearm) {
            onDeparture()
        } else if (idleRearm && awaitingDepartureRearm) {
            // Rearm approach unlock after waking already far from a long STILL idle without
            // wiping any pending walk-away departure counters (so two-tier walk-away still runs).
            ridingVin = null
            reconnectUntil = null
            waitingForDepartureVin = null
            actedVin = null
            idleDepartureReady = false
            cancelRetry()
        }
        return walkedAway || sustainedDeparture
    }

    fun cancelRetry() {
        retryUntil = 0L
    }

    /** Restore departure observation when an in-flight walk-away check is cancelled by returning
     * to the door or deferred by an open door, so a later walk-away still locks after fresh
     * sustained far readings. */
    fun restoreDepartureCheck(vin: String) {
        if (unlockedVin != null || waitingForDeparture) return
        checkOnDepartureVin = vin
        departureProbeAt = null
        edgeWalkAway.reset()
        deepWalkAway.reset()
        departureSignal.reset()
    }

    fun awaitingSample(now: Long) = now < retryUntil

    fun sample(now: Long, near: Boolean, far: Boolean, eligible: Boolean, blocked: Boolean,
               vin: String = ""): Boolean {
        if (far) cancelRetry()
        if (!canApproach || !eligible) {
            cancelRetry()
            return false
        }
        // A sample between thresholds is neither an arrival nor a departure.
        // Preserve the existing sampling deadline until a fresh near or far reading.
        if (!near) return false
        // The filtered crossing is the trigger. Only an action already
        // in progress or its cooldown can postpone it.
        if (blocked) {
            if (retryUntil == 0L) retryUntil = now + 15_000L
            return false
        }
        actedVin = vin
        retryUntil = 0L
        return true
    }

    private companion object {
        const val FIRST_TRIP_LINK_MS = 90_000L
        const val DEPARTURE_DWELL_MS = 5_000L
        const val QUIET_READ_MS = 3_000L
        const val PROBE_READ_MS = 500L
        const val PROBE_WINDOW_MS = 7_000L
        const val EDGE_WALK_AWAY_MS = 4_000L
        const val DEEP_WALK_AWAY_MS = 1_500L
        const val DEEP_WALK_AWAY_MIN_SAMPLES = 4
        const val WALK_AWAY_GAP_MS = 900L
        const val NEARBY_DWELL_MS = 1_000L
        const val NEARBY_GAP_MS = 1_500L
        val TRANSIENT_APPROACH_STATES = setOf(
            ApproachVehicleCheck.State.STALE,
            ApproachVehicleCheck.State.INCOMPLETE,
            ApproachVehicleCheck.State.UNAVAILABLE,
            ApproachVehicleCheck.State.MOTION_BLOCKED,
            ApproachVehicleCheck.State.WAITING_FOR_STATUS,
        )
    }
}

/** Elapsed time counts only between consecutive matching observations. */
internal class SignalDwell(
    private val durationMs: Long,
    private val maxGapMs: Long,
    private val minSamples: Int = 2,
) {
    private var first = 0L
    private var previous: Long? = null
    private var samples = 0

    fun reset() {
        previous = null
        samples = 0
    }

    fun heldFor(now: Long): Long = if (previous == now) now - first else 0L

    fun sample(now: Long, matches: Boolean): Boolean {
        if (!matches) {
            reset()
            return false
        }
        if (previous?.let { now - it in 0L..maxGapMs } != true) {
            first = now
            samples = 1
        } else {
            samples++
        }
        previous = now
        return now - first >= durationMs && samples >= minSamples
    }
}
