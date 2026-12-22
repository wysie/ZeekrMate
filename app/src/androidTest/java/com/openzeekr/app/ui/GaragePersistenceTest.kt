package com.openzeekr.app.ui

import android.content.Context
import android.content.SharedPreferences
import androidx.test.platform.app.InstrumentationRegistry
import com.openzeekr.app.config.ConfigStore
import com.openzeekr.app.config.PassiveEntryMode
import com.openzeekr.app.config.VehicleRef
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GaragePersistenceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "garage-test-" + UUID.randomUUID()
    private val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)

    // Open the real persistence code on test-only preferences, independently of the app singleton.
    private fun reopen(): ConfigStore = ConfigStore::class.java.getDeclaredConstructor(SharedPreferences::class.java)
        .apply { isAccessible = true }.newInstance(prefs)

    @After fun cleanUp() { context.deleteSharedPreferences(name) }

    @Test fun carControlIsLocalAndDoesNotReturnAfterSwitchingAwayAndBack() {
        val initial = reopen()
        initial.update { it.copy(vin = "first", vehicles = listOf(VehicleRef("first"), VehicleRef("second")),
            userId = "sample", accountUuid = "sample-id", accessToken = "test", proximityEnabled = false) }
        // Seed a previously confirmed binding without a Bluetooth device.
        val config = org.json.JSONObject(prefs.getString("config_json", null)!!)
        config.put("carPassiveKey", org.json.JSONObject().apply {
            put("userId", "sample")
            put("accountUuid", "sample-id")
            put("baseUrl", initial.current().baseUrl)
            put("vin", "first")
            put("deviceId", "test-phone")
            put("cloudKeyId", "test-key-identity")
        })
        prefs.edit().putString("config_json", config.toString()).apply()
        val store = reopen()
        assertEquals(PassiveEntryMode.CAR, store.current().passiveEntryMode)
        assertTrue(!store.exportJson(includeAccountCredentials = true).contains("test-key-identity"))
        store.setActiveVehicle("second")
        assertEquals(PassiveEntryMode.MANUAL, reopen().current().passiveEntryMode)
        store.setActiveVehicle("first")
        assertEquals(PassiveEntryMode.MANUAL, reopen().current().passiveEntryMode)
    }

    @Test fun overseasConfigurationSurvivesReopeningAndFillsOnlyMissingDefaults() {
        val store = reopen()
        store.update { it.copy(countryCode = "SG", baseUrl = "https://unit.invalid/",
            overseasAccessKey = "custom-access", overseasSecretKey = "custom-secret",
            hmacAccessKey = "custom-hmac", vinKey = "") }
        val saved = reopen().current()
        assertEquals("SG", saved.countryCode)
        assertEquals("https://unit.invalid/", saved.baseUrl)
        assertEquals("custom-access", saved.overseasAccessKey)
        assertEquals("custom-secret", saved.overseasSecretKey)
        assertEquals("custom-hmac", saved.hmacAccessKey)
        assertTrue(saved.vinKey == com.openzeekr.app.config.SecretsConfig.fromBuildDefaults().vinKey)
    }

    @Test fun digitalKeyLookupUsesNewRegionWithoutAProcessRestart() = kotlinx.coroutines.runBlocking {
        val store = reopen()
        val hosts = mutableListOf<String>()
        val transport = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            hosts += chain.request().url.host
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(200).message("fixture")
                .body("""{"code":"000000","data":{"phonePassword":"fixture"}}""".toResponseBody())
                .build()
        }.build()
        val provisioning = com.openzeekr.app.ble.DkProvisioning(store,
            com.openzeekr.app.ble.DkIdentity.get(context), com.openzeekr.app.ble.DkBleManager.get(context), transport)
        for (host in listOf("one.invalid", "two.invalid")) {
            store.update { it.copy(baseUrl = "https://$host/") }
            assertEquals("fixture", provisioning.fetchCccPairingCode().getOrThrow())
        }
        assertEquals(listOf("one.invalid", "two.invalid"), hosts)
    }

    @Test fun sessionImportPreservesRegionAndRejectsOtherAccounts() {
        val store = reopen()
        store.update { it.copy(email = "owner@example.invalid", regionCode = "SG",
            hmacAccessKey = "fixture", hmacSecretKey = "fixture", prodSecret = "fixture", passwordPublicKey = "fixture") }
        store.importJson("""{"azureToken":"one","xchangerToken":"two","xchangerClientId":"three"}""").getOrThrow()
        val saved = reopen().current()
        assertEquals("SG", saved.regionCode)
        assertEquals("one", saved.azureToken)
        assertEquals("two", saved.xchangerToken)
        assertEquals("three", saved.xchangerClientId)
        assertTrue(store.importJson("""{"email":"other@example.invalid","azureToken":"other"}""").isFailure)
        assertTrue(store.importJson("""{"regionCode":"EU","xchangerToken":"other"}""").isFailure)
        assertEquals(saved, reopen().current())
    }

    @Test fun expiryOfOldSessionCannotSignOutReplacementSession() {
        val store = reopen()
        store.update { it.copy(accessToken = "new-fixture", azureToken = "azure", xchangerToken = "exchange") }
        assertTrue(!store.expireSession("old-fixture"))
        assertEquals("new-fixture", store.current().accessToken)
        assertTrue(store.expireSession("new-fixture"))
        val saved = reopen().current()
        assertTrue(listOf(saved.accessToken, saved.azureToken, saved.xchangerToken).all { it.isBlank() })
    }

    @Test fun unreadableProtectedFixtureReopensEmptyAndKeepsOldFile() {
        val files = mutableSetOf<String>()
        val isolated = object : android.content.ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(key: String, mode: Int): SharedPreferences {
                files.add(key)
                return context.getSharedPreferences("$name-$key", mode)
            }
        }
        val build = ConfigStore.Companion::class.java.getDeclaredMethod("build", Context::class.java)
            .apply { isAccessible = true }
        fun open() = build.invoke(ConfigStore.Companion, isolated) as ConfigStore
        val original = "openzeekr_secure_config"
        try {
            open().update { it.copy(accessToken = "fixture-session", carNickname = "fixture-original") }
            val oldFile = isolated.getSharedPreferences(original, Context.MODE_PRIVATE)
            val entry = oldFile.all.keys.single { !it.startsWith("__androidx_security_crypto_") }
            // Damage one authenticated value in this test-only file without touching any master key.
            val bytes = android.util.Base64.decode(oldFile.getString(entry, null), android.util.Base64.DEFAULT)
            bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
            val damaged = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
            assertTrue(oldFile.edit().putString(entry, damaged).commit())
            val recovered = open()
            assertTrue(recovered.current().accessToken.isEmpty())
            assertTrue(com.openzeekr.app.config.SecurePreferences.needsNotice(isolated))
            assertTrue(damaged == oldFile.getString(entry, null))
            recovered.update { it.copy(carNickname = "fixture-new") }
            assertEquals("fixture-new", open().current().carNickname)
        } finally {
            val keys = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            files.filter { it.startsWith(original + "_") }.forEach { keys.deleteEntry(it) }
            files.forEach { context.deleteSharedPreferences("$name-$it") }
        }
    }

    @Test fun parallelEditsSurviveReload() {
        val store = reopen()
        val firstEntered = CountDownLatch(1)
        val secondFinished = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val first = pool.submit { store.update {
                firstEntered.countDown()
                secondFinished.await(500, TimeUnit.MILLISECONDS)
                it.copy(tempUnit = "f")
            } }
            assertTrue(firstEntered.await(5, TimeUnit.SECONDS))
            val second = pool.submit {
                store.update { it.copy(distanceUnit = "mi") }
                secondFinished.countDown()
            }
            first.get(5, TimeUnit.SECONDS)
            second.get(5, TimeUnit.SECONDS)
            val saved = reopen().current()
            assertEquals("f", saved.tempUnit)
            assertEquals("mi", saved.distanceUnit)
        } finally { pool.shutdownNow() }
    }

    @Test fun switchingToAnUnnamedCarDoesNotCopyPreviousNickname() {
        val store = reopen()
        store.update { it.copy(vin = "A", carNickname = "Hulk", vehicles = listOf(VehicleRef("A", "Hulk"), VehicleRef("B"))) }
        store.setActiveVehicle("B")
        assertEquals("", reopen().current().carNickname)
        store.setActiveVehicle("A")
        assertEquals("Hulk", reopen().current().carNickname)
    }

    @Test fun finalRevokedShareStaysClearedAfterReload() {
        val store = reopen()
        store.update { it.copy(accessToken = "fixture", userId = "test-user", accountUuid = "test-account",
            vin = "CAR-A", carNickname = "Shared car", vehicles = listOf(VehicleRef("CAR-A", "Shared car"))) }
        store.reconcileGarage(emptyList(), store.current())
        val saved = reopen().current()
        assertEquals("", saved.vin)
        assertEquals("", saved.carNickname)
        assertTrue(saved.vehicles.isEmpty())
    }

    @Test fun expiredIdentityCanSignOutAndNoStoredPasswordOrDamagedConfigSurvives() {
        val store = reopen()
        store.update { it.copy(userId = "owner", accessToken = "token", password = "transient") }
        assertTrue(!prefs.getString("config_json", "")!!.contains("transient"))
        val old = org.json.JSONObject(prefs.getString("config_json", null)!!).put("password", "obsolete")
        prefs.edit().putString("config_json", old.toString()).putString("unreadable_backup", "old").commit()
        val migrated = reopen()
        assertTrue(migrated.current().password.isEmpty())
        assertTrue(!prefs.getString("config_json", "")!!.contains("obsolete"))
        assertTrue(migrated.expireSession("token"))
        assertTrue(migrated.current().canSignOut)
        migrated.signOut()
        assertTrue(!reopen().current().canSignOut)
        assertTrue(!prefs.contains("unreadable_backup"))
    }
}
