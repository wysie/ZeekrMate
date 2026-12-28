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

    @Test
    fun directPhoneCalibrationAppliesMeasuredSpotsWithFineTuningAndGap() {
        val direct = SecretsConfig(
            proximityEnabled = true,
            calibNearRssi = -68,
            calibFarRssi = -80,
            calibDirectThresholds = true,
            proximitySensitivity = "close",
            lockSensitivity = "close",
        )
        assertTrue(direct.isProximityCalibrated)
        assertEquals(-68, direct.sensitivityUnlockRssi)
        assertEquals(-80, direct.sensitivityLockRssi)

        // Fine-tuning +/- 4 dB around the measured spots.
        assertEquals(-64, direct.copy(proximitySensitivity = "veryclose").sensitivityUnlockRssi)
        assertEquals(-72, direct.copy(proximitySensitivity = "far").sensitivityUnlockRssi)
        assertEquals(-78, direct.copy(lockSensitivity = "veryclose").sensitivityLockRssi) // -76 clamped to -68 - 10
        assertEquals(-84, direct.copy(lockSensitivity = "far").sensitivityLockRssi)

        // Minimum 10 dB hysteresis gap still holds when lock spot is close to unlock spot.
        val tight = direct.copy(calibNearRssi = -68, calibFarRssi = -74)
        assertEquals(-68, tight.sensitivityUnlockRssi)
        assertEquals(-78, tight.sensitivityLockRssi)

        // Preserved across sign-out alongside calibNearRssi/calibFarRssi.
        assertTrue(direct.signedOut().calibDirectThresholds)
    }
}
