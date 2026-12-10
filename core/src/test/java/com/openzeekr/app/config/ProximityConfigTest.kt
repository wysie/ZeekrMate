package com.openzeekr.app.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProximityConfigTest {
    @Test
    fun eachAutomaticActionCanRunWithoutCalibration() {
        val config = SecretsConfig(proximityEnabled = true)

        assertFalse(config.isProximityCalibrated)
        assertTrue(config.copy(autoLockOnWalkAway = false).isAutoProximityEnabled)
        assertTrue(config.copy(autoUnlockOnApproach = false).isAutoProximityEnabled)
        assertFalse(config.copy(proximityEnabled = false).isAutoProximityEnabled)
        assertFalse(config.copy(autoUnlockOnApproach = false, autoLockOnWalkAway = false).isAutoProximityEnabled)
    }

    @Test
    fun queuedPresenceMatchRespectsCurrentSettingsAndWatchHandoff() {
        val enabled = SecretsConfig(proximityEnabled = true, presenceOffloadEnabled = true)
        assertTrue(enabled.canConnectFromPresence(watchHasLink = false))
        assertFalse(enabled.canConnectFromPresence(watchHasLink = true))
        assertFalse(enabled.copy(presenceOffloadEnabled = false).canConnectFromPresence(false))
        assertFalse(enabled.copy(proximityEnabled = false).canConnectFromPresence(false))
        assertFalse(enabled.copy(autoUnlockOnApproach = false, autoLockOnWalkAway = false).canConnectFromPresence(false))
    }

    @Test
    fun proximityUsesPresetsUntilValidCalibrationIsAvailable() {
        val config = SecretsConfig(proximityEnabled = true)
        assertEquals(-66, config.sensitivityUnlockRssi)
        assertEquals(-76, config.sensitivityLockRssi)

        val calibrated = config.copy(calibNearRssi = -45, calibFarRssi = -69)
        assertTrue(calibrated.isProximityCalibrated)
        assertTrue(calibrated.isAutoProximityEnabled)
        assertEquals(-57, calibrated.sensitivityUnlockRssi)
        assertEquals(-69, calibrated.sensitivityLockRssi)
    }
}
