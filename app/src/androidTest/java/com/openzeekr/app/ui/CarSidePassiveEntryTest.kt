package com.openzeekr.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.openzeekr.app.ble.PassiveKeyTarget
import com.openzeekr.app.ble.PassiveSetting
import com.openzeekr.app.ble.PassiveSettings
import com.openzeekr.app.ui.theme.OpenZeekrTheme
import com.openzeekr.app.ui.theme.ThemeKeys
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class CarSidePassiveEntryTest {
    @get:Rule val compose = createComposeRule()
    private val key = PassiveKeyTarget("account", "region", "service", "car", "device", "key")
    private val connected = mutableStateOf(false)
    private val writes = mutableListOf<Pair<PassiveSetting, Boolean>>()

    private fun show(theme: String = ThemeKeys.DARK, read: suspend () -> PassiveSettings) {
        compose.setContent {
            OpenZeekrTheme(theme) {
                Column {
                    CarSidePassiveEntry(key, enabled = true, connected = connected.value, connecting = false,
                        onConnect = { connected.value = true }, currentTarget = { key }, read = { read() },
                        send = { _, setting, desired -> writes.add(setting to desired); true })
                }
            }
        }
    }

    @Test fun connectingCancellingAndRefreshingNeverChangeTheCar() {
        var report = PassiveSettings(walkAway = false)
        show { report }
        compose.onNodeWithText("Set…").assertDoesNotExist()
        compose.onNodeWithText("Walk-away auto-lock (car-side)").assertIsNotEnabled()
        compose.onNodeWithText("Connect").performClick()
        compose.onNodeWithContentDescription("Approach unlock (car-side), Set…").performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { report = PassiveSettings(true, false) }
        compose.onNodeWithText("Refresh").performClick()
        compose.onNodeWithText("On").assertIsDisplayed()
        compose.onNodeWithText("Off").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, writes.size) }
    }

    @Test fun onlyTheChosenSettingWaitsAndLosingTheLinkDoesNotRepeatTheWrite() {
        connected.value = true
        val confirmation = CompletableDeferred<PassiveSettings>()
        show { if (writes.isEmpty()) PassiveSettings(walkAway = true) else confirmation.await() }
        compose.onNodeWithText("Set…").performClick()
        compose.onNodeWithText("Turn off").performClick()
        compose.onNodeWithText("Turning off…").assertIsDisplayed()
        compose.onNodeWithText("On").assertIsDisplayed()
        compose.onNodeWithText("Walk-away auto-lock (car-side)").assertIsNotEnabled()
        compose.onNodeWithText("Refresh").assertIsNotEnabled()
        compose.runOnIdle { connected.value = false }
        compose.runOnIdle { confirmation.complete(PassiveSettings(approach = false)) }
        compose.onNodeWithText("Off").assertIsDisplayed()
        compose.onNodeWithText("On").assertIsDisplayed()
        compose.onNodeWithText("Connect").performClick()
        compose.runOnIdle { assertEquals(listOf(PassiveSetting.APPROACH to false), writes) }
    }

    @Test fun doubleTapOnKnownSwitchSendsOnlyOneChange() {
        connected.value = true
        val confirmation = CompletableDeferred<PassiveSettings>()
        show { if (writes.isEmpty()) PassiveSettings(true, false) else confirmation.await() }
        compose.onNodeWithText("Walk-away auto-lock (car-side)").performTouchInput { doubleClick() }
        compose.onNodeWithText("Turning on…").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(listOf(PassiveSetting.WALK_AWAY to true), writes)
            confirmation.complete(PassiveSettings(true, true))
        }
        compose.onNodeWithText("Refresh").assertIsEnabled()
    }

    @Test fun classicRecoversAfterAnUnresponsiveRead() {
        var first = true
        show(ThemeKeys.CLASSIC) {
            if (first) {
                first = false
                awaitCancellation()
            }
            PassiveSettings(true, false)
        }
        compose.onNodeWithText("Approach unlock (car-side)").assertIsDisplayed()
        compose.waitUntil(12_000) {
            compose.onAllNodes(hasText("Zeekr took too long", substring = true))
                .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
        compose.onNodeWithText("Refresh").assertIsEnabled().performClick()
        compose.onNodeWithText("On").assertIsDisplayed()
        compose.onNodeWithText("Off").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, writes.size) }
    }
}
