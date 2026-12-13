package com.openzeekr.app.remote

import com.openzeekr.app.net.model.AdditionalStatusVo
import com.openzeekr.app.net.model.ClimateStatusVo
import com.openzeekr.app.net.model.ElectricStatusVo
import com.openzeekr.app.net.model.ServiceParameter
import com.openzeekr.app.net.model.VehicleStatusBean
import com.openzeekr.app.net.model.RoofShadeState
import com.openzeekr.app.net.model.VehicleStatus
import com.openzeekr.app.net.model.roofShadeState
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VehicleActionReportTest {
    private fun snapshot(climate: ClimateStatusVo? = null, electric: ElectricStatusVo? = null) =
        VehicleSnapshot("test", VehicleStatusBean(additionalVehicleStatus = AdditionalStatusVo(
            climateStatus = climate, electricVehicleStatus = electric,
        )))

    @Test fun missingReadingsCannotConfirmOffOrClosed() {
        for (cmd in listOf(Command.AC_OFF, Command.CHARGING_OFF, Command.TRUNK_LOCK,
            Command.WINDOW_CLOSE, Command.SUNROOF_CLOSE, Command.BATTERY_PREHEAT_OFF)) {
            assertFalse(cmd.name, snapshot().confirmsAction(cmd, emptyList()))
        }
    }

    @Test fun stopRequiresKnownIdleOrDisconnectedChargingState() {
        fun confirmed(code: String?, cable: String? = "1") =
            snapshot(electric = ElectricStatusVo(chargerState = code, statusOfChargerConnection = cable))
                .confirmsAction(Command.CHARGING_OFF, emptyList())
        assertFalse(confirmed("99"))
        assertFalse(confirmed(null))
        assertFalse(confirmed("2"))
        assertTrue(confirmed("4"))
        assertTrue(confirmed(null, "0"))
    }

    @Test fun confirmationRequiresVehicleTimeFromThisActionAndVehicle() {
        val before = snapshot(ClimateStatusVo(preClimateActive = false))
        fun matches(reported: Long?, fetched: Long = 1300, prior: Long? = 900, vin: String = "test", error: String? = null): Boolean {
            val report = before.copy(status = before.status?.copy(updateTime = reported), checkedAt = fetched, error = error)
            return report.confirmsActionSince(vin, 1000, prior, Command.AC_OFF, emptyList())
        }
        assertFalse(matches(900))
        assertFalse(matches(999, prior = null))
        assertFalse(matches(1100, prior = 1100))
        assertFalse(matches(null))
        assertFalse(matches(1400))
        assertFalse(matches(1100, vin = "different"))
        assertFalse(matches(1100, error = "offline"))
        assertTrue(matches(1100))
        assertTrue(matches(1300, prior = null))
    }

    @Test fun temperatureNeedsPowerAndTheRequestedSetpoint() {
        val params = listOf(ServiceParameter("AC", "true"), ServiceParameter("AC.temp", "22.5"))
        fun confirms(power: Boolean, temp: String?) =
            snapshot(ClimateStatusVo(preClimateActive = power, crSetTemp = temp)).confirmsAction(Command.CLIMATE_ZAF, params)
        assertFalse(confirms(true, null))
        assertFalse(confirms(true, "20"))
        assertFalse(confirms(false, "22.5"))
        assertTrue(confirms(true, "22.5"))
    }

    @Test fun quickClimateAndCombinedSettingsConfirmEveryRequestedChange() {
        val climate = ClimateStatusVo(preClimateActive = true, crSetTemp = "22", drvHeatSts = "0")
        assertTrue(snapshot(climate = climate).confirmsAction(Command.AC_ON, emptyList()))
        assertTrue(snapshot(climate = climate.copy(crSetTemp = null)).confirmsAction(Command.AC_ON, emptyList()))
        assertFalse(snapshot(climate = climate).confirmsAction(Command.AC_ON, listOf(ServiceParameter("AC.temp", "19.5"))))
        val changes = listOf(ServiceParameter("AC", "true"), ServiceParameter("SH.11", "true"), ServiceParameter("SH.11.level", "2"))
        assertFalse(snapshot(climate = climate).confirmsAction(Command.CLIMATE_ZAF, changes))
        assertTrue(snapshot(climate = climate.copy(drvHeatSts = "2")).confirmsAction(Command.CLIMATE_ZAF, changes))
    }

    @Test fun seatConfirmationUsesTheRequestedSeatLevelAndOppositeMode() {
        val params = listOf(ServiceParameter("SV.19", "true"), ServiceParameter("SV.19.level", "2"), ServiceParameter("SH.19", "false"))
        fun confirms(driver: String, passenger: String, heat: String) =
            snapshot(ClimateStatusVo(drvVentDetail = driver, passVentDetail = passenger, passHeatingSts = heat))
                .confirmsAction(Command.CLIMATE_ZAF, params)
        assertFalse(confirms("2", "0", "0"))
        assertFalse(confirms("0", "2", "2"))
        assertTrue(confirms("0", "2", "7"))
    }

    @Test fun allWindowsMustReachTheRequestedPosition() {
        val closed = ClimateStatusVo(winPosDriver = "0", winPosPassenger = "0", winPosDriverRear = "0", winPosPassengerRear = "0")
        assertTrue(snapshot(closed).confirmsAction(Command.WINDOW_CLOSE, emptyList()))
        assertFalse(snapshot(closed.copy(winPosDriver = "50")).confirmsAction(Command.WINDOW_CLOSE, emptyList()))
        assertFalse(snapshot(closed.copy(winPosDriver = null)).confirmsAction(Command.WINDOW_CLOSE, emptyList()))
    }

    @Test fun shadesUseTheClimateFieldsAndKeepPositionsIndependentFromTheGlass() {
        val data = """{"additionalVehicleStatus":{"climateStatus":{"curtainOpenStatus":2,"sunCurtainRearOpenStatus":"1","sunroofPos":"0"}}}"""
        val climate = VehicleStatus.parse(Json.parseToJsonElement(data).jsonObject).additionalVehicleStatus!!.climateStatus!!
        assertEquals(RoofShadeState.MIXED, climate.roofShadeState)
        val mixed = snapshot(climate)
        assertTrue(mixed.confirmsAction(Command.SUNROOF_CLOSE, emptyList()))
        assertFalse(mixed.confirmsAction(Command.SUNSHADE_CLOSE, emptyList()))
        assertFalse(mixed.confirmsAction(Command.SUNSHADE_OPEN, emptyList()))
        val bothOpen = snapshot(climate.copy(sunCurtainRearOpenStatus = "2"))
        assertTrue(bothOpen.confirmsAction(Command.SUNSHADE_OPEN, emptyList()))
        val rearOnly = snapshot(climate.copy(curtainOpenStatus = null))
        assertTrue(rearOnly.confirmsAction(Command.SUNSHADE_CLOSE, emptyList()))
        assertFalse(rearOnly.includesPreviousShadeReadings(mixed))
        assertTrue(rearOnly.includesPreviousShadeReadings(rearOnly))
        for (raw in listOf(null, "", "0", "7")) {
            val absent = climate.copy(curtainOpenStatus = raw, sunCurtainRearOpenStatus = null)
            assertEquals(RoofShadeState.UNKNOWN, absent.roofShadeState)
            assertFalse(snapshot(absent).confirmsAction(Command.SUNSHADE_CLOSE, emptyList()))
        }
    }

    @Test fun chargeCurrentUsesTheSetpoint() {
        val params = listOf(ServiceParameter("rcs.ac.current", "12"))
        assertFalse(snapshot(electric = ElectricStatusVo(chargeIAct = "12")).confirmsAction(Command.SET_CHARGE_CURRENT, params))
        assertTrue(snapshot(electric = ElectricStatusVo(acSettingCurrent = "12.0")).confirmsAction(Command.SET_CHARGE_CURRENT, params))
    }
}
