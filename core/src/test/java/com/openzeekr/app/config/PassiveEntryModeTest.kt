package com.openzeekr.app.config

import com.openzeekr.app.ble.PassiveKeyTarget
import com.openzeekr.app.ble.PassiveSettings
import com.openzeekr.app.ble.confirmCarControl
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PassiveEntryModeTest {
    private val phone = SecretsConfig(
        userId = "user", accountUuid = "account", accessToken = "test", vin = "car",
        proximityEnabled = true, presenceOffloadEnabled = true,
    )
    private val key = PassiveKeyTarget("user", "account", phone.baseUrl, "car", "device", "key")
    private val both = PassiveSettings(true, true)

    @Test fun previousInstallsKeepTheirModeAndDirectionPreferences() {
        fun legacy(json: String) = Json.decodeFromString(SecretsConfig.serializer(), json)
        val manual = legacy("{}")
        assertEquals(PassiveEntryMode.MANUAL, manual.passiveEntryMode)
        assertFalse(manual.isAutoProximityEnabled)
        val old = legacy("""{"proximityEnabled":true,"autoUnlockOnApproach":false}""")
        assertEquals(PassiveEntryMode.PHONE, old.passiveEntryMode)
        assertFalse(old.phoneUnlockEnabled)
        assertTrue(old.phoneLockEnabled)
        assertFalse(old.copy(autoLockOnWalkAway = false).isAutoProximityEnabled)
    }

    @Test fun carReconnectsWithoutEitherPhoneCommandEvenAfterRestart() {
        val car = phone.confirmCarControl(key, key, both)
        val saved = Json.encodeToString(SecretsConfig.serializer(), car)
        val restored = Json.decodeFromString(SecretsConfig.serializer(), saved)
        for (config in listOf(car, restored, restored.copy(proximityEnabled = true))) {
            assertEquals(PassiveEntryMode.CAR, config.passiveEntryMode)
            assertTrue(config.isAutoProximityEnabled)
            assertTrue(config.canConnectFromPresence(watchHasLink = false))
            assertFalse(config.canConnectFromPresence(watchHasLink = true))
            assertFalse(config.phoneProximityEnabled)
            assertFalse(config.phoneUnlockEnabled)
            assertFalse(config.phoneLockEnabled)
        }
        assertFalse(car.proximityEnabled)
        assertNull(car.withoutAccountCredentials().carPassiveKey)
        assertNull(car.signedOut().carPassiveKey)
    }

    @Test fun togglingModesPreservesCustomDistancesAndDirectionChoices() {
        val original = phone.copy(autoUnlockOnApproach = false, lockSensitivity = "far", calibNearRssi = -51)
        val car = original.confirmCarControl(key, key, both)
        val manual = car.withPhoneControl(false)
        assertEquals(PassiveEntryMode.MANUAL, manual.passiveEntryMode)
        assertFalse(manual.canConnectFromPresence(false))
        assertFalse(manual.phoneProximityEnabled)
        assertEquals(original, manual.withPhoneControl(true))
        val noActions = original.copy(autoLockOnWalkAway = false)
        assertTrue(noActions.confirmCarControl(key, key, both).isAutoProximityEnabled)
    }

    @Test fun activationRequiresBothFlagsAndTheSameAuthenticatedKey() {
        for (approach in listOf(true, false, null)) for (walkAway in listOf(true, false, null)) {
            if (approach == true && walkAway == true) continue
            assertSame(phone, phone.confirmCarControl(key, key, PassiveSettings(approach, walkAway)))
        }
        for (other in listOf(null, key.copy(vin = "b"), key.copy(deviceId = "other"),
            key.copy(cloudKeyId = "new"), key.copy(userId = "other"), key.copy(baseUrl = "other"),
            key.copy(accountUuid = "other"))) {
            assertSame(phone, phone.confirmCarControl(key, other, both))
        }
        val loggedOut = phone.copy(accessToken = "")
        assertSame(loggedOut, loggedOut.confirmCarControl(key, key, both))
    }

    @Test fun switchedVehicleOrAccountNeverInheritsControl() {
        val car = phone.confirmCarControl(key, key, both)
        for (changed in listOf(car.copy(userId = "other"), car.copy(vin = "other"),
            car.copy(baseUrl = "other"), car.copy(accountUuid = "other"), car.signedOut())) {
            assertEquals(PassiveEntryMode.MANUAL, changed.passiveEntryMode)
            assertFalse(changed.isAutoProximityEnabled)
            assertFalse(changed.phoneProximityEnabled)
        }
    }
}
