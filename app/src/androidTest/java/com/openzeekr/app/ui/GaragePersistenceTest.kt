package com.openzeekr.app.ui

import android.content.Context
import android.content.SharedPreferences
import androidx.test.platform.app.InstrumentationRegistry
import com.openzeekr.app.config.ConfigStore
import com.openzeekr.app.config.VehicleRef
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GaragePersistenceTest {
    private val context = InstrumentationRegistry.getInstrumentation().context
    private val name = "garage-test-" + UUID.randomUUID()
    private val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)

    // Open the real persistence code on test-only preferences, independently of the app singleton.
    private fun reopen(): ConfigStore = ConfigStore::class.java.getDeclaredConstructor(SharedPreferences::class.java)
        .apply { isAccessible = true }.newInstance(prefs)

    @After fun cleanUp() { context.deleteSharedPreferences(name) }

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
}
