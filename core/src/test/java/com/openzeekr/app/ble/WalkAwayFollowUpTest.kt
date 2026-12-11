package com.openzeekr.app.ble

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.yield
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class WalkAwayFollowUpTest {
    @Test fun disconnectSharesSenderAndVerificationAndAcceptsAReportFromBeforeTheDrop() = runBlocking {
        val followUp = WalkAwayFollowUp()
        val first = followUp.beginConnectedLock("009")
        val ack = CompletableDeferred<Unit>()
        val finishRead = CompletableDeferred<Unit>()
        val sender = launch {
            ack.await()
            first.acceptedAt = 1_000L
            first.verification = launch { finishRead.await() }
        }
        assertEquals(null, followUp.connectedLockFor("7X"))
        val pending = followUp.connectedLockFor("009")!!
        val continued = async {
            pending.awaitVerification(sender)
            val sentAt = pending.acceptedAt!!
            val reports = listOf(990L, 1_800L).iterator() // Link dropped at 2,000.
            connectedLockReadback({ true }, {
                ProximityController.LockState(true, emptyList()).takeIf { reports.next() >= sentAt }
            }, listOf(0L, 0L))
        }
        yield()
        assertFalse(continued.isCompleted)
        ack.complete(Unit)
        yield()
        assertFalse(continued.isCompleted)
        finishRead.complete(Unit)
        assertEquals(true, continued.await()?.locked)
        followUp.finishConnectedLock(pending)
        assertEquals(null, followUp.connectedLockFor("009"))
    }

    @Test fun disconnectCanRetryAFailedSendButDoesNotRepeatAnAcceptedCloudFallback() {
        val followUp = WalkAwayFollowUp()
        val lock = followUp.beginConnectedLock("009")
        assertTrue(lock.needsCloudFallbackAfterUnknown(2_000L))
        lock.acceptedAt = 1_000L // The BLE command was accepted, but the car has not confirmed.
        assertTrue(lock.needsCloudFallbackAfterUnknown(2_000L))
        lock.verifiedAt = 2_200L
        assertFalse(lock.needsCloudFallbackAfterUnknown(2_000L))
        lock.verifiedAt = null
        lock.cloudAccepted = true
        assertFalse(lock.needsCloudFallbackAfterUnknown(2_000L))
        followUp.cancel()
        assertEquals(null, followUp.connectedLockFor("009"))
    }

    @Test fun aTransientDropKeepsTheOriginalDepartureForTheNextDrop() {
        val followUp = WalkAwayFollowUp()
        val first = followUp.beginConnectedLock("009")
        assertEquals(first, followUp.connectedLockFor("009"))
        // Reconnected within the grace period. No disconnect action was taken.
        assertEquals(first, followUp.connectedLockFor("009"))
        val next = followUp.beginConnectedLock("009")
        followUp.finishConnectedLock(first)
        assertEquals(next, followUp.connectedLockFor("009"))
    }

    @Test fun unresolvedTelemetryChecksAreBoundedAndStopWhenTheCarReturns() = runBlocking {
        var reads = 0
        assertEquals(null, connectedLockReadback({ true }, { reads++; null }, listOf(0L, 0L, 0L)))
        assertEquals(3, reads)
        var away = true
        val stale = connectedLockReadback({ away }, {
            away = false
            ProximityController.LockState(true, emptyList())
        }, listOf(0L, 0L))
        assertEquals(null, stale)
    }

    @Test fun returnUnlockRetiresAnOpenDoorRetryAndAnyLateVerification() = runBlocking {
        val monitor = Job()
        val followUp = WalkAwayFollowUp()
        val departure = followUp.forDeparture(monitor)
        val watchingDoor = CompletableDeferred<Unit>()
        val doorClosed = CompletableDeferred<Unit>()
        val actions = mutableListOf<String>()
        val watch = launch(departure) {
            watchingDoor.complete(Unit)
            doorClosed.await()
            actions += "retry lock"
        }

        watchingDoor.await()
        followUp.cancel()
        actions += "return unlock"
        doorClosed.complete(Unit)
        watch.join()
        // An in-flight readback belonging to the previous departure returns after the unlock.
        launch(departure) { actions += "late lock retry" }.join()
        assertEquals(listOf("return unlock"), actions)

        val next = followUp.forDeparture(monitor)
        launch(next) { actions += "next departure" }.join()
        assertEquals(listOf("return unlock", "next departure"), actions)
        monitor.cancel()
        assertFalse(next.isActive)
    }

    @Test fun aDoorClosingOnTheSameDepartureStillAllowsTheRetry() = runBlocking {
        val monitor = Job()
        val followUp = WalkAwayFollowUp()
        val departure = followUp.forDeparture(monitor)
        val doorClosed = CompletableDeferred<Unit>()
        var retries = 0
        val watch = launch(departure) { doorClosed.await(); retries++ }
        followUp.forDeparture(monitor)
        doorClosed.complete(Unit)
        watch.join()
        assertEquals(1, retries)
        monitor.cancel()
    }
}
