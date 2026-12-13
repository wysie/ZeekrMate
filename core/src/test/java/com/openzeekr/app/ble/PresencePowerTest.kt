package com.openzeekr.app.ble

import com.openzeekr.app.ble.MotionMonitor.Motion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PresencePowerTest {
    @Test fun bridgeCoversStartupAndEndsAsSoonAsTheServiceCanTakeOver() {
        for (state in listOf(DkBleManager.State.IDLE, DkBleManager.State.SCANNING, DkBleManager.State.ERROR)) {
            assertFalse(canReleaseBridge(state, true))
        }
        for (state in listOf(DkBleManager.State.CONNECTING, DkBleManager.State.CONNECTED)) {
            assertFalse(canReleaseBridge(state, false))
            assertTrue(canReleaseBridge(state, true))
        }
        assertTrue(canReleaseBridge(DkBleManager.State.SESSION_READY, false))
    }

    @Test fun homeAndWatchKeepOnlyLowPowerDiscovery() {
        for (home in listOf(false, true)) for (borrowed in listOf(false, true)) {
            val requested = if (home || borrowed) PresencePolicy.BACKGROUND else PresencePolicy.WALK
            assertEquals(requested, presencePolicy(true, true, true, home, borrowed))
            assertEquals(PresencePolicy.OFF, presencePolicy(false, true, true, home, borrowed))
            assertEquals(PresencePolicy.OFF, presencePolicy(true, false, true, home, borrowed))
            assertEquals(PresencePolicy.OFF, presencePolicy(true, true, false, home, borrowed))
        }
    }

    @Test fun idleOrUnavailableRadioDoesNotHoldTheCpuForReconnect() {
        fun needs(motion: Motion = Motion.MOVING, bluetooth: Boolean = true, key: Boolean = true,
                  borrowed: Boolean = false, offload: Boolean = true, nearby: Boolean = true) =
            needsReconnectWake(false, motion, bluetooth, key, borrowed, offload, nearby)

        assertFalse(needs(Motion.STILL))
        assertFalse(needs(Motion.UNKNOWN))
        assertFalse(needs(bluetooth = false, offload = false))
        assertFalse(needs(key = false))
        assertFalse(needs(borrowed = true))
        assertFalse(needs(nearby = false))
        assertTrue(needs())
        assertTrue(needs(offload = false, nearby = false))
    }

    @Test fun aPendingWalkAwayLockStillGetsCpuWhenTheRadioDrops() {
        assertTrue(needsReconnectWake(true, Motion.STILL, bluetooth = false, hasKey = true,
            borrowed = false, offload = true, inRange = false))
    }
}
