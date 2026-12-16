package com.openzeekr.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.openzeekr.app.ble.BluetoothEntryReport
import com.openzeekr.app.ble.PassiveKeyTarget
import com.openzeekr.app.ble.PassiveSetting
import com.openzeekr.app.ble.PassiveSettings
import com.openzeekr.app.config.PassiveEntryMode
import com.openzeekr.app.ui.theme.OpenZeekrTheme
import com.openzeekr.app.ui.theme.ThemeKeys
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PassiveEntryControlsTest {
    @get:Rule val compose = createComposeRule()
    private val key = mutableStateOf(PassiveKeyTarget("owner", "id", "service", "vin", "device", "key"))
    private val mode = mutableStateOf(PassiveEntryMode.PHONE)
    private var writes = 0
    private var reads = 0
    private var activations = 0
    private val connected = mutableStateOf(true)
    private val reports = MutableStateFlow<BluetoothEntryReport?>(null)

    private fun show(theme: String = ThemeKeys.DARK, read: suspend (Int) -> PassiveSettings) {
        compose.setContent {
            OpenZeekrTheme(theme) {
                Column {
                    PassiveEntryControls(mode.value, key.value, true, connected.value, false,
                        onConnect = { connected.value = true }, currentTarget = { key.value },
                        bluetoothReports = { reports },
                        read = { read(++reads) },
                        send = { _, setting, on ->
                            assertEquals(PassiveEntryMode.MANUAL, mode.value)
                            assertEquals(PassiveSetting.WALK_AWAY, setting)
                            assertTrue(on)
                            writes++
                            true
                        },
                        onPhoneControl = { mode.value = if (it) PassiveEntryMode.PHONE else PassiveEntryMode.MANUAL },
                        onStartEdit = { mode.value = PassiveEntryMode.MANUAL },
                        onActivate = { target, report ->
                            activations++
                            assertEquals(key.value, target)
                            assertTrue(report.bothEnabled)
                            connected.value.also { if (it) mode.value = PassiveEntryMode.CAR }
                        })
                }
            }
        }
    }

    @Test fun bluetoothReportsUpdateWithoutWritingOrEnablingCarControl() {
        val lookup = CompletableDeferred<PassiveSettings>()
        show { lookup.await() }
        compose.onNodeWithText("Car").performClick()
        compose.onNodeWithText("No Bluetooth report", substring = true).assertExists()
        compose.runOnIdle { reports.value = BluetoothEntryReport(100, true, false, false, true) }
        compose.onNodeWithText("Switch On · Automatic Off").assertExists()
        compose.onNodeWithText("Switch Off · Automatic On").assertExists()
        compose.runOnIdle {
            lookup.complete(PassiveSettings())
            reports.value = BluetoothEntryReport(200, true, true, true, true)
        }
        compose.onNodeWithText("Switch On · Automatic Off").assertDoesNotExist()
        compose.onNodeWithText("Use car control").performScrollTo().assertIsNotEnabled()
        compose.runOnIdle { connected.value = false }
        compose.onNodeWithText("Last received", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Connect this car", substring = true).assertExists()
        compose.runOnIdle {
            assertEquals(1, reads)
            assertEquals(0, writes)
            assertEquals(0, activations)
            assertEquals(PassiveEntryMode.PHONE, mode.value)
        }
    }

    @Test fun inspectingOrCancellingNeverChangesTheModeAndManualIsImmediate() {
        show { PassiveSettings() }
        compose.onNodeWithText("Car").performClick()
        compose.onNodeWithText("Use car control").assertIsNotEnabled()
        compose.onNodeWithText("Close").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(PassiveEntryMode.PHONE, mode.value) }
        compose.onNodeWithText("Manual").performClick()
        compose.runOnIdle {
            assertEquals(PassiveEntryMode.MANUAL, mode.value)
            assertEquals(0, writes)
            assertEquals(0, activations)
        }
    }

    @Test fun classicRequiresFreshConfirmationEvenIfBothRowsLookOn() {
        show(ThemeKeys.CLASSIC) { if (it == 2) PassiveSettings(approach = true) else PassiveSettings(true, true) }
        compose.onNodeWithText("Car").performClick()
        compose.onNodeWithText("Use car control").performScrollTo().assertIsEnabled().performClick()
        compose.onNodeWithText("Use car control").assertIsNotEnabled()
        compose.runOnIdle {
            assertEquals(2, reads)
            assertEquals(0, activations)
            assertEquals(PassiveEntryMode.PHONE, mode.value)
        }
        compose.onNodeWithText("Refresh").performScrollTo().performClick()
        compose.onNodeWithText("Use car control").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(1, activations)
            assertEquals(PassiveEntryMode.CAR, mode.value)
            assertEquals(0, writes)
        }
        compose.onNodeWithText("Phone").performClick()
        compose.onNodeWithText("Use phone control").performClick()
        compose.runOnIdle { assertEquals(PassiveEntryMode.PHONE, mode.value) }
    }

    @Test fun explicitWritePausesPhoneThenSeparateHandoffEnablesCar() {
        connected.value = false
        show { PassiveSettings(true, writes == 1) }
        compose.onNodeWithText("Car").performClick()
        compose.onNodeWithText("Connect").performScrollTo().performClick()
        compose.onNodeWithText("Walk-away auto-lock (car-side)").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(PassiveEntryMode.MANUAL, mode.value) }
        compose.onNodeWithText("Use car control").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(PassiveEntryMode.CAR, mode.value)
            assertEquals(1, writes)
            assertEquals(3, reads)
        }
        compose.onNodeWithText("Manual").performClick()
        compose.runOnIdle { assertEquals(PassiveEntryMode.MANUAL, mode.value) }
    }

    @Test fun losingTheConnectionDuringHandoffLeavesThePreviousModeInPlace() {
        val reply = CompletableDeferred<PassiveSettings>()
        show { if (it > 1) reply.await() else PassiveSettings(true, true) }
        compose.onNodeWithText("Car").performClick()
        compose.onNodeWithText("Use car control").performScrollTo().performClick()
        compose.runOnIdle {
            connected.value = false
            reply.complete(PassiveSettings(true, true))
        }
        compose.onNodeWithText("Couldn’t confirm the connected key", substring = true).assertExists()
        compose.runOnIdle {
            assertEquals(PassiveEntryMode.PHONE, mode.value)
            assertEquals(0, writes)
        }
    }

    @Test fun changingKeysDuringConfirmationCannotActivateAnotherCar() {
        val reply = CompletableDeferred<PassiveSettings>()
        show { if (it > 1) reply.await() else PassiveSettings(true, true) }
        compose.onNodeWithText("Car").performClick()
        compose.onNodeWithText("Use car control").performScrollTo().performClick()
        compose.runOnIdle {
            key.value = key.value.copy(cloudKeyId = "replacement")
            reply.complete(PassiveSettings(true, true))
        }
        compose.runOnIdle {
            assertEquals(0, activations)
            assertEquals(PassiveEntryMode.PHONE, mode.value)
        }
    }
}
