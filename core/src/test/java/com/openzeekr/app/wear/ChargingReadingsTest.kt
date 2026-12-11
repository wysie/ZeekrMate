package com.openzeekr.app.wear

import com.openzeekr.app.net.model.ElectricStatusVo
import com.openzeekr.app.net.model.VehicleCapabilityParse
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class ChargingReadingsTest {
    @Test fun incompleteAndLegacyChargingReportsCannotSelectAnAction() {
        fun snapshot(ev: ElectricStatusVo): WearVehicleSnapshot {
            val report = WearVehicleSnapshot(portOpen = ev.portOpen == true, portStateKnown = ev.portOpen != null,
                charging = ev.reportedCharging, pluggedIn = ev.reportedPluggedIn)
            return WearVehicleSnapshot.decode(report.encode())
        }
        val ev = ElectricStatusVo(chargeLidAcStatus = "1")
        val partial = snapshot(ev)
        assertNull(partial.pluggedIn)
        assertNull(partial.charging)
        assertTrue(partial.portStateKnown == true)
        assertNull(partial.chargeControl)
        assertNull(snapshot(ev.copy(statusOfChargerConnection = "8")).chargeControl)
        assertNull(snapshot(ev.copy(chargerState = "99", statusOfChargerConnection = "1")).chargeControl)
        assertEquals(WearControl.CHARGE_STOP, snapshot(ev.copy(chargerState = "2")).chargeControl)
        assertEquals(WearControl.CHARGE_START, snapshot(ev.copy(chargerState = "4", dcDcConnectStatus = "1")).chargeControl)
        assertEquals(WearControl.CHARGE_PORT_CLOSE, snapshot(ev.copy(statusOfChargerConnection = "0")).chargeControl)
        for (version in 1..2) {
            assertNull(WearVehicleSnapshot.decode("""{"protocolVersion":$version,"portOpen":true,"portStateKnown":true,"charging":false,"pluggedIn":false}""").chargeControl)
        }
    }

    @Test fun conflictingCableReadingsCannotAuthorizeLidMovement() {
        val idle = ElectricStatusVo(chargeLidAcStatus = "1", statusOfChargerConnection = "0", dcDcConnectStatus = "0")
        assertTrue(idle.canClosePort)
        assertFalse(idle.copy(isPluggedIn = true).canClosePort)
        assertFalse(idle.copy(isCharging = true).canClosePort)
        assertFalse(idle.copy(dcDcConnectStatus = "9").canClosePort)
    }

    @Test fun capabilitySelectsTheReportedCurrentRange() {
        fun range(code: String, enabled: Boolean = true) = VehicleCapabilityParse.parse(Json.parseToJsonElement(
            """[{"functionCode":"C_RCS_7","paramValueUse":"$code","valueEnable":$enabled}]""")).acCurrentRange
        assertEquals(5..32, range("1"))
        assertEquals(5..45, range("2"))
        assertEquals(5..80, range("3"))
        assertNull(range("0"))
        assertNull(range("Y"))
        assertNull(range("1", false))
        assertNull(VehicleCapabilityParse.parse(null).acCurrentRange)
    }
}
