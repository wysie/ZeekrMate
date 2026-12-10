package com.openzeekr.app.net.model

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowControlsTest {
    private fun controls(rows: String) = VehicleCapabilityParse.parse(Json.parseToJsonElement("[$rows]")).windowControls

    @Test fun legacyFlagsAreIndependent() {
        val result = controls("""
            {"functionCode":"C_RWS_1_5","paramValueUse":" N "},
            {"functionCode":"C_RWS_1","paramValueUse":"Y"}
        """)
        assertEquals(WindowControls(openClose = false, vent = true), result)
    }

    @Test fun explicitModernOptionsSurviveWithoutLegacyRows() {
        val snapshot = VehicleCapabilityParse.parse(Json.parseToJsonElement("""[
            {"functionId":"remote_control_window_2","valueEnable":true},
            {"functionId":"remote_control_ventilate_2","valueEnable":false}
        ]"""))
        assertTrue(snapshot.known)
        assertEquals(WindowControls(openClose = true, vent = false), snapshot.windowControls)
    }

    @Test fun absencePreservesLegacyDefaultsAndAliasesCanEnableVenting() {
        assertEquals(WindowControls(), controls(""))
        assertEquals(WindowControls(), controls("""{"functionCode":"unrelated","paramValueUse":"N"}"""))
        assertEquals(WindowControls(), controls("""
            {"functionId":"remote_window_ventilate","valueEnable":true},
            {"functionId":"remote_control_ventilate_2","valueEnable":false}
        """))
        assertEquals(WindowControls(vent = false), controls("""{"functionCode":"remote_window_ventilate","paramValueUse":"N"}"""))
    }
}
