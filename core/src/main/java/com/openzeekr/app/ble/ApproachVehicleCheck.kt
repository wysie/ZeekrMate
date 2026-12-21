package com.openzeekr.app.ble

import com.openzeekr.app.net.model.reportedPanelOpen
import com.openzeekr.app.remote.VehicleSnapshot
import com.openzeekr.app.util.Logx

/** Evidence collected from existing authenticated RSSI samples. A strong signal
 * at startup or after a reconnect could just be the phone in the cabin. */
internal class ApproachPath {
    private val distant = SignalDwell(durationMs = 1_000, maxGapMs = 4_500)
    private var period: BluetoothLockReading? = null
    private var evidence: Evidence? = null

    class Evidence(private val period: BluetoothLockReading, private val lastFar: Long) {
        var reachedDoor = false
            internal set

        fun matches(report: BluetoothEntryReport, tick: Long) =
            report.firstLockedReading === period && tick - lastFar in 0L..20_000L
    }

    fun reset() {
        period = null
        evidence = null
        distant.reset()
    }

    fun observe(tick: Long, now: Long, report: BluetoothEntryReport?, far: Boolean, moving: Boolean,
                near: Boolean = false, still: Boolean = false) {
        val first = report?.firstLockedReading
        // An expired report can anchor the walk, but can never authorize an unlock.
        if (first == null || report.lock?.locked != true || report.lock.reportedAtMs !in 1L..now) {
            reset()
            return
        }
        if (period !== first) {
            reset()
            period = first
        }
        // Stopping is allowed only after walking all the way into the close range.
        if (!moving && !(still && near && evidence?.reachedDoor == true)) {
            reset()
            return
        }
        if (distant.sample(tick, far)) evidence = Evidence(first, tick)
        evidence?.reachedDoor = near
    }

    fun take(): Evidence? = evidence.also { reset() }
}

/** A Bluetooth lock report and a measured approach are both required. The
 * cached dashboard can veto the attempt but never authorize one on its own. */
internal class ApproachVehicleCheck(
    private val vin: String,
    private val evidence: ApproachPath.Evidence?,
) {
    enum class State { BLE_LOCKED, WAITING_FOR_LOCK, NO_APPROACH, MOTION_BLOCKED, DOOR_OPEN, PARKED_LOCKED, UNLOCKED, IN_USE, INCOMPLETE, STALE, UNAVAILABLE }
    enum class Stage { CHECK, RECHECK, BEFORE_SEND }

    fun state(stage: Stage, entry: BluetoothEntryReport?, snapshot: VehicleSnapshot?,
              moving: Boolean, now: Long, tick: Long, waitingSince: Long? = null): State {
        val lock = entry?.lock
        val cached = snapshot?.takeIf { it.vin == vin && it.error == null }
        val status = cached?.status
        val at = status?.updateTime
        val recent = at != null && at > 0L && now - at in 0L..60_000L
        val basic = status?.basicVehicleStatus
        val safety = status?.additionalVehicleStatus?.drivingSafetyStatus
        val checkDoors = recent && lock != null && at / 1000 >= lock.reportedAtMs / 1000
        val approach = entry != null && evidence?.matches(entry, tick) == true
        val canWait = stage != Stage.BEFORE_SEND && approach && evidence?.reachedDoor == true &&
            lock?.locked == true && lock.reportedAtMs in 1L..now
        // A delayed packet from before the wait cannot finish it. Vehicle times
        // have one-second resolution, so include the second the wait began.
        val fresh = lock != null && lock.freshAt(now) &&
            (waitingSince == null || lock.reportedAtMs / 1000 >= waitingSince / 1000)
        val result = when {
            entry == null -> State.UNAVAILABLE
            lock == null -> State.INCOMPLETE
            !fresh && !canWait -> State.STALE
            !lock.locked -> State.UNLOCKED
            !moving -> State.MOTION_BLOCKED
            recent && inUseTrigger(basic?.speed, basic?.engineStatus) != null -> State.IN_USE
            // Bluetooth has whole-second timestamps. Prefer a conflicting unlock in a tie.
            checkDoors && cached.locked == false -> State.UNLOCKED
            checkDoors && safety != null && listOf(safety.doorOpenStatusDriver, safety.doorOpenStatusPassenger,
                safety.doorOpenStatusDriverRear, safety.doorOpenStatusPassengerRear).any { reportedPanelOpen(it) == true } ->
                State.DOOR_OPEN
            !approach -> State.NO_APPROACH
            !fresh -> State.WAITING_FOR_LOCK
            else -> State.BLE_LOCKED
        }
        if (Logx.isBleEnabled) ProximityDiagnostics.approach(vin, snapshot, now, stage, result, lock)
        return result
    }

    companion object {
        /** Leaving after a drive still needs a new, confirmed parked report. */
        fun departureState(vin: String, response: VehicleSnapshot?, latest: VehicleSnapshot?, now: Long,
                           lastLockAt: Long? = null): State {
            if (response?.vin != vin || response.error != null || latest?.vin != vin ||
                latest.error != null || latest.status != response.status) return State.UNAVAILABLE
            val at = response.status?.updateTime ?: return State.INCOMPLETE
            if (at <= 0L || now - at !in 0L..60_000L || lastLockAt != null && at <= lastLockAt) return State.STALE
            val basic = response.status.basicVehicleStatus
            if (inUseTrigger(basic?.speed, basic?.engineStatus) != null) return State.IN_USE
            if (basic?.engineStatus.isNullOrBlank() || basic.speed != 0) return State.INCOMPLETE
            return when (response.locked) {
                true -> State.PARKED_LOCKED
                false -> State.UNLOCKED
                null -> State.INCOMPLETE
            }
        }

        internal fun inUseTrigger(speed: Int?, engine: String?): String? {
            val moving = (speed ?: 0) > 0
            val powered = !engine.isNullOrBlank() && !engine.trim().equals("engine-off", true)
            return when {
                moving && powered -> "speed+engineStatus"
                moving -> "speed"
                powered -> "engineStatus"
                else -> null
            }
        }
    }
}
