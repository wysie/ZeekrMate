package com.openzeekr.app.ble

import com.openzeekr.app.ble.DkBleManager.State
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WalkAwaySessionTest {
    private val session = WalkAwaySession()

    @Test
    fun startingAwayOrFailingToConnectIsNeverADeparture() {
        for (state in listOf(State.IDLE, State.SCANNING, State.CONNECTING, State.CONNECTED, State.ERROR, State.IDLE)) {
            assertFalse(state.name, session.observe(state))
        }
    }

    @Test
    fun eachAuthenticatedEncounterCanProduceOnlyOneDeparture() {
        assertFalse(session.observe(State.SESSION_READY))
        assertFalse(session.observe(State.SESSION_READY))
        assertTrue(session.observe(State.IDLE))
        assertFalse(session.observe(State.SCANNING))
        assertFalse(session.observe(State.CONNECTED))
        assertFalse(session.observe(State.ERROR))
        assertFalse(session.observe(State.SESSION_READY))
        assertTrue(session.observe(State.ERROR))
    }

    @Test
    fun restartingTheMonitorCannotReuseAPreviousEncounter() {
        session.observe(State.SESSION_READY)
        session.reset()
        assertFalse(session.observe(State.IDLE))
        assertFalse(session.observe(State.SESSION_READY))
        assertTrue(session.observe(State.SCANNING))
    }
}
