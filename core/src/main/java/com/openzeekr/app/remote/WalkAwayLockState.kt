package com.openzeekr.app.remote

import com.openzeekr.app.net.model.reportedPanelOpen
import com.openzeekr.app.ble.ProximityController.LockState
import com.openzeekr.app.net.model.VehicleStatusBean

internal fun VehicleStatusBean.walkAwayLockState(since: Long, now: Long): LockState? {
    if (updateTime == null || updateTime !in (since / 1000L * 1000L)..now) return null
    val safety = additionalVehicleStatus?.drivingSafetyStatus ?: return null
    val locked = when (safety.centralLockingStatus) {
        "1" -> true
        "0" -> false
        else -> return null
    }
    fun open(value: String?) = reportedPanelOpen(value) == true
    val parts = buildList {
        if (open(safety.doorOpenStatusDriver)) add("driver door")
        if (open(safety.doorOpenStatusPassenger)) add("passenger door")
        if (open(safety.doorOpenStatusDriverRear)) add("rear driver door")
        if (open(safety.doorOpenStatusPassengerRear)) add("rear passenger door")
        if (open(safety.trunkOpenStatus)) add("boot")
        if (open(safety.engineHoodOpenStatus)) add("bonnet")
    }
    return LockState(locked, parts)
}
