package com.openzeekr.app.config

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SavedLocationsTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val home = GeoZone("Home", 1.3, 103.8, 50.0)
    private val both = SavedLocation(home, skipSentry = true, pauseKey = true)

    @Test fun migrateOnlyIdenticalCirclesAndPreserveTheTwoRuleSets() {
        val migrated = json.decodeStoredConfig("""
            {
              "autoSentryOnLock":true, "proximityEnabled":true, "autoUnlockOnApproach":false,
              "proximityExclusionZones":[
                {"name":"Home","lat":1.3,"lng":103.8,"radiusMeters":50},
                {"name":"Home","lat":1.3,"lng":103.8,"radiusMeters":100}
              ],
              "sentryExclusionZones":[
                {"name":"Home","lat":1.3,"lng":103.8,"radiusMeters":50},
                {"name":"Home","lat":1.3,"lng":103.8,"radiusMeters":50},
                {"name":"Home","lat":1.31,"lng":103.8,"radiusMeters":50},
                {"name":"Work","lat":1.3,"lng":103.8,"radiusMeters":50}
              ]
            }
        """.trimIndent())
        assertEquals(4, migrated.savedLocations.size)
        assertEquals(both, migrated.savedLocations.first())
        assertEquals(listOf(home, home.copy(radiusMeters = 100.0)), migrated.proximityExclusionZones)
        assertEquals(listOf(home, home.copy(lat = 1.31), home.copy(name = "Work")), migrated.sentryExclusionZones)
        assertTrue(migrated.autoSentryOnLock)
        assertTrue(migrated.proximityEnabled)
        assertFalse(migrated.autoUnlockOnApproach)
        val encoded = json.encodeToString(SecretsConfig.serializer(), migrated)
        assertFalse(encoded.contains("sentryExclusionZones"))
        assertFalse(encoded.contains("proximityExclusionZones"))
        assertEquals(migrated, json.decodeStoredConfig(encoded))
    }

    @Test fun disablingSurvivesReloadAndRestoringKeepsTheSelectedRules() {
        for (place in listOf(both, both.copy(pauseKey = false), both.copy(skipSentry = false))) {
            val disabled = SecretsConfig(savedLocations = listOf(place.copy(enabled = false)))
            val loaded = json.decodeStoredConfig(json.encodeToString(SecretsConfig.serializer(), disabled))
            assertTrue(loaded.sentryExclusionZones.isEmpty())
            assertTrue(loaded.proximityExclusionZones.isEmpty())
            val restored = loaded.copy(savedLocations = loaded.savedLocations.map { it.copy(enabled = true) })
            assertEquals(place, restored.savedLocations.single())
            assertEquals(place.skipSentry, home in restored.sentryExclusionZones)
            assertEquals(place.pauseKey, home in restored.proximityExclusionZones)
            assertTrue(loaded.signedOut().savedLocations.isEmpty())
        }
    }

    @Test fun emptySavedListCannotResurrectLegacyEntries() {
        assertTrue(json.decodeStoredConfig("""{"savedLocations":[],"sentryExclusionZones":[{"name":"Home"}]}""")
            .savedLocations.isEmpty())
        assertTrue(json.decodeStoredConfig("{}").savedLocations.isEmpty())
        val sentryOnly = json.decodeStoredConfig("""{"sentryExclusionZones":[{"name":"Work"}]}""")
        assertEquals(SavedLocation(GeoZone(name = "Work"), skipSentry = true), sentryOnly.savedLocations.single())
    }
}
