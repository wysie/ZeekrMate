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
    private var pausedAt = 0L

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
        pausedAt = 0L
    }

    fun pause(tick: Long = 0L) {
        distant.reset()
        paused = true
        pausedAt = tick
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
                near: Boolean = false, rawNear: Boolean = near, keepAtDoor: Boolean = false) {
        val first = report?.firstLockedReading
        val maxTime = now + BluetoothLockReading.MAX_FUTURE_SKEW_MS
        // A silent key can anchor an approach, but its old lock cannot authorize entry.
        if (first == null || report.lock?.locked != true || report.lock.reportedAtMs !in 1L..maxTime) {
            reset()
            return
        }
        if (!moving) {
            // Preserve an established door arrival while waiting on a brief cooldown/action retry.
            if (keepAtDoor && near && period === first && evidence?.reachedDoor == true) return
            reset()
            return
        }
        if (period !== first) {
            reset()
            period = first
            startedAt = tick
        }
        // Do not carry distance across a wake already inside the cabin or across a long pause,
        // even when the filter still contains weak samples from before sleep. A brief stride
        // hesitation right before the door (<= BRIEF_PAUSE_MS) preserves an established walk.
        val pauseMs = if (paused && pausedAt > 0L) tick - pausedAt else Long.MAX_VALUE
        if (paused && (pauseMs > MAX_PAUSE_MS || ((near || rawNear) && pauseMs > BRIEF_PAUSE_MS))) {
            evidence = null
        }
        paused = false
        pausedAt = 0L
        if (distant.sample(tick, far)) evidence = Evidence(first, tick)
        evidence?.reachedDoor = near
    }

    fun take(): Evidence? = evidence.also { reset() }

    private companion object {
        const val BRIEF_PAUSE_MS = 3_000L
        const val MAX_PAUSE_MS = 15_000L
    }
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

    fun state(stage: Stage, entry: BluetoothEntryReport?, snapshot: VehicleSnapshot?,
              moving: Boolean, now: Long, tick: Long, waitingSince: Long? = null,
              recentMotionAt: Long? = null, bleLockedThroughout: Boolean = false): State {
        val lock = entry?.lock
        // Keep recent cached telemetry for contradictions even if a later refresh failed.
        val report = snapshot?.takeIf { it.vin == vin }
        val status = report?.status
        val at = status?.updateTime
        val recent = at != null && at > 0L && now - at in -BluetoothLockReading.MAX_FUTURE_SKEW_MS..BluetoothLockReading.MAX_AGE_MS
        val basic = status?.basicVehicleStatus
        val safety = status?.additionalVehicleStatus?.drivingSafetyStatus
        // A parked 009 can report a bogus positive speed (with unknown/missing validity) while
        // engine-off with the electric parking brake engaged. Ignore that artifact, but still
        // respect a positive speed explicitly marked valid.
        val stationary = recent && basic?.hasStationaryReading == true
        val engine = basic?.engineStatus?.trim()
        val engineOff = engine.equals("engine-off", ignoreCase = true)
        val speedExplicitlyValid = basic?.speedValidity?.trim()?.lowercase() in setOf("true", "1", "valid")
        val parkedBrake = engineOff && safety?.electricParkBrakeStatus == "1" && !speedExplicitlyValid
        val poweredOn = recent && !engine.isNullOrEmpty() && !engineOff
        // A genuine approach can end at a powered-on car. Require valid speed == 0 when a recent
        // report shows the car powered on or carries an invalid speed reading, without blocking
        // offline/sleeping parked cars that already have a fresh authenticated Bluetooth lock.
        val speedBlocksBle = recent && basic != null && !basic.hasStationaryReading &&
            !parkedBrake && (poweredOn || basic.speed != null || !basic.speedValidity.isNullOrBlank())
        val checkDoors = recent && lock != null && at / 1000 >= lock.reportedAtMs / 1000
        val doors = safety?.takeIf { checkDoors }
        val open = doors?.anyDoorOpen()
        val locked = doors?.doorsLocked()
        val approach = entry != null && evidence?.matches(entry, tick) == true
        val reachedDoor = approach && evidence?.reachedDoor == true &&
            lock?.locked == true && lock.reportedAtMs in 1L..(now + BluetoothLockReading.MAX_FUTURE_SKEW_MS)
        // A delayed packet from before the wait cannot finish it. Vehicle times
        // have one-second resolution, so include the second the wait began.
        val freshBluetooth = lock != null && lock.freshAt(now) &&
            (waitingSince == null || lock.reportedAtMs / 1000 >= waitingSince / 1000)
        val priorMotion = recentMotionAt != null && recentMotionAt > 0L &&
            now - recentMotionAt in -BluetoothLockReading.MAX_FUTURE_SKEW_MS..BluetoothLockReading.MAX_AGE_MS &&
            !(stationary && (at == null || at >= recentMotionAt))
        val reportsMotion = (recent && (basic?.speed ?: 0) > 0 && !parkedBrake) || priorMotion
        // A sleeping parked 009 stops pushing both BLE 0x0121 and cloud telemetry while locked.
        // If this BLE session received a fresh locked reading on connect and stayed continuously
        // locked throughout the walk, accept a live cloud check confirming the car is parked,
        // powered off, brake-engaged, stationary, and fully closed and locked.
        val checkedAt = report?.takeIf { it.error == null }?.checkedAt
        val freshCloudCheck = checkedAt != null &&
            now - checkedAt in -BluetoothLockReading.MAX_FUTURE_SKEW_MS..SLEEPING_CHECK_MAX_AGE_MS &&
            (waitingSince == null || checkedAt >= waitingSince)
        val sleepingParkedLocked = bleLockedThroughout && freshCloudCheck &&
            entry != null && lock != null && lock.locked &&
            lock.freshAt(entry.receivedAtMs) &&
            now >= entry.receivedAtMs - BluetoothLockReading.MAX_FUTURE_SKEW_MS &&
            at != null && at > 0L && now - at >= -BluetoothLockReading.MAX_FUTURE_SKEW_MS &&
            engineOff && basic?.hasStationaryReading == true &&
            safety?.electricParkBrakeStatus == "1" &&
            report?.locked == true && safety.doorsLocked() == true && safety.anyDoorOpen() == false
        val result = when {
            entry == null -> State.UNAVAILABLE
            lock == null -> State.INCOMPLETE
            !freshBluetooth && !reachedDoor -> State.STALE
            !lock.locked -> State.UNLOCKED
            !moving -> State.MOTION_BLOCKED
            reportsMotion -> State.IN_USE
            // Bluetooth has whole-second timestamps. Prefer a conflicting unlock in a tie.
            checkDoors && report.locked == false -> State.UNLOCKED
            open == true -> State.DOOR_OPEN
            !reachedDoor -> State.NO_APPROACH
            locked == false -> State.INCOMPLETE
            // A complete, fresh Bluetooth report authorizes unlock offline unless a recent cloud
            // report contradicts it (moving, unlocked, open door, or powered on without valid speed=0).
            freshBluetooth && !speedBlocksBle -> State.BLE_LOCKED
            // The 009 can stay silent until a lock changes. Require one complete, newer
            // vehicle report. Never combine partial readings or use the phone's check time.
            report?.error == null && stationary && at > lock.reportedAtMs && open == false &&
                locked == true && report.locked == true -> State.CLOUD_LOCKED
            sleepingParkedLocked -> State.CLOUD_LOCKED
            stage == Stage.BEFORE_SEND -> State.STALE
            else -> State.WAITING_FOR_STATUS
        }
        if (Logx.isBleEnabled) ProximityDiagnostics.approach(vin, snapshot, now, stage, result, lock)
        return result
    }

    companion object {
        private const val SLEEPING_CHECK_MAX_AGE_MS = 15_000L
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
            if (basic?.engineStatus.isNullOrBlank() || !basic.hasStationaryReading) return State.INCOMPLETE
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

/** Remembers the original timestamp of credible vehicle movement per VIN without mutating
 * raw cloud reports. Cleared once a newer confirmed stationary reading arrives or after 60 s. */
internal class RecentVehicleMotion {
    private var vin: String? = null
    private var movingAtMs: Long = 0L

    @Synchronized
    fun observe(snapshot: VehicleSnapshot?, now: Long) {
        val report = snapshot?.takeIf { it.vin.isNotBlank() } ?: return
        val status = report.status ?: return
        val basic = status.basicVehicleStatus ?: return
        val safety = status.additionalVehicleStatus?.drivingSafetyStatus
        val at = status.updateTime?.takeIf {
            it > 0L && now - it in -BluetoothLockReading.MAX_FUTURE_SKEW_MS..BluetoothLockReading.MAX_AGE_MS
        }
        val engineOff = basic.engineStatus?.trim().equals("engine-off", ignoreCase = true)
        val speedExplicitlyValid = basic.speedValidity?.trim()?.lowercase() in setOf("true", "1", "valid")
        val parkedBrake = engineOff && safety?.electricParkBrakeStatus == "1" && !speedExplicitlyValid
        val credibleMotion = (basic.speed ?: 0) > 0 && !parkedBrake
        if (credibleMotion && at != null) {
            if (vin != report.vin || at > movingAtMs) {
                vin = report.vin
                movingAtMs = at
            }
        } else if (basic.hasStationaryReading && vin == report.vin && (at == null || at >= movingAtMs)) {
            vin = null
            movingAtMs = 0L
        }
    }

    @Synchronized
    fun recentMotionAt(targetVin: String, now: Long): Long? {
        if (vin != targetVin || movingAtMs <= 0L) return null
        return movingAtMs.takeIf {
            now - it in -BluetoothLockReading.MAX_FUTURE_SKEW_MS..BluetoothLockReading.MAX_AGE_MS
        }
    }

    @Synchronized
    fun reset() {
        vin = null
        movingAtMs = 0L
    }
}
