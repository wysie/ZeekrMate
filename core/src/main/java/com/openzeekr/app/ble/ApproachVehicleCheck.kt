package com.openzeekr.app.ble

import com.openzeekr.app.net.model.DrivingSafetyStatusVo
import com.openzeekr.app.net.model.anyReportedOpen
import com.openzeekr.app.net.model.reportedPanelOpen
import com.openzeekr.app.remote.VehicleSnapshot
import com.openzeekr.app.util.Logx

/** Evidence collected from existing authenticated RSSI samples. A strong signal
 * at startup or after a reconnect could just be the phone in the cabin. */
internal class ApproachPath {
    private val distant = SignalDwell(durationMs = DWELL_MS, maxGapMs = MAX_SAMPLE_GAP_MS)
    private val edge = SignalDwell(durationMs = DWELL_MS, maxGapMs = MAX_SAMPLE_GAP_MS)
    private var period: BluetoothLockReading? = null
    private var evidence: Evidence? = null
    private var startedAt = 0L
    private var lateStart: LateStart? = null
    private var paused = false
    private var resumedFromDistance = false
    private val closing = SignalDwell(1_000, 500)
    private val finalSteps = SignalDwell(600, 500)
    val hasWalk get() = evidence != null
    var resumedAtDoor = false
        private set

    class Evidence(private val period: BluetoothLockReading, val lastFar: Long, val doorOffsetDb: Int) {
        var reachedDoor = false
            internal set

        fun matches(report: BluetoothEntryReport, tick: Long) =
            report.firstLockedReading === period && tick - lastFar in 0L..20_000L
    }

    // A phone that wakes partway through the walk can miss the outer band.
    // Require a full second outside the door band, plus three real steps
    // during the initial burst. A near-first wake cannot start this path.
    private class LateStart(private val start: Long) {
        private var lastStep = start
        private var steps = 0
        var measured = false
            private set

        fun walking(tick: Long, step: Long): Boolean {
            // A single detector event is visible to several Bluetooth samples.
            if (step > lastStep && step <= tick) {
                lastStep = step
                steps++
            }
            measured = tick - start >= DWELL_MS
            return measured && steps >= 3
        }
    }

    fun reset() {
        period = null
        lateStart = null
        resumedFromDistance = false
        resumedAtDoor = false
        closing.reset()
        finalSteps.reset()
        evidence = null
        paused = false
        distant.reset()
        edge.reset()
    }

    // A brief step-detector timeout can split a walk. Never count sleep as
    // distant dwell, or keep a partial walk or a reading from before a long idle.
    fun pause() {
        lateStart = null
        distant.reset()
        edge.reset()
        closing.reset()
        finalSteps.reset()
        resumedAtDoor = false
        paused = true
    }

    val doorOffsetDb get() = evidence?.doorOffsetDb ?: 0
    fun samplingStart(tick: Long) = period != null && tick - startedAt in 0L until 3_000L

    fun observe(tick: Long, now: Long, report: BluetoothEntryReport?, far: Boolean, moving: Boolean,
                near: Boolean = false, still: Boolean = false, withinEdge: Boolean = false, doorMargin: Int = Int.MIN_VALUE,
                withinLateStart: Boolean = false, lastStepAtMs: Long = 0L) {
        val first = report?.firstLockedReading
        // An expired report can anchor the walk, but can never authorize an unlock.
        if (first == null || report.lock?.locked != true || report.lock.reportedAtMs !in 1L..now) {
            reset()
            return
        }
        // A wake at the door could be a phone inside the cabin. Bridge a sensor
        // gap only from a completed far dwell to a new, intermediate walking
        // reading on the same lock period. Sleep contributes no arrival time.
        if (paused) resumedFromDistance = moving && doorMargin in -5..-3 &&
            evidence?.let { it.doorOffsetDb == 0 && !it.reachedDoor && tick - it.lastFar in 0L..12_000L } == true
        val sameWalk = !paused || resumedFromDistance ||
            evidence?.let { tick - it.lastFar in 0L..MAX_PAUSE_MS } == true
        if (period !== first || !sameWalk) {
            reset()
            period = first
            startedAt = tick
            lateStart = LateStart(tick)
        }
        paused = false
        // Stopping is allowed only after walking all the way into the close range.
        if (!moving && !(still && near && evidence?.reachedDoor == true)) {
            reset()
            return
        }
        val edgeHeld = edge.sample(tick, withinEdge)
        // The third step can land while crossing the gap, but all three
        // must be observed before even the ordinary door threshold.
        if (!moving || near || !samplingStart(tick) || (!withinLateStart && lateStart?.measured != true)) {
            lateStart = null
        }
        // Keep a normal approach when the driver walks through the edge band.
        val normal = evidence?.let { it.doorOffsetDb == 0 && it.matches(report, tick) } == true
        if (distant.sample(tick, far)) {
            resumedFromDistance = false
            evidence = Evidence(first, tick, 0)
        } else if (edgeHeld && !normal) {
            evidence = Evidence(first, tick, EDGE_DB)
        } else if (evidence == null && lateStart?.walking(tick, lastStepAtMs) == true) {
            evidence = Evidence(first, tick, LATE_START_DB)
        }
        if (evidence != null) lateStart = null
        val comingCloser = closing.sample(tick, resumedFromDistance && moving && doorMargin >= -5)
        val atThreshold = finalSteps.sample(tick, resumedFromDistance && moving && doorMargin >= -2)
        resumedAtDoor = near && comingCloser && atThreshold && evidence?.matches(report, tick) == true
        evidence?.reachedDoor = near
    }

    fun take(): Evidence? = evidence.also { reset() }

    companion object {
        private const val DWELL_MS = 1_000L
        private const val MAX_SAMPLE_GAP_MS = 4_500L
        private const val MAX_PAUSE_MS = 1_500L

        // Shift BOTH ends of the walk together. Starting up to 3 dB closer
        // requires finishing 3 dB closer for the entire arrival dwell.
        const val EDGE_DB = 3
        // Even the shorter walk must cover the full configured signal gap.
        const val LATE_START_DB = 6
    }
}

/** A measured approach on the same continuously locked Bluetooth session is mandatory.
 * A silent key can use a newer, complete dashboard report to confirm the lock. */
internal class ApproachVehicleCheck(
    private val vin: String,
    private val evidence: ApproachPath.Evidence?,
) {
    enum class State {
        BLE_LOCKED, CLOUD_LOCKED, WAITING_FOR_LOCK, NO_APPROACH, MOTION_BLOCKED, DOOR_OPEN,
        PARKED_LOCKED, UNLOCKED, IN_USE, INCOMPLETE, STALE, UNAVAILABLE;

        val confirmsApproach get() = this == BLE_LOCKED || this == CLOUD_LOCKED
    }
    enum class Stage { CHECK, RECHECK, BEFORE_SEND }

    fun state(stage: Stage, entry: BluetoothEntryReport?, snapshot: VehicleSnapshot?,
              moving: Boolean, now: Long, tick: Long, waitingSince: Long? = null): State {
        val lock = entry?.lock
        val cached = snapshot?.takeIf { it.vin == vin && it.error == null }
        val status = cached?.status
        val at = status?.updateTime
        val recent = at != null && at > 0L && now - at in 0L..BluetoothLockReading.MAX_AGE_MS
        val basic = status?.basicVehicleStatus
        val safety = status?.additionalVehicleStatus?.drivingSafetyStatus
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
        val result = when {
            entry == null -> State.UNAVAILABLE
            lock == null -> State.INCOMPLETE
            !freshBluetooth && !reachedDoor -> State.STALE
            !lock.locked -> State.UNLOCKED
            !moving -> State.MOTION_BLOCKED
            recent && inUseTrigger(basic?.speed, basic?.engineStatus) != null -> State.IN_USE
            // Bluetooth has whole-second timestamps. Prefer a conflicting unlock in a tie.
            checkDoors && cached.locked == false -> State.UNLOCKED
            open == true -> State.DOOR_OPEN
            !approach -> State.NO_APPROACH
            freshBluetooth -> State.BLE_LOCKED
            // The 009 can stay silent until a lock changes. Require one complete, newer
            // vehicle report. Never combine partial readings or use the phone's check time.
            locked == false -> State.INCOMPLETE
            recent && at > lock.reportedAtMs && open == false && locked == true && cached.locked == true &&
                basic?.speed == 0 && basic.engineStatus?.trim().equals("engine-off", true) -> State.CLOUD_LOCKED
            stage == Stage.BEFORE_SEND -> State.STALE
            else -> State.WAITING_FOR_LOCK
        }
        if (Logx.isBleEnabled) ProximityDiagnostics.approach(vin, snapshot, now, stage, result, lock)
        return result
    }

    private fun DrivingSafetyStatusVo.anyDoorOpen() = anyReportedOpen(listOf(
        reportedPanelOpen(doorOpenStatusDriver), reportedPanelOpen(doorOpenStatusPassenger),
        reportedPanelOpen(doorOpenStatusDriverRear), reportedPanelOpen(doorOpenStatusPassengerRear),
    ))

    private fun DrivingSafetyStatusVo.doorsLocked(): Boolean? {
        val locks = listOf(doorLockStatusDriver, doorLockStatusPassenger, doorLockStatusDriverRear, doorLockStatusPassengerRear)
        return when {
            "0" in locks -> false
            locks.all { it == "1" } -> true
            else -> null
        }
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
