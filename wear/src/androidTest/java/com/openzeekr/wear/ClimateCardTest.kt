package com.openzeekr.wear

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.openzeekr.app.wear.WearVehicleSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ClimateCardTest {
    @get:Rule val compose = createComposeRule()

    @Test fun stepperStopsAtTheSupportedHalfDegreeLimits() {
        val target = mutableStateOf(28.0)
        compose.setContent {
            ClimateCard(target.value, null, "c", false, canRefresh = false, onRefresh = {}, enabled = true,
                onTemp = { target.value = it }, onToggle = {})
        }
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val warmer = compose.onNodeWithContentDescription(context.getString(R.string.wear_warmer_cd))
        repeat(2) { warmer.performClick() }
        compose.onNodeWithText("28.5°C").assertExists()
        compose.runOnIdle { target.value = 16.0 }
        val cooler = compose.onNodeWithContentDescription(context.getString(R.string.wear_cooler_cd))
        repeat(2) { cooler.performClick() }
        compose.onNodeWithText("15.5°C").assertExists()
    }

    @Test fun missingPowerOffersRetryUntilPhoneReportsPowerAgain() {
        val snapshot = mutableStateOf(WearVehicleSnapshot(acOn = true, insideTempC = 26.0))
        val commands = mutableListOf<Boolean>()
        var retries = 0
        compose.setContent {
            ClimateCard(22.0, snapshot.value.insideTempC, "c", snapshot.value.acOn,
                canRefresh = true, onRefresh = { retries++ }, enabled = true,
                onTemp = {}, onToggle = { commands.add(it) })
        }
        compose.onNodeWithText("Stop").assertExists()
        compose.runOnIdle {
            snapshot.value = WearVehicleSnapshot.decode("""{"cloudOnline":true,"insideTempC":27}""")
        }
        compose.onNodeWithText("Unknown").assertExists()
        compose.onNodeWithText("Start").assertDoesNotExist()
        compose.onNodeWithText("Stop").assertDoesNotExist()
        compose.onNodeWithText("Retry").performClick()
        compose.runOnIdle {
            assertEquals(1, retries)
            assertTrue(commands.isEmpty())
            snapshot.value = WearVehicleSnapshot(acOn = false, insideTempC = 27.0)
        }
        compose.onNodeWithText("Start").performClick()
        compose.runOnIdle { assertEquals(listOf(true), commands) }
    }

    @Test fun lidOnlyReportOffersRetryBeforeAnyChargingCommand() {
        val snap = mutableStateOf(WearVehicleSnapshot(protocolVersion = WearVehicleSnapshot.CURRENT_VERSION, portOpen = true, portStateKnown = true))
        val actions = mutableListOf<com.openzeekr.app.wear.WearControl>()
        compose.setContent {
            ChargeCard(snap.value, enabled = true, canRefresh = true, onRefresh = {
                snap.value = snap.value.copy(charging = false, pluggedIn = true)
            }) { action, _ -> actions.add(action) }
        }
        compose.onNodeWithText("Close charge port").assertDoesNotExist()
        compose.onNodeWithText("Retry").performClick()
        compose.onNodeWithText("Start charging").performClick()
        compose.runOnIdle { assertEquals(listOf(com.openzeekr.app.wear.WearControl.CHARGE_START), actions) }
    }

    @Test fun legacyPhoneExplainsWhenCableStatusCannotBeRead() {
        val snap = WearVehicleSnapshot.decode("""{"protocolVersion":2,"portOpen":true,"portStateKnown":true,"pluggedIn":false,"charging":false}""")
        compose.setContent {
            ChargeCard(snap, enabled = true, canRefresh = true, onRefresh = {}) { _, _ -> error("Unexpected control") }
        }
        compose.onNodeWithText("Update ZeekrMate on your phone to check the charge port and cable.").assertExists()
        compose.onNodeWithText("Close charge port").assertDoesNotExist()
        compose.onNodeWithText("Retry").assertDoesNotExist()
    }
}
