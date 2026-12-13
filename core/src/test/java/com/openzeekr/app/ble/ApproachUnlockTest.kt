package com.openzeekr.app.ble

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class ApproachUnlockTest {
    @Test fun retryNeedsNewNearReadingAndDepartureWinsEvenWhileDisconnected() = runBlocking {
        for (departed in listOf(false, true)) {
            val unlock = ApproachUnlock()
            val result = CompletableDeferred<Boolean>()
            unlock.start(this) { result.complete(unlock.awaitReturnSignal(1_000)) }
            yield()
            unlock.observeSignal(true, false, ready = false)
            yield()
            assertFalse(result.isCompleted)
            if (departed) unlock.observeSignal(false, true, ready = false)
            unlock.observeSignal(true, false, ready = true)
            assertEquals(!departed, result.await())
        }
    }

    @Test fun weakSampleDoesNotDiscardReceiptOrRepeatUnlock() = runBlocking {
        val command = ApproachUnlock()
        val arrival = ApproachArrival()
        val receipt = CompletableDeferred<Unit>()
        var writes = 0
        val vin = "fixture-car"
        command.start(this) {
            writes++
            receipt.await()
            arrival.onUnlockConfirmed(vin, 100L)
        }
        yield()
        command.leaveRange()
        assertFalse(command.wanted)
        command.start(this) { writes++ }
        receipt.complete(Unit)
        yield()
        assertEquals(1, writes)
        assertEquals(vin, arrival.unlockedVin)
        assertFalse(command.active)

        arrival.onDeparture()
        assertFalse(arrival.sample(10_000, true, false, true, false))
        assertTrue(arrival.sample(11_000, true, false, true, false))
        command.start(this) { writes++ }
        yield()
        assertEquals(2, writes)
    }

    @Test fun leavingTheCarOrEnteringAnExclusionZoneCanCancelAnOutstandingCheck() = runBlocking {
        val command = ApproachUnlock()
        val receipt = CompletableDeferred<Unit>()
        var confirmed = false
        command.start(this) { receipt.await(); confirmed = true }
        yield()
        command.cancel()
        receipt.complete(Unit)
        yield()
        assertFalse(confirmed)
        assertFalse(command.active)
    }
}
