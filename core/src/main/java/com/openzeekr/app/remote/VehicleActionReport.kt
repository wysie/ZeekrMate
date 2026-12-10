package com.openzeekr.app.remote

import com.openzeekr.app.net.model.RoofShadeState
import com.openzeekr.app.net.model.roofShadeState
import com.openzeekr.app.net.model.ClimateStatusVo
import com.openzeekr.app.net.model.ServiceParameter
import com.openzeekr.app.net.model.trunkReading
import com.openzeekr.app.net.model.climateSeatLevel

/** A new HTTP fetch may contain the same vehicle report as the previous fetch. */
fun VehicleSnapshot.confirmsActionSince(
    vin: String, sentAt: Long, previousReportAt: Long?, command: Command, extra: List<ServiceParameter>,
): Boolean {
    if (this.vin != vin || error != null) return false
    val fetchedAt = checkedAt ?: return false
    val reportedAt = status?.updateTime ?: return false
    return reportedAt in sentAt..fetchedAt && (previousReportAt == null || reportedAt > previousReportAt) &&
        confirmsAction(command, extra)
}

/** Missing fields are inconclusive, including for an off/closed request. */
fun VehicleSnapshot.confirmsAction(command: Command, extra: List<ServiceParameter>): Boolean {
    val additional = status?.additionalVehicleStatus ?: return false
    val safety = additional.drivingSafetyStatus
    val climate = additional.climateStatus
    val electric = additional.electricVehicleStatus
    val params = (command.params + extra).associate { it.key to it.value }
    return when (command) {
        Command.LOCK, Command.UNLOCK -> locked == (command == Command.LOCK)
        Command.CHARGE_LID_OPEN, Command.CHARGE_LID_CLOSE -> {
            val lids = listOf(electric?.chargeLidAcStatus, electric?.chargeLidDcAcStatus)
            if (command == Command.CHARGE_LID_OPEN) "1" in lids else "0" in lids && lids.all { it == null || it == "0" }
        }
        Command.TRUNK_OPEN -> safety.trunkReading().open == true
        Command.TRUNK_LOCK -> safety.trunkReading().open == false
        Command.TRUNK_UNLOCK -> safety.trunkReading().let { it.locked == false || it.open == true }
        Command.FRONT_TRUNK -> safety?.engineHoodOpenStatus == "1"
        Command.SUNSHADE_OPEN -> climate.roofShadeState == RoofShadeState.OPEN
        Command.SUNSHADE_CLOSE -> climate.roofShadeState == RoofShadeState.CLOSED
        Command.SUNROOF_OPEN, Command.SUNROOF_CLOSE -> {
            val position = climate?.sunroofPos?.toIntOrNull()
            when (command) {
                Command.SUNROOF_OPEN -> position == 100
                else -> position == 0 || (position == null && climate?.sunroofOpenStatus == "1")
            }
        }
        Command.WINDOW_OPEN, Command.WINDOW_CLOSE, Command.WINDOW_VENT -> {
            if (climate == null) return false
            val positions = listOf(climate.winPosDriver, climate.winPosPassenger, climate.winPosDriverRear, climate.winPosPassengerRear)
            val states = listOf(climate.winStatusDriver, climate.winStatusPassenger, climate.winStatusDriverRear, climate.winStatusPassengerRear)
            positions.indices.all { i ->
                val position = positions[i]?.toIntOrNull()
                when (command) {
                    Command.WINDOW_CLOSE -> position == 0 || (position == null && states[i] == "2")
                    Command.WINDOW_VENT -> position != null && position in 1..99
                    else -> position == 100
                }
            }
        }
        Command.CHARGING_ON -> electric?.chargingActive == true
        Command.CHARGING_OFF -> electric?.chargerState?.toIntOrNull() != null && !electric.chargingActive
        Command.SET_CHARGE_CURRENT -> params["rcs.ac.current"]?.toDoubleOrNull()?.let { electric?.acSettingCurrent?.toDoubleOrNull() == it } == true
        Command.BATTERY_PREHEAT_ON, Command.BATTERY_PREHEAT_OFF -> electric?.hvBatteryPreHeatingActive == (command == Command.BATTERY_PREHEAT_ON)
        // Older vehicle reports can confirm A/C power but omit the setpoint.
        // The shortcut result says only that climate is on.
        Command.AC_ON -> climate?.preClimateActive == true &&
            (climate.crSetTemp.isNullOrBlank() || climate.matchesSettings(params))
        Command.AC_OFF -> climate?.preClimateActive == false
        Command.CABIN_ON, Command.CABIN_OFF -> climate?.cabinVentilationOn == (command == Command.CABIN_ON)
        Command.DEFROST_ON, Command.DEFROST_OFF -> climate?.defrost == (if (command == Command.DEFROST_ON) "1" else "0")
        Command.STEER_WHEEL_ON, Command.STEER_WHEEL_OFF -> climate?.steeringHeatOn == (command == Command.STEER_WHEEL_ON)
        Command.CLIMATE_ZAF, Command.SEAT_HEAT_ON, Command.SEAT_HEAT_OFF -> climate?.matchesSettings(params) == true
        Command.ENGINE_START -> status.basicVehicleStatus?.engineStatus.equals("engine-on", true)
        Command.ENGINE_STOP -> status.basicVehicleStatus?.engineStatus.equals("engine-off", true)
        else -> false
    }
}

private fun ClimateStatusVo.matchesSettings(params: Map<String, String>): Boolean {
    val ac = params["AC"]?.toBooleanStrictOrNull()
    if ("AC" in params) {
        if (ac == null || preClimateActive != ac) return false
        val target = params["AC.temp"]
        if (ac && target != null && (crSetTemp?.toDoubleOrNull() == null || crSetTemp.toDoubleOrNull() != target.toDoubleOrNull())) return false
    }
    val seats = mapOf("SH.11" to drvHeatSts, "SH.19" to passHeatingSts, "SH.21" to rlHeatingSts, "SH.29" to rrHeatingSts,
        "SV.11" to drvVentDetail, "SV.19" to passVentDetail, "SV.21" to rlVentDetail, "SV.29" to rrVentDetail,
        "SH.31" to tlHeatLv, "SH.39" to trHeatLv, "SV.31" to lrdVentDetail, "SV.39" to rrdVentDetail)
    val requested = params.filterKeys { it in seats }
    if (requested.isEmpty()) return ac != null
    return requested.all { (key, enabled) ->
        val reported = climateSeatLevel(seats[key])
        when (enabled) {
            "false" -> reported == 0
            "true" -> reported != null && reported > 0 && reported == params["$key.level"]?.toIntOrNull()
            else -> false
        }
    }
}

/** A partial update from a two-shade car must not confirm that both shades moved. */
fun VehicleSnapshot.includesPreviousShadeReadings(previous: VehicleSnapshot?): Boolean {
    val before = previous?.status?.additionalVehicleStatus?.climateStatus
    val after = status?.additionalVehicleStatus?.climateStatus
    return (before?.curtainOpenStatus == null || after?.curtainOpenStatus != null) &&
        (before?.sunCurtainRearOpenStatus == null || after?.sunCurtainRearOpenStatus != null)
}
