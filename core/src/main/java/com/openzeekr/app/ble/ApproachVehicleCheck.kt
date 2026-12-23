package com.openzeekr.app.ble

import com.openzeekr.app.net.model.DrivingSafetyStatusVo
import com.openzeekr.app.net.model.anyReportedOpen
import com.openzeekr.app.net.model.hasStationaryReading
import com.openzeekr.app.net.model.reportedPanelOpen
import com.openzeekr.app.remote.VehicleSnapshot
import com.openzeekr.app.util.Logx

/** A walk can begin outside Bluetooth range or while the key is connected.
 * Both paths must finish on the same uninterrupted locked session. */
internal class ApproachPath {
    private var period: BluetoothLockReading? = null
    private val distant = SignalDwell(durationMs = 1_000L, maxGapMs = 4_500L)
    private var evidence: Evidence? = null
    private var startedAt = 0L
    private var paused = false

    class Evidence(private val period: BluetoothLockReading, val lastFar: Long) {
        var reachedDoor = false
            internal set

        fun matches(report: BluetoothEntryReport, tick: Long) =
            report.firstLockedReading === period && tick - lastFar in 0L..20_000L
    }

    fun reset() {
        period = null
        distant.reset()
        evidence = null
        paused = false
    }

    fun pause() {
        distant.reset()
        paused = true
    }

    /** The car was out of range during the walk. Authentication may finish
     * right at the door, before we ever get a distant signal reading. */
    fun onDiscovery(report: BluetoothEntryReport, outsideAt: Long, tick: Long) {
        reset()
        val first = report.firstLockedReading ?: return
        period = first
        startedAt = tick
        evidence = Evidence(first, outsideAt)
    }

    fun samplingStart(tick: Long) = period != null && tick - startedAt in 0L until 3_000L

    fun observe(tick: Long, now: Long, report: BluetoothEntryReport?, far: Boolean, moving: Boolean,
                near: Boolean = false, rawNear: Boolean = near) {
        val first = report?.firstLockedReading
        // A silent key can anchor an approach, but its old lock cannot authorize entry.
        if (!moving || first == null || report.lock?.locked != true || report.lock.reportedAtMs !in 1L..now) {
            reset()
            return
        }
        if (period !== first) {
            reset()
            period = first
            startedAt = tick
        }
        // Do not carry distance across a wake already inside the cabin, even
        // when the filter still contains weak samples from before sleep.
        if (paused && (near || rawNear)) evidence = null
        paused = false
        if (distant.sample(tick, far)) evidence = Evidence(first, tick)
        evidence?.reachedDoor = near
    }

    fun take(): Evidence? = evidence.also { reset() }
}

/** A measured approach on the same continuously locked Bluetooth session is mandatory.
 * A silent key can use a newer, complete dashboard report to confirm the lock. */
internal class ApproachVehicleCheck(
    private val vin: String,
    private val evidence: ApproachPath.Evidence?,
) {
    enum class State {
        BLE_LOCKED, CLOUD_LOCKED, WAITING_FOR_STATUS, NO_APPROACH, MOTION_BLOCKED, DOOR_OPEN,
        PARKED_LOCKED, UNLOCKED, IN_USE, INCOMPLETE, STALE, UNAVAILABLE;

        val confirmsApproach get() = this == BLE_LOCKED || this == CLOUD_LOCKED
    }
    enum class Stage { CHECK, RECHECK, BEFORE_SEND }

    // One checker per approach. A repeated vehicle report is not new evidence,
    // even when the phone has just fetched it again.
    private var conflictingSpeedAt: Long? = null

    fun state(stage: Stage, entry: BluetoothEntryReport?, snapshot: VehicleSnapshot?,
              moving: Boolean, now: Long, tick: Long, waitingSince: Long? = null): State {
        val lock = entry?.lock
        val cached = snapshot?.takeIf { it.vin == vin && it.error == null }
        val status = cached?.status
        val at = status?.updateTime
        val recent = at != null && at > 0L && now - at in 0L..BluetoothLockReading.MAX_AGE_MS
        val basic = status?.basicVehicleStatus
        val safety = status?.additionalVehicleStatus?.drivingSafetyStatus
        // A genuine approach can end at a powered-on car. The same speed
        // check applies to cached reports, refreshes and the final write.
        val stationary = recent && basic?.hasStationaryReading == true
        val checkDoors = recent && lock != null && at / 1000 >= lock.reportedAtMs / 1000
        val doors = safety?.takeIf { checkDoors }
        val open = doors?.anyDoorOpen()
        val locked = doors?.doorsLocked()
        val approach = entry != null && evidence?.matches(entry, tick) == true
        val reachedDoor = approach && evidence?.reachedDoor == true &&
            lock?.locked == true && lock.reportedAtMs in 1L..now
        // A delayed packet from before the wait cannot finish it. Vehicle times
        // have one-second resolution, so include the second the wait began.
        val freshBluetooth = lock != null && lock.freshAt(now) &&
            (waitingSince == null || lock.reportedAtMs / 1000 >= waitingSince / 1000)
        val reportsMotion = recent && (basic?.speed ?: 0) > 0
        // A parked 009 can report positive speed alongside engine-off and the
        // parking brake. Those flags justify one read, never permission to unlock.
        if (stage == Stage.CHECK && reportsMotion && reachedDoor && moving &&
            basic?.engineStatus?.trim().equals("engine-off", ignoreCase = true) &&
            safety?.electricParkBrakeStatus == "1") {
            conflictingSpeedAt = at
            Logx.d("prox", "approach: speed conflicts with parking indicators, need a newer stopped report")
        }
        val awaitingNewer = conflictingSpeedAt?.let { at == null || at <= it } == true
        val result = when {
            entry == null -> State.UNAVAILABLE
            lock == null -> State.INCOMPLETE
            !freshBluetooth && !reachedDoor -> State.STALE
            !lock.locked -> State.UNLOCKED
            !moving -> State.MOTION_BLOCKED
            reportsMotion && (!awaitingNewer || stage == Stage.BEFORE_SEND) -> State.IN_USE
            // Bluetooth has whole-second timestamps. Prefer a conflicting unlock in a tie.
            checkDoors && cached.locked == false -> State.UNLOCKED
            open == true -> State.DOOR_OPEN
            !reachedDoor -> State.NO_APPROACH
            locked == false -> State.INCOMPLETE
            awaitingNewer -> if (stage == Stage.BEFORE_SEND) State.STALE else State.WAITING_FOR_STATUS
            // A complete Bluetooth report establishes the locks and doors,
            // but carries no speed reading.
            freshBluetooth && stationary -> State.BLE_LOCKED
            // The 009 can stay silent until a lock changes. Require one complete, newer
            // vehicle report. Never combine partial readings or use the phone's check time.
            stationary && at > lock.reportedAtMs && open == false && locked == true && cached.locked == true ->
                State.CLOUD_LOCKED
            stage == Stage.BEFORE_SEND -> State.STALE
            else -> State.WAITING_FOR_STATUS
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
            // Walk-away still requires power off before locking an unlocked car.
            val engine = basic?.engineStatus?.trim()
            if ((basic?.speed ?: 0) > 0 || (!engine.isNullOrEmpty() && !engine.equals("engine-off", true))) {
                return State.IN_USE
            }
            if (basic?.engineStatus.isNullOrBlank() || basic.speed != 0) return State.INCOMPLETE
            return when (response.locked) {
                true -> State.PARKED_LOCKED
                false -> State.UNLOCKED
                null -> State.INCOMPLETE
            }
        }
    }
}

internal fun DrivingSafetyStatusVo.anyDoorOpen() = anyReportedOpen(listOf(
    reportedPanelOpen(doorOpenStatusDriver), reportedPanelOpen(doorOpenStatusPassenger),
    reportedPanelOpen(doorOpenStatusDriverRear), reportedPanelOpen(doorOpenStatusPassengerRear),
))

internal fun DrivingSafetyStatusVo.doorsLocked(): Boolean? {
    val locks = listOf(doorLockStatusDriver, doorLockStatusPassenger, doorLockStatusDriverRear, doorLockStatusPassengerRear)
    return when {
        "0" in locks -> false
        locks.all { it == "1" } -> true
        else -> null
    }
}
