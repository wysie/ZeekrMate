package com.openzeekr.app.remote

import com.openzeekr.app.net.model.BasicVehicleStatusVo
import com.openzeekr.app.net.model.PositionVo
import com.openzeekr.app.net.model.VehicleStatusBean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProximityVehiclePositionTest {
    private val now = 1_800_000_000_000L
    private val position = PositionVo(latitude = 1.28, longitude = 103.86, posCanBeTrusted = true)

    @Test
    fun acceptsRecentPositionOnlyForTheSelectedVehicle() {
        val snapshot = snapshot()
        assertEquals(position, snapshot.recentProximityPosition("selected", now))
        assertNull(snapshot.recentProximityPosition("different", now))
    }

    @Test
    fun pollingAgainDoesNotMakeOldVehicleCoordinatesFresh() {
        val snapshot = snapshot(reportedAt = now - 10 * 60_000L)
        assertNull(snapshot.recentProximityPosition("selected", now))
    }

    @Test
    fun handlesMissingReportTimestampAndRejectsUnusableCoordinates() {
        assertEquals(position, snapshot(reportedAt = null).recentProximityPosition("selected", now))
        assertNull(snapshot(position.copy(posCanBeTrusted = false)).recentProximityPosition("selected", now))
        assertNull(snapshot(position.copy(latitude = 91.0)).recentProximityPosition("selected", now))
        assertNull(snapshot(PositionVo(latitude = 0.0, longitude = 0.0)).recentProximityPosition("selected", now))
    }

    private fun snapshot(location: PositionVo = position, reportedAt: Long? = now - 1_000L) =
        VehicleSnapshot(
            vin = "selected",
            checkedAt = now,
            status = VehicleStatusBean(
                basicVehicleStatus = BasicVehicleStatusVo(position = location),
                updateTime = reportedAt,
            ),
        )
}
