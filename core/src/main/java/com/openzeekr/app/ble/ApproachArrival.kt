package com.openzeekr.app.ble

/** Keep sampling briefly if an arrival coincides with the previous action. Only a fresh near
 * sample can start an unlock. A timer or a Bluetooth connection alone cannot do so. */
internal class ApproachArrival {
    private val returnSignal = SignalDwell(durationMs = RETURN_DWELL_MS, maxGapMs = RETURN_GAP_MS)
    private val nearbySignal = SignalDwell(durationMs = RETURN_DWELL_MS, maxGapMs = RETURN_GAP_MS)
    private val departureSignal = SignalDwell(durationMs = 5_000, maxGapMs = 4_500)
    private val connectedWalkAway = SignalDwell(durationMs = PROBE_READ_MS, maxGapMs = 1_500)
    private var departureProbeAt: Long? = null
    private var lastDistantAt: Long? = null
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
    private var lastClose: Long? = null
    private var acted = false
    private var retryUntil = 0L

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

    /** Recheck after any asynchronous work. Even a later locked report while still inside
     * (e.g. the doors lock when driving off) must not turn this into a new approach. */
    fun permitsUnlock(vin: String, state: ApproachVehicleCheck.State): Boolean {
        if (ridingVin != null || waitingForDeparture || unlockedByApproach) return false
        if (state.confirmsApproach) return true
        holdUntilDeparture(vin)
        return false
    }

    fun onAuthenticatedDrop(vin: String, now: Long, lossDelay: Long) {
        rangeVin = null
        if (ridingVin == vin) reconnectUntil = now + lossDelay
        else checkOnDepartureVin = null
    }

    fun onAuthenticatedLink(vin: String, now: Long) {
        val trip = ridingVin ?: return
        if (vin != trip || reconnectUntil?.let { now >= it } == true) onDeparture()
        reconnectUntil = null
    }

    fun onDeparture() {
        checkOnDepartureVin = null
        ridingVin = null
        reconnectUntil = null
        unlockedVin = null
        waitingForDepartureVin = null
        acted = false
        clearRange()
        cancelRetry()
    }

    fun onUnlockConfirmed(vin: String, sentAt: Long) {
        unlockedVin = vin
        unlockSentAt = sentAt
        clearRange()
    }

    /** A door-state transition belongs to this approach only if the car reported it after our
     * unlock. An explicitly confirmed manual lock also takes precedence before the first approach. */
    fun onVehicleLocked(vin: String, lockedAt: Long, now: Long, manual: Boolean): Boolean {
        if (lockedAt <= lastLockAt || lockedAt <= unlockSentAt) return false
        if (unlockedVin != vin && !(manual && unlockedVin == null)) return false
        val alreadyAway = lastDistantAt?.let { now - it in 0L..RETURN_GAP_MS } == true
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
        connectedWalkAway.reset()
        lastDistantAt = null
        departureProbeAt = null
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
        cooling: Boolean, lockEnabled: Boolean,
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
            actionCoolingDown = cooling, walkAwayEnabled = eligible)
        if (!departed || candidate == null) return null
        if (ridingVin == null) {
            onDeparture()
        } else {
            // A short dip can start a check, but must not rearm approach inside the car.
            // Keep the longer departure evidence if the check is cancelled or inconclusive.
            checkOnDepartureVin = null
            departureProbeAt = null
            connectedWalkAway.reset()
        }
        if (!eligible) return null
        return Departure(candidate, needsReport = confirmed == null)
    }

    /** An unlocked car can lock on closely spaced far readings. After a lock at the door,
     * rearming approach still requires a sustained departure. A cooldown gates actions while
     * allowing the phone to collect fresh readings. */
    fun observeRange(now: Long, near: Boolean, far: Boolean, probeOnWeakSignal: Boolean = false,
                     actionCoolingDown: Boolean = false, walkAwayEnabled: Boolean = unlockedByApproach): Boolean {
        // The first weak raw sample can precede the filtered crossing by a whole quiet read.
        // It can speed up observation, but only consecutive confirmed far samples count below.
        if (near || !walkAwayEnabled) {
            departureProbeAt = null
        } else if (probeOnWeakSignal) {
            val start = departureProbeAt
            if (start == null || now - start >= PROBE_WINDOW_MS + QUIET_READ_MS) departureProbeAt = now
        }
        val departed = departureSignal.sample(now, far)
        val walkedAway = connectedWalkAway.sample(now, walkAwayEnabled && far)
        if (near) lastDistantAt = null
        if (far && departureSignal.heldFor(now) >= RETURN_DWELL_MS) lastDistantAt = now
        if (actionCoolingDown) return false
        if (departed && (waitingForDeparture || ridingVin != null)) onDeparture()
        return walkedAway || departed
    }

    fun cancelRetry() {
        retryUntil = 0L
        lastClose = null
        returnSignal.reset()
    }

    fun awaitingSample(now: Long) = now < retryUntil

    fun sample(now: Long, near: Boolean, far: Boolean, eligible: Boolean, blocked: Boolean,
               minorDip: Boolean = false, resumedAtDoor: Boolean = false): Boolean {
        if (far) {
            acted = false
            cancelRetry()
        }
        // One noisy raw sample may interrupt a walk while the filtered value
        // stays close. A dip never authorizes a command or extends the window.
        if (!near && !(minorDip && lastClose?.let { now - it in 0..300L } == true)) {
            returnSignal.reset()
            lastClose = null
        }
        if (waitingForDeparture || ridingVin != null || !eligible || acted) {
            cancelRetry()
            return false
        }
        // A sample between thresholds is neither an arrival nor a departure.
        // Preserve the existing sampling deadline until a fresh near or far reading.
        if (!near) return false
        lastClose = now
        val stable = returnSignal.sample(now, matches = true) || resumedAtDoor
        if (blocked || !stable) {
            if (retryUntil == 0L) retryUntil = now + 15_000L
            return false
        }
        acted = true
        retryUntil = 0L
        return true
    }

    private companion object {
        const val FIRST_TRIP_LINK_MS = 90_000L
        const val QUIET_READ_MS = 3_000L
        const val PROBE_READ_MS = 500L
        const val PROBE_WINDOW_MS = 7_000L
        const val RETURN_DWELL_MS = 1_000L
        const val RETURN_GAP_MS = 1_500L
    }
}

/** Elapsed time counts only between consecutive matching observations. */
internal class SignalDwell(private val durationMs: Long, private val maxGapMs: Long) {
    private var first = 0L
    private var previous: Long? = null

    fun reset() {
        previous = null
    }

    fun heldFor(now: Long): Long = if (previous == now) now - first else 0L

    fun sample(now: Long, matches: Boolean): Boolean {
        if (!matches) {
            reset()
            return false
        }
        if (previous?.let { now - it in 0L..maxGapMs } != true) first = now
        previous = now
        return now - first >= durationMs
    }
}
