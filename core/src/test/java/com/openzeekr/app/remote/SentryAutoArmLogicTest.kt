package com.openzeekr.app.remote

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SentryAutoArmLogicTest {

    @Test fun gateDeduplicatesPerVinTracksGenerationAndProtectsNewerClaim() {
        var now = 1_000L
        val gate = SentryArmGate(clock = { now }, cooldownMs = 60_000L)

        val genA1 = gate.tryClaim("VIN_A")
        assertNotNull(genA1)
        assertTrue(gate.isCurrent("VIN_A", genA1!!))
        assertNull(gate.tryClaim("VIN_A")) // duplicate report for same lock
        assertNotNull(gate.tryClaim("VIN_B")) // independent vehicle still claims

        // Unlock bumps generation: old generation is invalidated and cannot release a newer claim.
        gate.onUnlocked("VIN_A")
        assertFalse(gate.isCurrent("VIN_A", genA1))
        val genA2 = gate.tryClaim("VIN_A")
        assertNotNull(genA2)
        gate.release("VIN_A", genA1) // stale release ignored
        assertTrue(gate.isCurrent("VIN_A", genA2!!))

        // Mark armed -> walk-away can see recent arm for confirmation notification.
        assertTrue(gate.attachWalkAwayNotify("VIN_A"))
        assertTrue(gate.shouldNotifyWalkAway("VIN_A", genA2))
        assertTrue(gate.markArmed("VIN_A", genA2))
        assertTrue(gate.wasRecentlyArmed("VIN_A"))
        assertFalse(gate.attachWalkAwayNotify("VIN_A")) // already armed, use wasRecentlyArmed path

        // Cooldown expiry opens gate again.
        now += 59_999L
        assertNull(gate.tryClaim("VIN_A"))
        now += 1L
        val genA3 = gate.tryClaim("VIN_A")
        assertNotNull(genA3)

        // Current generation can release on retryable failure.
        gate.release("VIN_A", genA3!!)
        assertNotNull(gate.tryClaim("VIN_A"))
    }

    @Test fun awaitCarReportsLockedStopsAsSoonAsLocked() = runBlocking {
        val reads = ArrayDeque(listOf(false, false, true, false))
        val slept = mutableListOf<Long>()
        val result = awaitCarReportsLocked(
            readLocked = { reads.removeFirstOrNull() },
            delaysMs = listOf(0L, 2_000L, 3_000L, 5_000L),
            sleep = { slept += it },
        )
        assertEquals(true, result)
        assertEquals(listOf(0L, 2_000L, 3_000L), slept)
    }

    @Test fun awaitCarReportsLockedReturnsFalseWhenCarStaysUnlocked() = runBlocking {
        val result = awaitCarReportsLocked(
            readLocked = { false },
            delaysMs = listOf(0L, 1_000L, 2_000L),
            sleep = {},
        )
        assertEquals(false, result)
    }

    @Test fun awaitCarReportsLockedReturnsNullWhenUnreadable() = runBlocking {
        val result = awaitCarReportsLocked(
            readLocked = { null },
            delaysMs = listOf(0L, 1_000L),
            sleep = {},
        )
        assertNull(result)
    }
}
