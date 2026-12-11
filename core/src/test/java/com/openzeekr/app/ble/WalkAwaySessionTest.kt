package com.openzeekr.app.ble

import com.openzeekr.app.ble.DkBleManager.State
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
        assertEquals("A", departure)
        assertFalse(walkAwayVinMatches(departure, selected))
        assertNull(session.observe(State.ERROR, null))
    }

    @Test fun switchingAfterLinkLossCannotRedirectTheDeferredCloudLock() {
        session.observe(State.SESSION_READY, "A")
        val departure = requireNotNull(session.observe(State.IDLE, null))
        assertTrue(walkAwayVinMatches(departure, "A"))
        session.observe(State.SESSION_READY, "B")
        assertFalse(walkAwayVinMatches(departure, "B"))
        assertEquals("B", session.observe(State.IDLE, null))
    }

    @Test fun anotherCarsManualLockCannotConfirmThisDeparture() {
        val arrival = ApproachArrival()
        assertTrue(arrival.onVehicleLocked("B", 100L, 100L, manual = true))
        session.observe(State.SESSION_READY, "A")
        val leaving = requireNotNull(session.observe(State.IDLE, null))
        assertNotEquals(leaving, arrival.waitingForDepartureVin)
        assertEquals("B", arrival.waitingForDepartureVin)
        arrival.onDeparture()
        assertNull(arrival.waitingForDepartureVin)
    }

    @Test fun resetDiscardsTheEncounter() {
        session.observe(State.SESSION_READY, "A")
        session.reset()
        assertNull(session.observe(State.IDLE, null))
    }
}
