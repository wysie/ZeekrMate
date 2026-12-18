package com.openzeekr.app.ble

import com.openzeekr.app.remote.VehicleSnapshot
import com.openzeekr.app.util.Logx

/** One check per approach, including Bluetooth retries. Only a car report can establish
 * freshness. A successful fetch of an old report does not make it safe to unlock. */
internal class ApproachVehicleCheck(
    private val vin: String,
    private val snapshot: () -> VehicleSnapshot?,
    private val refresh: suspend (String) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
) {
    enum class State { PARKED_LOCKED, UNLOCKED, IN_USE, INCOMPLETE, STALE, UNAVAILABLE }
    enum class Stage { CACHE, CHECK, BEFORE_SEND }

    private var requested = false

    suspend fun refreshIfNeeded() {
        if (requested) return
        when (state(Stage.CACHE)) {
            State.PARKED_LOCKED, State.UNLOCKED, State.IN_USE -> return
            else -> {
                requested = true
                refresh(vin)
            }
        }
    }

    /** Call again immediately before writing, after any location or Bluetooth wait. */
    fun state(stage: Stage = Stage.CHECK): State {
        val report = snapshot()
        val time = now()
        val result = assess(vin, report, time, departure = false)
        // Record exactly what we assessed. A background update can replace the snapshot at any time.
        if (Logx.isBleEnabled) {
            ProximityDiagnostics.approach(vin, report, time, stage, requested, result)
        }
        return result
    }

    companion object {
        private const val MAX_REPORT_AGE_MS = 15_000L
        // The 009 log shows reports about a minute apart. This longer window applies only
        // to the result of a new read on departure, never to permission to unlock.
        private const val DEPARTURE_REPORT_AGE_MS = 60_000L

        fun departureState(vin: String, response: VehicleSnapshot?, latest: VehicleSnapshot?, now: Long,
                           lastLockAt: Long? = null): State {
            if (response == null || latest?.vin != vin || latest.error != null || latest.status != response.status)
                return State.UNAVAILABLE
            if (lastLockAt != null && (response.status?.updateTime ?: 0L) <= lastLockAt) return State.STALE
            return assess(vin, response, now, departure = true)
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

        private fun assess(vin: String, snapshot: VehicleSnapshot?, now: Long, departure: Boolean): State {
            val report = snapshot?.takeIf { it.vin == vin && it.error == null } ?: return State.UNAVAILABLE
            val at = report.status?.updateTime ?: return State.INCOMPLETE
            val maxAge = if (departure) DEPARTURE_REPORT_AGE_MS else MAX_REPORT_AGE_MS
            if (at <= 0L || now - at !in 0L..maxAge) return State.STALE
            val basic = report.status.basicVehicleStatus
            if (inUseTrigger(basic?.speed, basic?.engineStatus) != null) return State.IN_USE
            // An unlocked reading alone vetoes an approach, but cannot authorize a lock.
            val parked = !basic?.engineStatus.isNullOrBlank() && basic.speed == 0
            return when {
                report.locked == false && (parked || !departure) -> State.UNLOCKED
                report.locked == true && parked -> State.PARKED_LOCKED
                else -> State.INCOMPLETE
            }
        }
    }
}
