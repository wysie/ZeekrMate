package com.openzeekr.app.net.model

import com.openzeekr.app.remote.Command
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class SecurityControlTest {
    private fun equipment(vararg rows: String) =
        VehicleCapabilityParse.parse(Json.parseToJsonElement(rows.joinToString(prefix = "[", postfix = "]")))

    @Test fun modernFlagsOverrideLegacyAndStayIndependent() {
        val caps = equipment(
            """{"functionCode":"ZK_sentry_mode"}""",
            """{"functionId":"ZK_sentry_mode","valueEnable":false}""",
            """{"functionId":"ZK_storageBox_codeLock_control","valueEnable":"true"}""",
            """{"functionCode":"customer_mode","paramValueUse":"N"}""",
        )
        assertEquals(setOf(SecurityControl.GLOVEBOX), caps.securityControls)
        assertFalse(SecurityControl.GLOVEBOX.available(caps, owner = false))
        assertTrue(SecurityControl.GLOVEBOX.available(caps, owner = true))
    }

    @Test fun legacyPresenceWorksForEachFeatureAndRole() {
        val caps = equipment(
            """{"functionCode":"customer_mode"}""",
            """{"functionCode":"ZK_storageBox_codeLock_control","paramValueUse":"Y"}""",
            """{"functionCode":"ZK_sentry_mode"}""",
        )
        assertEquals(SecurityControl.entries.toSet(), caps.securityControls)
        assertTrue(SecurityControl.SENTRY.available(caps, owner = false))
        assertFalse(SecurityControl.VISITOR.available(caps, owner = false))
    }

    @Test fun disabledModernOnlyIsKnownAndUnrelatedOptionsNeverEnableControls() {
        val caps = equipment("""{"functionId":"ZK_sentry_mode","valueEnable":false}""")
        assertTrue(caps.known)
        assertTrue(caps.securityControls.isEmpty())
        assertTrue(equipment("""{"functionId":"ZK_sentry_mode"}""").securityControls.isEmpty())
        assertTrue(equipment("""{"paramValueCode":"sentry_event","functionCode":"S_RSM_4"}""").securityControls.isEmpty())
        assertTrue(VehicleCapabilities.UNKNOWN.securityControls.isEmpty())
    }

    @Test fun missingAndUnrecognizedStatesStayUnknown() {
        for (control in SecurityControl.entries) {
            assertNull(control.reportedState(emptyMap()))
            assertNull(control.reportedState(mapOf(control.statusKey to "2")))
            assertEquals(false, control.reportedState(mapOf(control.statusKey to "0")))
            assertEquals(true, control.reportedState(mapOf(control.statusKey to "1")))
        }
    }

    @Test fun protectedCommandsHaveNoBuiltInPin() {
        for (cmd in listOf(Command.GLOVEBOX_LOCK, Command.GLOVEBOX_UNLOCK, Command.VISITOR_ON,
            Command.VISITOR_OFF, Command.LOCKER_ON, Command.LOCKER_OFF)) {
            val key = requireNotNull(cmd.pinParameter)
            assertFalse(cmd.params.any { it.key == key })
            assertThrows(IllegalArgumentException::class.java) { cmd.toRequest() }
            assertThrows(IllegalArgumentException::class.java) { cmd.toRequest(listOf(ServiceParameter(key, "12"))) }
            val actual = cmd.toRequest(extraParams = listOf(ServiceParameter(key, "0567")))
                .setting.serviceParameters.filter { it.key == key }
            assertEquals(listOf(ServiceParameter(key, "0567")), actual)
        }
    }
}
