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

    @Test fun walkAwayReclaimsReleasedCarStatusClaimButNeverAfterUnlock() {
        var now = 1_000L
        val gate = SentryArmGate(clock = { now }, cooldownMs = 60_000L)

        // car-status claims first, walk-away attaches, car-status fails closed and releases.
        val statusGen = gate.tryClaim("VIN_A", notifyWalkAway = false)!!
        val attached = gate.attachWalkAwayNotifyGen("VIN_A")
        assertEquals(statusGen, attached)
        assertTrue(gate.shouldNotifyWalkAway("VIN_A", statusGen))
        gate.release("VIN_A", statusGen)

        val retryGen = gate.tryReclaimAfterRelease("VIN_A", attached!!, notifyWalkAway = true)
        assertNotNull(retryGen)
        assertTrue(gate.isCurrent("VIN_A", retryGen!!))
        assertTrue(gate.shouldNotifyWalkAway("VIN_A", retryGen))

        // If the car unlocked while car-status was in flight, reclaim must fail.
        gate.onUnlocked("VIN_A")
        val statusGen2 = gate.tryClaim("VIN_A", notifyWalkAway = false)!!
        val attached2 = gate.attachWalkAwayNotifyGen("VIN_A")!!
        gate.onUnlocked("VIN_A")
        assertNull(gate.tryReclaimAfterRelease("VIN_A", attached2, notifyWalkAway = true))
    }

    @Test fun driveAwaySpeedLockIsDetectedAsInUse() {
        val driving = com.openzeekr.app.net.model.VehicleStatusBean(
            basicVehicleStatus = com.openzeekr.app.net.model.BasicVehicleStatusVo(
                speed = 34,
                engineStatus = "engine-running",
            ),
            additionalVehicleStatus = com.openzeekr.app.net.model.AdditionalStatusVo(
                drivingSafetyStatus = com.openzeekr.app.net.model.DrivingSafetyStatusVo(
                    centralLockingStatus = "1",
                    electricParkBrakeStatus = "0",
                ),
            ),
        )
        assertTrue(driving.isVehicleInUseForLock())

        val parkedWithBogusSpeed = com.openzeekr.app.net.model.VehicleStatusBean(
            basicVehicleStatus = com.openzeekr.app.net.model.BasicVehicleStatusVo(
                speed = 12,
                engineStatus = "engine-off",
            ),
            additionalVehicleStatus = com.openzeekr.app.net.model.AdditionalStatusVo(
                drivingSafetyStatus = com.openzeekr.app.net.model.DrivingSafetyStatusVo(
                    centralLockingStatus = "1",
                    electricParkBrakeStatus = "1",
                ),
            ),
        )
        assertFalse(parkedWithBogusSpeed.isVehicleInUseForLock())
    }
}
