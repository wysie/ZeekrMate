package com.openzeekr.app.remote

import com.openzeekr.app.ble.ProximityController.LockState
import com.openzeekr.app.net.model.VehicleStatusBean
import com.openzeekr.app.net.model.isParkedBrakeArtifact
import com.openzeekr.app.net.model.reportedPanelOpen

internal fun VehicleStatusBean.isVehicleInUseForLock(): Boolean {
    val basic = basicVehicleStatus ?: return false
    val safety = additionalVehicleStatus?.drivingSafetyStatus
    val engine = basic.engineStatus?.trim()
    val engineOff = engine.equals("engine-off", ignoreCase = true)
    val parkedBrake = basic.isParkedBrakeArtifact(safety)
    return (!engine.isNullOrEmpty() && !engineOff) || ((basic.speed ?: 0) > 0 && !parkedBrake)
}

internal fun VehicleStatusBean.walkAwayLockState(since: Long, now: Long): LockState? {
    if (updateTime == null || updateTime !in (since / 1000L * 1000L)..now) return null
    val safety = additionalVehicleStatus?.drivingSafetyStatus ?: return null
    val locked = when (safety.centralLockingStatus) {
        "1" -> true
        "0" -> false
        else -> return null
    }
    val inUse = isVehicleInUseForLock()
    val panels = listOf(
        "driver door" to reportedPanelOpen(safety.doorOpenStatusDriver),
        "passenger door" to reportedPanelOpen(safety.doorOpenStatusPassenger),
        "rear driver door" to reportedPanelOpen(safety.doorOpenStatusDriverRear),
        "rear passenger door" to reportedPanelOpen(safety.doorOpenStatusPassengerRear),
        "boot" to reportedPanelOpen(safety.trunkOpenStatus),
        "bonnet" to reportedPanelOpen(safety.engineHoodOpenStatus),
    )
    val openParts = panels.mapNotNull { (label, open) -> if (open == true) label else null }
    val unknownParts = panels.mapNotNullTo(linkedSetOf()) { (label, open) -> if (open == null) label else null }
    return LockState(locked, openParts, unknownParts, inUse)
}
