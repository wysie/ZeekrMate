package com.openzeekr.app.ble

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class WalkAwayFollowUpTest {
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
