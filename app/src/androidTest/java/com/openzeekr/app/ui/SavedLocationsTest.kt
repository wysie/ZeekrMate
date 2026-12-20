package com.openzeekr.app.ui

import android.Manifest
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.location.Location
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.platform.app.InstrumentationRegistry
import com.openzeekr.app.config.ConfigStore
import com.openzeekr.app.config.GeoZone
import com.openzeekr.app.config.SavedLocation
import com.openzeekr.app.ui.theme.Brand
import com.openzeekr.app.ui.theme.OpenZeekrTheme
import com.openzeekr.app.ui.theme.ThemeKeys
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SavedLocationsTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "locations-test-" + UUID.randomUUID()
    private val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    private val home = GeoZone("Home", 1.3, 103.8, 50.0)
    private val entry = SavedLocation(home, skipSentry = true, pauseKey = true)

    private fun reopen(): ConfigStore = ConfigStore::class.java.getDeclaredConstructor(SharedPreferences::class.java)
        .apply { isAccessible = true }.newInstance(prefs)

    @After fun cleanUp() { context.deleteSharedPreferences(name) }

    private fun show(theme: String, fromKey: Boolean = false, fix: Location? = null, existing: Boolean = true): ConfigStore {
        val store = reopen()
        if (existing) store.changeLocation(null, entry)
        compose.setContent {
            val cfg by store.config.collectAsState()
            val activity = LocalContext.current
            val testContext = remember(activity) {
                object : ContextWrapper(activity) {
                    override fun checkPermission(permission: String, pid: Int, uid: Int): Int = when (permission) {
                        Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION ->
                            if (fix == null) PackageManager.PERMISSION_DENIED else PackageManager.PERMISSION_GRANTED
                        else -> super.checkPermission(permission, pid, uid)
                    }
                }
            }
            OpenZeekrTheme(theme) {
                Scaffold(containerColor = Brand.bg) { padding ->
                    CompositionLocalProvider(LocalContext provides testContext) {
                        SavedLocationsScreen(cfg.savedLocations, fromKey, supportsSentry = true,
                            currentLocation = { fix }, onChange = store::changeLocation, modifier = Modifier.padding(padding))
                    }
                }
            }
        }
        return store
    }

    private fun preview(tag: String) {
        if (InstrumentationRegistry.getArguments().getString("previews") != "yes") return
        compose.waitForIdle()
        val screenshot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        java.io.File(context.cacheDir, "locations-$tag.png").outputStream().use {
            screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        screenshot.recycle()
    }

    @Test fun oldSettingsMigrateThroughPersistenceAndEditsAreAtomic() {
        val old = """{"name":"Home","lat":1.3,"lng":103.8,"radiusMeters":50}"""
        prefs.edit().putString("config_json",
            """{"sentryExclusionZones":[$old],"proximityExclusionZones":[$old]}""").apply()
        val store = reopen()
        assertEquals(entry, store.current().savedLocations.single())
        val moved = entry.copy(zone = home.copy(lat = 1.4))
        assertTrue(store.changeLocation(entry, moved))
        assertFalse(store.changeLocation(entry, null))
        assertFalse(store.changeLocation(null, moved))
        val restored = reopen().current()
        assertEquals(listOf(moved.zone), restored.proximityExclusionZones)
        assertEquals(listOf(moved.zone), restored.sentryExclusionZones)
        assertTrue(store.changeLocation(moved, null))
        assertTrue(reopen().current().savedLocations.isEmpty())
    }

    @Test fun disablingAndRestoringPreservesIndependentRules() {
        val store = show(ThemeKeys.DARK)
        preview("list")
        val skip = compose.onNodeWithText("Skip automatic Sentry")
        val pause = compose.onNodeWithText("Pause hands-free locking and unlocking")
        skip.assertIsOn().performClick()
        assertTrue(store.current().sentryExclusionZones.isEmpty())
        assertEquals(listOf(home), store.current().proximityExclusionZones)
        compose.onNodeWithText("Home").performClick()
        assertTrue(reopen().current().proximityExclusionZones.isEmpty())
        pause.assertIsNotEnabled().assertIsOn()
        compose.onNodeWithText("Home").performClick()
        skip.assertIsOff()
        pause.assertIsOn()
        assertEquals(entry.copy(skipSentry = false), reopen().current().savedLocations.single())
    }

    @Test fun classicCancelThenConfirmRemovalDeletesFromBothLists() {
        val store = show(ThemeKeys.CLASSIC, fromKey = true)
        compose.onNodeWithContentDescription("Edit Home").performClick()
        compose.onNodeWithText("Remove location").performScrollTo().performClick()
        compose.onNode(hasText("Cancel") and hasAnyAncestor(isDialog() and hasAnyDescendant(hasText("Remove")))).performClick()
        assertEquals(entry, store.current().savedLocations.single())
        compose.onNodeWithText("Remove location").performScrollTo().performClick()
        compose.onNodeWithText("Remove").performClick()
        compose.onNodeWithText("Home").assertDoesNotExist()
        assertTrue(reopen().current().savedLocations.isEmpty())
    }

    @Test fun addCurrentLocationFromDigitalKeyStartsWithOnlyKeyPaused() {
        val fix = Location("test").apply { latitude = home.lat; longitude = home.lng }
        val store = show(ThemeKeys.DARK, fromKey = true, fix = fix, existing = false)
        compose.onNodeWithText("Add current location").performScrollTo().performClick()
        compose.onNodeWithText("Pause hands-free locking and unlocking").assertIsOn()
        compose.onNodeWithText("Skip automatic Sentry").assertIsOff().performClick()
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement("Home")
        compose.onAllNodes(hasSetTextAction())[1].performTextReplacement("50")
        assertTrue(store.current().savedLocations.isEmpty())
        compose.onNodeWithText("Save").performScrollTo().performClick()
        compose.onNodeWithText("Home").assertIsOn()
        assertEquals(entry, reopen().current().savedLocations.single())
    }

    @Test fun addFromMapInSecurityStartsWithOnlySentrySkipped() {
        val fix = Location("test").apply { latitude = home.lat; longitude = home.lng }
        show(ThemeKeys.LIGHT, fix = fix, existing = false)
        compose.onNodeWithText("Add on map").performScrollTo().performClick()
        compose.onNodeWithText("Use this location").performClick()
        compose.onNodeWithText("Pause hands-free locking and unlocking").assertIsOff()
        compose.onNodeWithText("Skip automatic Sentry").assertIsOn()
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement("Home")
        compose.onNodeWithText("Save").performScrollTo().performClick()
        compose.onNodeWithText("Home").assertIsOn()
        val saved = reopen().current().savedLocations.single()
        assertTrue(saved.skipSentry)
        assertFalse(saved.pauseKey)
        assertEquals(home.lat, saved.zone.lat, 0.00001)
        assertEquals(home.lng, saved.zone.lng, 0.00001)
    }

    @Test fun mapPickerDoesNotRequireAPhoneLocationOrSaveOnCancel() {
        val store = show(ThemeKeys.DARK, fromKey = true)
        compose.onNodeWithText("Add on map").performScrollTo().performClick()
        preview("map")
        compose.onNodeWithText("Use this location").assertIsNotEnabled()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Home").assertIsOn()
        assertEquals(listOf(entry), store.current().savedLocations)
    }

    @Test fun renamingPreservesTheExactRadiusFromTheOldMapSlider() {
        val original = home.copy(radiusMeters = 97.75)
        reopen().changeLocation(null, entry.copy(zone = original))
        show(ThemeKeys.DARK, existing = false)
        compose.onNodeWithContentDescription("Edit Home").performClick()
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement("House")
        compose.onNodeWithText("Save").performScrollTo().performClick()
        compose.onNodeWithText("House").assertIsOn()
        assertEquals(original.copy(name = "House"), reopen().current().savedLocations.single().zone)
    }

    @Test fun editingRadiusAndNameChangesBothRulesOnlyWhenSaved() {
        val store = show(ThemeKeys.LIGHT)
        compose.onNodeWithContentDescription("Edit Home").performClick()
        preview("edit")
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement("Office")
        compose.onAllNodes(hasSetTextAction())[1].performTextReplacement("75")
        assertEquals(entry, store.current().savedLocations.single())
        compose.onNodeWithText("Save").performScrollTo().performClick()
        compose.onNodeWithText("Office").assertIsOn()
        assertEquals(entry.copy(zone = home.copy(name = "Office", radiusMeters = 75.0)),
            reopen().current().savedLocations.single())
    }
}
