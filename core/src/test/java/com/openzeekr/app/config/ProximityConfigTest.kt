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
        assertEquals(-76, direct.copy(lockSensitivity = "veryclose").sensitivityLockRssi) // -80 + 4 = -76 (8 dB gap >= 4)
        assertEquals(-84, direct.copy(lockSensitivity = "far").sensitivityLockRssi)

        // Measured 6 dB span is preserved directly (4 dB minimum gap), while tighter lock still clamps.
        val tight = direct.copy(calibNearRssi = -68, calibFarRssi = -74)
        assertEquals(-68, tight.sensitivityUnlockRssi)
        assertEquals(-74, tight.sensitivityLockRssi)
        assertEquals(-72, tight.copy(lockSensitivity = "veryclose").sensitivityLockRssi) // -70 clamped to -68 - 4

        // Preserved across sign-out alongside calibNearRssi/calibFarRssi.
        assertTrue(direct.signedOut().calibDirectThresholds)
    }

    @Test
    fun customRssiOverridesRespectBoundsAndFourDbGapWithoutFakingCalibration() {
        val uncalibrated = SecretsConfig(proximityEnabled = true, customUnlockRssi = -68)
        assertFalse(uncalibrated.isProximityCalibrated)
        assertEquals(-68, uncalibrated.sensitivityUnlockRssi)
        assertEquals(-76, uncalibrated.sensitivityLockRssi) // default -76 already >= 4 dB below -68

        // Pushing unlock further slides lock to preserve the 4 dB hysteresis floor.
        val furtherUnlock = SecretsConfig(proximityEnabled = true, customUnlockRssi = -74)
        assertEquals(-78, furtherUnlock.sensitivityLockRssi)

        val explicitBoth = uncalibrated.copy(customLockRssi = -72)
        assertEquals(-68, explicitBoth.sensitivityUnlockRssi)
        assertEquals(-72, explicitBoth.sensitivityLockRssi)

        // Cannot tighten lock within 4 dB of unlock.
        val tooTight = uncalibrated.copy(customLockRssi = -70)
        assertEquals(-72, tooTight.sensitivityLockRssi)

        // Clamped to safe bounds.
        assertEquals(SecretsConfig.MAX_UNLOCK_RSSI, SecretsConfig(customUnlockRssi = -10).sensitivityUnlockRssi)
        assertEquals(SecretsConfig.MIN_UNLOCK_RSSI, SecretsConfig(customUnlockRssi = -120).sensitivityUnlockRssi)
        assertEquals(SecretsConfig.MIN_LOCK_RSSI, SecretsConfig(customUnlockRssi = -85, customLockRssi = -130).sensitivityLockRssi)
    }
}
