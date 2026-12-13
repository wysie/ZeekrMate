package com.openzeekr.app.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ParkedKeyPolicyTest {
    @Test fun manualStopsPositioningAndCarRespectsHomeWhileAllowingManualActions() {
        var automatic = false
        var home = false
        val policy = ParkedKeyPolicy().also { it.automatic = { automatic }; it.inZone = { home } }
        assertFalse(policy.allowBeacon)
        assertFalse(policy.allowLink)
        policy.useManualKey {}.use {
            assertTrue(policy.allowLink)
            assertFalse(policy.allowBeacon)
        }
        assertFalse(policy.allowLink)
        automatic = true
        assertTrue(policy.allowBeacon)
        home = true
        assertFalse(policy.allowBeacon)
        assertFalse(policy.allowLink)
        policy.useManualKey {}.use {
            assertTrue(policy.allowLink)
            assertFalse(policy.allowBeacon)
        }
        home = false
        assertTrue(policy.allowBeacon)
        automatic = false
        assertFalse(policy.allowBeacon)
        assertFalse(policy.allowLink)
    }

    @Test fun latePresenceCannotReopenTheLinkAfterSwitchingToManual() {
        val radio = DkBleManager(android.content.ContextWrapper(null))
        radio.parkedKey.automatic = { false }
        radio.connect(null)
        assertFalse(radio.reconnectLast())
        assertEquals(DkBleManager.State.IDLE, radio.state.value)
        radio.useManualKey().use {
            radio.engageFromPresence(null)
            assertEquals(DkBleManager.State.IDLE, radio.state.value)
            radio.connect(null)
            assertEquals(DkBleManager.State.ERROR, radio.state.value)
        }
        assertEquals(DkBleManager.State.IDLE, radio.state.value)
    }

    @Test
    fun homeBlocksTheBackgroundLinkAndBeaconAcrossReconnects() {
        var parked: Boolean? = false
        val key = ParkedKeyPolicy().apply { inZone = { parked == true } }
        assertTrue(key.allowLink)
        assertTrue(key.allowBeacon)
        parked = true
        assertFalse(key.allowLink)
        assertFalse(key.allowBeacon)
        val first = key.useManualKey {}
        val second = key.useManualKey {}
        assertTrue(key.allowLink)
        assertFalse(key.allowBeacon)
        first.close()
        first.close()
        assertTrue(key.allowLink)
        second.close()
        assertFalse(key.allowLink)
        assertFalse(key.allowBeacon)
        parked = null
        assertTrue(key.allowLink)
        assertTrue(key.allowBeacon)
    }

    @Test
    fun queuedPresenceAndBackgroundReconnectCannotOpenALinkAtHome() {
        // The test Android runtime has no Bluetooth adapter. An attempted connection moves to ERROR.
        val radio = DkBleManager(android.content.ContextWrapper(null))
        var home = true
        radio.parkedKey.inZone = { home }
        radio.connect(null)
        assertFalse(radio.reconnectLast())
        radio.engageFromPresence(null)
        assertEquals(DkBleManager.State.IDLE, radio.state.value)
        radio.useManualKey().use {
            radio.engageFromPresence(null)
            assertEquals(DkBleManager.State.IDLE, radio.state.value)
            radio.connect(null)
            assertEquals(DkBleManager.State.ERROR, radio.state.value)
        }
        assertEquals(DkBleManager.State.IDLE, radio.state.value)
        home = false
        radio.connect(null)
        assertEquals(DkBleManager.State.ERROR, radio.state.value)
    }

    @Test
    fun anActiveParkingOrCalibrationOperationCanFinishAtHome() {
        var positioning = true
        val key = ParkedKeyPolicy().apply { inZone = { true }; this.positioning = { positioning } }
        assertTrue(key.allowBeacon)
        assertTrue(key.allowLink)
        positioning = false
        assertFalse(key.allowBeacon)
        assertFalse(key.allowLink)
    }
}
