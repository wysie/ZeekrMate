package com.openzeekr.app.ble

import com.openzeekr.app.ble.DkBleManager.State
import com.openzeekr.app.net.model.AdditionalStatusVo
import com.openzeekr.app.net.model.DrivingSafetyStatusVo
import com.openzeekr.app.net.model.VehicleStatusBean
import com.openzeekr.app.remote.VehicleSnapshot
import org.junit.Assert.*
import org.junit.Test

class WalkAwaySessionTest {
    private val session = WalkAwaySession()

    @Test fun transportOrMissingIdentityCannotCreateADeparture() {
        for (state in listOf(State.IDLE, State.CONNECTING, State.CONNECTED, State.ERROR, State.SESSION_READY, State.IDLE)) {
            assertNull(session.observe(state, null))
        }
        session.observe(State.SESSION_READY, " ")
        assertNull(session.observe(State.IDLE, null))
    }

    @Test fun switchingBeforeTheLinkDropsCannotRetargetTheDeparture() {
        session.observe(State.SESSION_READY, "A")
        val selected = "B"
        session.observe(State.CONNECTED, null)
        val departure = requireNotNull(session.observe(State.IDLE, null))
        assertEquals("A", departure.vin)
        assertFalse(walkAwayVinMatches(departure.vin, selected))
        assertNull(session.observe(State.ERROR, null))
    }

    @Test fun switchingAfterLinkLossCannotRedirectTheDeferredCloudLock() {
        session.observe(State.SESSION_READY, "A")
        val departure = requireNotNull(session.observe(State.IDLE, null))
        assertTrue(walkAwayVinMatches(departure.vin, "A"))
        session.observe(State.SESSION_READY, "B")
        assertFalse(walkAwayVinMatches(departure.vin, "B"))
        assertEquals("B", session.observe(State.IDLE, null)?.vin)
    }

    @Test fun anotherCarsManualLockCannotConfirmThisDeparture() {
        val arrival = ApproachArrival()
        assertTrue(arrival.onVehicleLocked("B", 100L, 100L, manual = true))
        session.observe(State.SESSION_READY, "A")
        val leaving = requireNotNull(session.observe(State.IDLE, null))
        assertNotEquals(leaving.vin, arrival.waitingForDepartureVin)
        assertEquals("B", arrival.waitingForDepartureVin)
        arrival.onDeparture()
        assertNull(arrival.waitingForDepartureVin)
    }

    @Test fun resetDiscardsTheEncounter() {
        session.observe(State.SESSION_READY, "A")
        session.reset()
        assertNull(session.observe(State.IDLE, null))
    }

    private fun lockedVisit() = WalkAwayReadings().apply {
        record(BluetoothLockReading(true, 49_000))
        session.observe(State.SESSION_READY, "009", this)
    }

    @Test fun distantLockedReconnectDoesNotNeedAnotherLockWhenCloudIsBehind() {
        val reports = lockedVisit()
        // 15:57:50 authenticated, last locked report 15:57:49. Never reached the car.
        for (rssi in listOf(-89, -93, -94, -96, -97)) {
            session.observe(State.SESSION_READY, "009", reports)
            session.sample("009", far = rssi <= -75)
        }
        val drop = requireNotNull(session.observe(State.IDLE, null))
        fun cloud(at: Long, lock: String) = VehicleSnapshot("009", VehicleStatusBean(
            updateTime = at, additionalVehicleStatus = AdditionalStatusVo(
                drivingSafetyStatus = DrivingSafetyStatusVo(centralLockingStatus = lock))))
        // 15:58:11 cloud read was 43 seconds old.
        assertTrue(drop.distantLockedOnly(71_426, cloud(28_170, "1")))
        assertFalse(drop.distantLockedOnly(71_426, cloud(49_000, "0")))
        assertFalse(drop.distantLockedOnly(71_426, cloud(52_000, "0")))
        assertFalse(drop.distantLockedOnly(109_001, null))
        assertFalse(drop.distantLockedOnly(48_999, null))
        assertNull(session.observe(State.IDLE, null))
    }

    @Test fun keepFallbackForRealDeparturesAndUncertainEncounters() {
        for (case in listOf("near", "single", "missing", "split", "unlocked", "relocked", "replacement", "other")) {
            val readings = lockedVisit()
            if (case == "near") session.sample("009", far = false)
            session.sample("009", far = true)
            if (case != "single") session.sample("009", far = true)
            when (case) {
                "missing" -> session.observe(State.SESSION_READY, "009", null)
                "split" -> readings.record(null)
                "unlocked" -> readings.record(BluetoothLockReading(false, 58_000))
                "relocked" -> {
                    readings.record(BluetoothLockReading(false, 58_000))
                    readings.record(BluetoothLockReading(true, 59_000))
                }
                "replacement" -> lockedVisit()
                "other" -> session.observe(State.SESSION_READY, "7X", readings)
            }
            val drop = requireNotNull(session.observe(State.ERROR, null))
            assertFalse(case, drop.distantLockedOnly(71_426, null))
        }
    }
}
