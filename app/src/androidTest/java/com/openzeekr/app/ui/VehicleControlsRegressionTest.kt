package com.openzeekr.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.openzeekr.app.net.model.ClimateCapabilities
import com.openzeekr.app.net.model.ClimateStatusVo
import com.openzeekr.app.ui.theme.OpenZeekrTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class VehicleControlsRegressionTest {
    @get:Rule val compose = createComposeRule()
    private val commands = mutableListOf<Map<String, String?>>()

    private fun showClimate(on: Boolean, target: Double) {
        compose.setContent {
            OpenZeekrTheme("studio_dark") {
                ClimateSheet(climate = ClimateStatusVo(preClimateActive = on, crSetTemp = target.toString()),
                    tempUnit = "c", initialTemp = target, capabilities = ClimateCapabilities(), rightHandDrive = true,
                    onRefresh = {}, onTempChange = {}, onCmd = { _, parameters -> commands.add(parameters.associate { it.key to it.value }) },
                    onDismiss = {})
            }
        }
        compose.waitForIdle()
    }

    @Test fun rightHandDriveSeatLayoutSupportsLargeTextInLightMode() = verifySeats(true, "studio_light", 1.5f)
    @Test fun classicRightHandDriveSeats() = verifySeats(true, "classic", 1f)
    @Test fun classicLeftHandDriveSeats() = verifySeats(false, "classic", 1f)
    @Test fun leftHandDriveSeatLayoutInDarkMode() = verifySeats(false, "studio_dark", 1f)

    private fun verifySeats(rightHandDrive: Boolean, theme: String, fontScale: Float) {
        val positions = setOf("main_driver_seat", "copilot_seat", "second_row_left")
        compose.setContent {
            val density = androidx.compose.ui.platform.LocalDensity.current.density
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density, fontScale)
            ) {
                OpenZeekrTheme(theme) {
                    ClimateSheet(climate = ClimateStatusVo(preClimateActive = false), tempUnit = "f",
                        initialTemp = 28.5, capabilities = ClimateCapabilities(positions, positions),
                        rightHandDrive = rightHandDrive, onRefresh = {}, onTempChange = {},
                        onCmd = { _, _ -> error("A layout change must not operate the car") }, onDismiss = {})
                }
            }
        }
        compose.onNodeWithContentDescription("Raise the temperature").assertIsNotEnabled()
        compose.onNodeWithText(com.openzeekr.app.config.Units.temp(28.5, "f")).assertExists()
        val driver = compose.onNodeWithText("Driver seat").performScrollTo().fetchSemanticsNode().boundsInRoot
        val passenger = compose.onNodeWithText("Passenger seat").fetchSemanticsNode().boundsInRoot
        assertEquals(rightHandDrive, driver.left > passenger.left)
        compose.onNodeWithText("Second-row left").assertExists()
        compose.onNodeWithText("Second-row right").assertDoesNotExist()
    }

    @Test fun studioRefreshesUnknownPowerWithoutStartingClimate() = checkPartialClimate("studio_dark")

    @Test fun classicRefreshesUnknownPowerWithoutStartingClimate() = checkPartialClimate("classic")

    private fun checkPartialClimate(theme: String) {
        val climate = mutableStateOf(ClimateStatusVo(preClimateActive = true))
        var refreshes = 0
        compose.setContent {
            OpenZeekrTheme(theme) {
                ClimateSheet(climate = climate.value, tempUnit = "c", initialTemp = 22.0,
                    capabilities = ClimateCapabilities(), rightHandDrive = true,
                    onRefresh = { refreshes++ }, onTempChange = {},
                    onCmd = { _, params -> commands.add(params.associate { it.key to it.value }) }, onDismiss = {})
            }
        }
        compose.runOnIdle { climate.value = ClimateStatusVo(interiorTemp = "27") }
        compose.onNode(hasText("Unknown") and !hasClickAction()).assertExists()
        compose.onNodeWithText("Start").assertDoesNotExist()
        compose.onNodeWithText("Stop").assertDoesNotExist()
        compose.onNodeWithText("Refresh").performClick()
        compose.runOnIdle {
            assertEquals(1, refreshes)
            assertEquals(0, commands.size)
            climate.value = ClimateStatusVo(preClimateActive = false)
        }
        compose.onNodeWithText("Refresh").assertDoesNotExist()
        compose.onNodeWithText(if (theme == "studio_dark") "Start" else "Climate").performClick()
        compose.runOnIdle { assertEquals(listOf("true"), commands.map { it["AC"] }) }
    }

    @Test fun stopCancelsDelayedStart() {
        showClimate(true, 22.0)
        compose.mainClock.autoAdvance = false
        compose.onNodeWithContentDescription("Raise the temperature").performClick()
        compose.onNodeWithText("Stop").performClick()
        compose.mainClock.advanceTimeBy(1_000)
        compose.runOnIdle { assertEquals(listOf("false"), commands.map { it["AC"] }) }
    }

    @Test fun rapidCoolStartsAtExistingTarget() = verifyPreset("Rapid cool", 16.0)
    @Test fun rapidHeatStartsAtExistingTarget() = verifyPreset("Rapid heat", 28.0)

    private fun verifyPreset(label: String, target: Double) {
        showClimate(false, target)
        compose.onNodeWithText(label).performClick()
        compose.mainClock.advanceTimeBy(1_000)
        compose.runOnIdle {
            assertEquals("true", commands.single()["AC"])
            assertEquals(target.toString(), commands.single()["AC.temp"])
        }
    }

    @Test fun disposingParkingPadReleasesFakeControllerExactlyOnce() {
        val visible = mutableStateOf(true)
        val events = mutableListOf<String>()
        compose.setContent {
            if (visible.value) Box(Modifier.size(96.dp).testTag("hold")
                .parkingHold(onHold = { events.add("start") }, onRelease = { events.add("stop") }))
        }
        compose.onNodeWithTag("hold").performTouchInput { down(center) }
        compose.runOnIdle {
            assertEquals(listOf("start"), events)
            visible.value = false
        }
        compose.runOnIdle { assertEquals(listOf("start", "stop"), events) }
    }
}
