package com.openzeekr.app.net.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VehicleMapPositionTest {
    private val first = PositionVo(latitude = 1.30, longitude = 103.80, posCanBeTrusted = true)
    private val next = PositionVo(latitude = 1.32, longitude = 103.90, posCanBeTrusted = false)

    @Test fun onlyExplicitLocationRestrictionsHideThePreviousFix() {
        assertEquals(VehicleLocationIssue.SERVICES_OFF, VehicleLocationIssue.fromSettings(mapOf("rvsEnable" to "0")))
        assertEquals(VehicleLocationIssue.PRIVACY, VehicleLocationIssue.fromSettings(mapOf("privacyMode" to "0")))
        assertEquals(VehicleLocationIssue.LOCATOR_OFF, VehicleLocationIssue.fromSettings(mapOf("gpsstate" to "0")))
        assertEquals(null, VehicleLocationIssue.fromSettings(emptyMap()))
        assertEquals(null, VehicleLocationIssue.fromSettings(mapOf("gpsstate" to "1", "privacyMode" to "2")))
        assertEquals(false, VehicleLocationIssue.fromService("Network unavailable")?.suppressCachedPosition)
    }

    @Test fun newerFlaggedCoordinatesReplaceAPreviouslyTrustedAddress() {
        val cached = VehicleMapPosition.fromReport(first)
        val widget = requireNotNull(VehicleMapPosition.fromReport(next, cached))
        assertEquals(VehicleMapPosition.fromReport(next), widget)
        assertEquals(1.32 to 103.90, widget.coordinates)
        assertTrue(widget.approximate)
        assertFalse(widget.lastKnown)
    }

    @Test fun missingOrInvalidCoordinatesCanOnlyProduceALastKnownLocation() {
        val cached = requireNotNull(VehicleMapPosition.fromReport(next))
        for (invalid in listOf(null, first.copy(latitude = null), first.copy(longitude = Double.NaN),
                first.copy(latitude = 91.0), first.copy(longitude = 181.0), first.copy(latitude = 0.0, longitude = 0.0))) {
            assertNull(VehicleMapPosition.fromReport(invalid))
            val held = requireNotNull(VehicleMapPosition.fromReport(invalid, cached))
            assertEquals(cached.coordinates, held.coordinates)
            assertTrue(held.approximate)
            assertTrue(held.lastKnown)
        }
    }

    @Test fun freshReportReplacesLegacyCacheAndClearsLastKnownLabel() {
        val cached = VehicleMapPosition.restore(1.0, 2.0, approximate = false, lastKnown = true)
        for (flag in listOf(true, null)) {
            val result = requireNotNull(VehicleMapPosition.fromReport(first.copy(posCanBeTrusted = flag), cached))
            assertFalse(result.lastKnown)
            assertFalse(result.approximate)
            assertEquals(1.30 to 103.80, result.coordinates)
        }
    }
}
