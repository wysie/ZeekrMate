package com.openzeekr.app.net.model

import org.junit.Assert.*
import org.junit.Test

class OpeningStatusTest {
    @Test fun onlyCompleteReadingsCanSayAllPanelsClosed() {
        assertNull(anyReportedOpen(emptyList()))
        assertNull(anyReportedOpen(listOf(false, null)))
        assertEquals(true, anyReportedOpen(listOf(null, false, true)))
        assertEquals(false, anyReportedOpen(List(5) { false }))
        assertNull(reportedPanelOpen("255"))
        assertEquals(false, reportedPanelOpen("0"))
        assertEquals(true, reportedPanelOpen(" OPEN "))
    }

    @Test fun eachWindowUsesItsOwnReport() {
        val partial = ClimateStatusVo(winPosDriver = "0")
        assertEquals(WindowState.UNKNOWN, partial.windowState)
        assertEquals(WindowState.OPEN, partial.copy(winStatusPassenger = "1").windowState)
        val closed = partial.copy(winStatusPassenger = "2", winStatusDriverRear = "2", winStatusPassengerRear = "2")
        assertEquals(WindowState.CLOSED, closed.windowState)
        assertEquals(WindowState.VENTING, closed.copy(winPosPassenger = "15").windowState)
        assertEquals(WindowState.OPEN, closed.copy(winPosDriver = "100").windowState)
        assertEquals(WindowState.UNKNOWN, closed.copy(winPosDriver = "255").windowState)
    }

    @Test fun roofAvailabilityRespectsBothOfficialCapabilityFormats() {
        fun caps(row: String) = VehicleCapabilityParse.parse(kotlinx.serialization.json.Json.parseToJsonElement("[$row]"))
        assertFalse(VehicleCapabilities.UNKNOWN.sunroof)
        assertTrue(caps("""{"functionCode":"C_RWS_4"}""").sunroof)
        assertTrue(caps("""{"functionCode":"C_RWS_4","paramValueUse":" Y "}""").sunroof)
        assertFalse(caps("""{"functionCode":"C_RWS_4","paramValueUse":"N"}""").sunroof)
        assertTrue(caps("""{"functionId":"remote_control_skylight_2","valueEnable":true}""").sunroof)
        assertFalse(caps("""{"functionId":"remote_control_skylight_2","valueEnable":false}""").sunroof)
        assertTrue(caps("""{"functionId":"remote_control_curtain_2","valueEnable":true}""").sunshade)
        assertFalse(caps("""{"functionCode":"remote_control_curtain_2","valueEnable":false}""").sunshade)
    }

    @Test fun unknownRoofReadingCannotShowClosed() {
        assertNull(ClimateStatusVo().reportedSunroofOpen)
        assertNull(ClimateStatusVo(sunroofPos = "255", sunroofOpenStatus = "255").reportedSunroofOpen)
        assertEquals(false, ClimateStatusVo(sunroofOpenStatus = "1").reportedSunroofOpen)
        assertEquals(true, ClimateStatusVo(sunroofPos = "15", sunroofOpenStatus = "1").reportedSunroofOpen)
    }

    @Test fun rpaAvailabilityFailsClosedAndRespectsEnableFlags() {
        fun caps(row: String) = VehicleCapabilityParse.parse(kotlinx.serialization.json.Json.parseToJsonElement("[$row]"))
        assertFalse(VehicleCapabilities.UNKNOWN.rpa)
        assertFalse(caps("""{"functionCode":"remote_climate_control"}""").rpa)
        assertTrue(caps("""{"functionCode":"RPA","paramValueUse":"Y"}""").rpa)
        assertTrue(caps("""{"functionCode":"rpa20","paramValueUse":"Y"}""").rpa)
        assertTrue(caps("""{"functionCode":"C_RSPA_1","valueEnable":true}""").rpa)
        assertTrue(caps("""{"functionCode":"ZK_remote_parking","paramValueUse":"Y"}""").rpa)
        assertFalse(caps("""{"functionCode":"parkComfort_battery_warning_2","paramValueUse":"Y"}""").rpa)
        assertFalse(caps("""{"functionCode":"parking_abnormality","paramValueUse":"Y"}""").rpa)
        assertFalse(caps("""{"functionCode":"RPA","paramValueUse":"N"}""").rpa)
        assertFalse(caps("""{"functionCode":"RPA","valueEnable":false}""").rpa)
        assertTrue(VehicleCapabilityParse.isRpaCode("rpa20"))
        assertFalse(VehicleCapabilityParse.isRpaCode("parkComfort_battery_warning_2"))
        assertFalse(VehicleCapabilityParse.isRpaCode("parking_abnormality"))
    }
}
