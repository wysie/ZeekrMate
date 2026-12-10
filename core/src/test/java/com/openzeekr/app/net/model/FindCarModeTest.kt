package com.openzeekr.app.net.model

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FindCarModeTest {
    private fun parse(vararg rows: String) = VehicleCapabilityParse.parse(Json.parseToJsonElement(rows.joinToString(",", "[", "]")))
    private fun legacy(mode: String, use: String = "Y") =
        """{"functionCode":"honk_flash","paramCode":"honk_flash_param","paramValueCode":"$mode","paramValueUse":"$use"}"""
    private fun modern(config: String, enabled: Boolean = true) =
        """{"functionId":"honk_flash","valueEnable":$enabled,"paramsJson":[{"config":"$config"}]}"""

    @Test fun modernOptionsAreIndependent() {
        assertEquals(setOf(FindCarMode.FLASH), parse(modern("flash")).findCarModes)
        assertEquals(setOf(FindCarMode.HONK_AND_FLASH), parse(modern("honk_flash")).findCarModes)
        assertEquals(setOf(FindCarMode.HORN), parse(modern("honk")).findCarModes)
        assertEquals(FindCarMode.entries.toSet(), parse(modern("honk_flash, flash, honk")).findCarModes)
        assertTrue(parse(modern("unknown_mode")).findCarModes.isEmpty())
    }

    @Test fun disabledGroupOverridesOlderRows() {
        val caps = parse(modern("honk_flash,flash", false), legacy("honk_flash"))
        assertTrue(caps.known)
        assertTrue(caps.findCarModes.isEmpty())
    }

    @Test fun olderRowsMustMatchTheirGroupAndParameter() {
        val unrelated = """{"functionCode":"climate","paramCode":"honk_flash_param","paramValueCode":"honk"}"""
        assertEquals(setOf(FindCarMode.FLASH), parse(legacy("flash"), legacy("honk_flash", "N"), unrelated).findCarModes)
        assertEquals(emptySet<FindCarMode>(), parse(legacy("flash").replace("honk_flash_param","other")).findCarModes)
        assertEquals(FindCarMode.legacy, parse(unrelated).findCarModes)
        assertTrue(parse("""{"functionId":"remote_control_curtain_2","valueEnable":true}""").findCarModes.isEmpty())
        assertTrue(VehicleCapabilities.UNKNOWN.findCarModes.isEmpty())
    }
}
