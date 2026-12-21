package com.openzeekr.app.ui

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PendingSeatChangeTest {
    @Test fun dismissFlushesOnlyTheLastTapOnEachSeat() = runTest {
        val calls = mutableListOf<String>()
        val driver = PendingSeatChange(this)
        val passenger = PendingSeatChange(this)
        driver.submit { calls += "heat 1" }
        passenger.submit { calls += "passenger heat" }
        advanceTimeBy(300)
        driver.submit { calls += "vent 1" }
        driver.submit { calls += "vent 2" }
        advanceTimeBy(199)
        assertEquals(emptyList<String>(), calls)
        driver.flush()
        passenger.flush()
        driver.flush()
        advanceTimeBy(600)
        assertEquals(listOf("vent 2", "passenger heat"), calls)
    }

    @Test fun dismissAfterTimeoutDoesNotSendTwice() = runTest {
        var count = 0
        val seat = PendingSeatChange(this)
        seat.submit { count++ }
        advanceTimeBy(500)
        runCurrent()
        assertEquals(1, count)
        seat.flush()
        assertEquals(1, count)
    }

    @Test fun leavingVehicleCancelsTheOldSeatChange() = runTest {
        val seat = PendingSeatChange(backgroundScope)
        seat.submit { error("Sent command after switching vehicles") }
        backgroundScope.cancel()
        seat.flush()
        advanceTimeBy(600)
    }
}
