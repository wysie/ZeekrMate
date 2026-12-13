package com.openzeekr.app.ui

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.test.platform.app.InstrumentationRegistry
import com.openzeekr.app.App
import com.openzeekr.app.config.ConfigStore
import com.openzeekr.app.config.SecretsConfig
import com.openzeekr.app.net.model.VehicleInfo
import com.openzeekr.app.ui.theme.Brand
import com.openzeekr.app.ui.theme.OpenZeekrTheme
import com.openzeekr.app.ui.theme.ThemeKeys
import java.io.File
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SettingsNavigationTest {
    @get:Rule val compose = createComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as App
    private val name = "settings-test-" + UUID.randomUUID()
    private val store = ConfigStore::class.java.getDeclaredConstructor(SharedPreferences::class.java)
        .apply { isAccessible = true }.newInstance(app.getSharedPreferences(name, Context.MODE_PRIVATE))

    @After fun cleanUp() { app.deleteSharedPreferences(name) }

    private fun show(theme: String, scale: Float = 1f, owner: Boolean = true, model: String = "009", onOpen: (String) -> Unit = {}) {
        store.update {
            SecretsConfig(accessToken = "fixture", userId = "sample", vin = "TEST009", carNickname = "Hulk",
                regionCode = "SEA", countryCode = "SG", isOwner = owner, slideToUnlock = true,
                distanceUnit = "km", pressureUnit = "bar", tempUnit = "c", theme = theme)
        }
        val info = VehicleInfo(model, if (model == "009") "I43" else null, null, null, null, isOwner = owner, vin = "TEST009")
        compose.setContent {
            val config by store.config.collectAsState()
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                OpenZeekrTheme(config.theme) {
                    Scaffold(containerColor = Brand.bg, bottomBar = {
                        VehicleNavigation(Tab.SETTINGS, settingsAttention = false, rail = false, onSelect = {})
                    }) { padding ->
                        SettingsScreen(app.deps, Modifier.padding(padding), info,
                            onOpenAndroidAuto = { onOpen("auto") }, onShowAppUpdate = { onOpen("update") },
                            onOpenVehicleUpdates = if (owner) ({ onOpen("vehicle") }) else null, store = store)
                    }
                }
            }
        }
    }

    private fun tap(label: String) = compose.onNodeWithText(label).performScrollTo().performClick()
    private fun back() = compose.onNodeWithContentDescription("Back").performClick()

    private fun preview(name: String) {
        if (InstrumentationRegistry.getArguments().getString("previews") != "yes") return
        compose.waitForIdle()
        val screenshot = instrumentation.uiAutomation.takeScreenshot()
        File(app.cacheDir, "settings-" + name + ".png").outputStream().use {
            screenshot.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        screenshot.recycle()
    }

    @Test fun darkVehicleAppearanceAndAccount() {
        show(ThemeKeys.DARK)
        compose.onNodeWithText("Signed in · Singapore").assertIsDisplayed()
        compose.onNodeWithText("Hulk · Zeekr 009").assertIsDisplayed()
        compose.onNodeWithText("Mineral Green").assertIsDisplayed()
        compose.onNodeWithText("Slide to unlock").assertIsOn()
        compose.onNodeWithText("HTTP logging").assertDoesNotExist()
        preview("dark")
        compose.onNodeWithText("About ZeekrMate").performScrollTo().assertIsDisplayed()
        preview("support")
        tap("About ZeekrMate")
        compose.onNodeWithText("ZeekrMate on GitHub").assertIsDisplayed()
        back()
        compose.onNodeWithText("About ZeekrMate").assertIsDisplayed()
        tap("Paint & grille")
        compose.waitUntil(5000) {
            compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("Zeekr 009")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Grille finish").assertIsDisplayed()
        preview("vehicle")
        tap("Grille finish")
        compose.onNodeWithText("Chrome").performClick()
        compose.onNodeWithText("Chrome").assertIsDisplayed()
        tap("Paint colour")
        compose.onNodeWithText("Crystal White").performClick()
        back()
        compose.onNodeWithText("Crystal White").assertIsDisplayed()
        assertEquals("Crystal White", store.current().vehiclePaintOverrides["TEST009"])
        tap("Account")
        compose.onNodeWithText("Check for shared cars").assertIsDisplayed()
        compose.onNodeWithText("Region").assertIsDisplayed()
        back()
        compose.onNodeWithText("Account").assertIsDisplayed()
    }

    @Test fun lightPreferencesAndLinks() {
        val opened = mutableListOf<String>()
        show(ThemeKeys.LIGHT, onOpen = { opened.add(it) })
        compose.onNodeWithText("km · °C · bar").assertIsDisplayed()
        preview("light")
        tap("Vehicle updates")
        tap("Android Auto")
        assertEquals(listOf("vehicle", "auto"), opened)
        tap("Units")
        compose.onNodeWithText("°F").performClick()
        compose.waitForIdle()
        assertEquals("f", store.current().tempUnit)
        instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        compose.onNodeWithText("km · °F · bar").assertIsDisplayed()
        tap("Appearance")
        compose.onNodeWithText("Dark").performClick()
        compose.onNodeWithText("Dark").assertIsDisplayed()
        assertEquals(ThemeKeys.DARK, store.current().theme)
    }

    @Test fun largerTextAndSharedVehicle() {
        show(ThemeKeys.LIGHT, 1.5f, owner = false)
        compose.onNodeWithText("Vehicle updates").assertDoesNotExist()
        compose.onNodeWithText("Signed in · Singapore").assertIsDisplayed()
        val labels = listOf("Vehicle", "Location", "Security", "Schedule", "Settings")
        val nav = labels.map { label ->
            compose.onAllNodes(androidx.compose.ui.test.hasText(label) and
                androidx.compose.ui.test.SemanticsMatcher.expectValue(
                    androidx.compose.ui.semantics.SemanticsProperties.Role, androidx.compose.ui.semantics.Role.Tab,
                )).fetchSemanticsNodes().single()
        }
        org.junit.Assert.assertTrue(nav.all { it.boundsInRoot.height == nav.first().boundsInRoot.height })
        preview("large")
        tap("Logs and diagnostics")
        compose.onNodeWithText("HTTP logging").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("BLE logging").performScrollTo().assertIsDisplayed()
        instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        tap("App updates")
        compose.onNodeWithText("Release notes").assertIsDisplayed()
        compose.onNodeWithText("Check for updates").performScrollTo().assertIsDisplayed()
        back()
        tap("About ZeekrMate")
        compose.onNodeWithText("Developer mode").assertDoesNotExist()
        compose.onNodeWithText("OpenZeekr on GitHub").performScrollTo().assertIsDisplayed()
    }

    @Test fun developerModeStaysBehindAbout() {
        show(ThemeKeys.DARK)
        tap("About ZeekrMate")
        val version = "Version " + app.deps.appVersion
        repeat(9) { tap(version) }
        compose.onNodeWithText("Developer mode").assertDoesNotExist()
        tap(version)
        compose.onNodeWithText("Developer mode").performScrollTo().assertIsOn()
        tap("Developer mode")
        compose.onNodeWithText("Hero lab (graphics test)").assertDoesNotExist()
        assertEquals(false, store.current().devMode)
    }

    @Test fun paintOnlyCarOmitsGrilleOnBothScreens() {
        show(ThemeKeys.DARK, model = "7X")
        compose.onNodeWithText("Paint & grille").assertDoesNotExist()
        tap("Paint colour")
        compose.onNodeWithText("Vehicle appearance").assertIsDisplayed()
        compose.onNodeWithText("Paint colour").assertIsDisplayed()
        compose.onNodeWithText("Grille finish").assertDoesNotExist()
    }

    @Test fun classicControlsAndVehicleSwitch() {
        show(ThemeKeys.CLASSIC)
        tap("Slide to unlock")
        assertEquals(false, store.current().slideToUnlock)
        preview("classic")
        tap("Quick actions & widget")
        compose.onNodeWithText("Customise controls").assertIsDisplayed()
        instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        tap("Paint & grille")
        compose.runOnIdle { store.update { it.copy(vin = "SECOND", carNickname = "") } }
        compose.onNodeWithText("Grille finish").assertDoesNotExist()
        compose.onNodeWithText("Mineral Green").assertDoesNotExist()
        compose.onNodeWithText("Paint & grille").assertDoesNotExist()
    }
}
