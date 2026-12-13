package com.openzeekr.app.ble

import com.openzeekr.app.remote.VehicleSnapshot

/** One check per approach, including Bluetooth retries. Only a car report can establish
 * freshness. A successful fetch of an old report does not make it safe to unlock. */
internal class ApproachVehicleCheck(
    private val vin: String,
    private val snapshot: () -> VehicleSnapshot?,
    private val refresh: suspend (String) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
) {
    enum class State { PARKED_LOCKED, UNLOCKED, IN_USE, INCOMPLETE, STALE, UNAVAILABLE }

    private var requested = false

    suspend fun refreshIfNeeded() {
        if (requested) return
        when (state()) {
            State.PARKED_LOCKED, State.UNLOCKED, State.IN_USE -> return
            else -> {
                requested = true
                refresh(vin)
            }
        }
    }

    /** Call again immediately before writing, after any location or Bluetooth wait. */
    fun state(): State {
        val report = snapshot()?.takeIf { it.vin == vin && it.error == null } ?: return State.UNAVAILABLE
        val at = report.status?.updateTime ?: return State.INCOMPLETE
        if (at <= 0L || now() - at !in 0L..MAX_REPORT_AGE_MS) return State.STALE
        val basic = report.status.basicVehicleStatus
        val engine = basic?.engineStatus?.trim()?.takeIf { it.isNotEmpty() }
        if ((basic?.speed ?: 0) > 0 || (engine != null && !engine.equals("engine-off", true))) return State.IN_USE
        return when {
            report.locked == false -> State.UNLOCKED
            report.locked == true && engine != null && basic.speed == 0 -> State.PARKED_LOCKED
            else -> State.INCOMPLETE
        }
    }

    private companion object {
        const val MAX_REPORT_AGE_MS = 15_000L
    }
}
