package com.openzeekr.app.ble

import com.openzeekr.app.ble.DkBleManager.PresenceMode
import com.openzeekr.app.ble.DkBleManager.State
import com.openzeekr.app.ble.MotionMonitor.Motion
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class KeyReconnectTest {
    @Test fun noConnectionAttemptWhileConnectedOrWaitingForPresence() {
        for (state in State.values().filterNot { it == State.ERROR || it == State.IDLE }) {
            assertFalse(needsKeyConnection(state, false, true, Motion.MOVING, true))
            assertFalse(needsKeyConnection(state, true, true, Motion.MOVING, true))
        }
        for (state in listOf(State.IDLE, State.ERROR)) {
            assertFalse(needsKeyConnection(state, true, false, Motion.STILL, true))
            assertFalse(needsKeyConnection(state, true, false, Motion.MOVING, false))
            assertTrue(needsKeyConnection(state, true, false, Motion.MOVING, true))
            assertTrue(needsKeyConnection(state, true, true, Motion.UNKNOWN, false))
            assertTrue(needsKeyConnection(state, false, false, Motion.STILL, false))
        }
    }

    @Test fun watchCanReturnTheLinkImmediatelyAndAnAbandonedLoanExpires() = runTest {
        val borrowed = MutableStateFlow(true)
        val link = MutableStateFlow(State.IDLE)
        val loan = launch { borrowed.awaitWatchReturn(link, 45_000) }
        advanceTimeBy(50)
        borrowed.value = false
        runCurrent()
        assertTrue(loan.isCompleted)
        borrowed.value = true
        val abandoned = launch { borrowed.awaitWatchReturn(link, 45_000) }
        advanceTimeBy(44_999)
        assertTrue(abandoned.isActive)
        advanceTimeBy(1)
        runCurrent()
        assertTrue(abandoned.isCompleted)
    }

    @Test fun newPhoneConnectionDuringWatchLoanWakesTheArbiter() = runTest {
        val borrowed = MutableStateFlow(true)
        val link = MutableStateFlow(State.IDLE)
        val loan = launch { borrowed.awaitWatchReturn(link, 45_000) }
        runCurrent()
        link.value = State.CONNECTING
        runCurrent()
        assertTrue(loan.isCompleted)
    }

    @Test fun quietSessionWaitsForAnEventAndWakesImmediately() = runTest {
        val policy = MutableStateFlow(false)
        val needed = MutableStateFlow(false)
        val watcher = launch { policy.awaitKeyWork(needed, 0) }
        advanceTimeBy(3_600_000)
        assertTrue(watcher.isActive)
        needed.value = true
        runCurrent()
        assertTrue(watcher.isCompleted)
    }

    @Test fun droppedScanWakesAnIdleServiceButAnIntentionallyStoppedScanDoesNot() = runTest {
        val policy = MutableStateFlow(false)
        val desired = MutableStateFlow<PresenceMode?>(PresenceMode.BACKGROUND)
        val registered = MutableStateFlow(desired.value)
        val watcher = launch { policy.awaitKeyWork(missingPresenceScan(desired, registered), 0) }
        runCurrent()
        desired.value = null
        runCurrent()
        registered.value = null
        advanceTimeBy(60_000)
        assertTrue(watcher.isActive)
        desired.value = PresenceMode.WALKING
        runCurrent()
        assertTrue(watcher.isCompleted)
    }

    @Test fun scannerDropAtHomeRearmsWithoutReleasingTheHomePause() = runTest {
        val leaveHome = MutableStateFlow(false)
        val desired = MutableStateFlow<PresenceMode?>(PresenceMode.BACKGROUND)
        val registered = MutableStateFlow(desired.value)
        var checks = 0
        val waiting = launch {
            leaveHome.awaitParkedKeyChange(8_000, missingPresenceScan(desired, registered)) {
                ++checks
                registered.value = desired.value
                true
            }
        }
        runCurrent()
        registered.value = null
        advanceTimeBy(7_999)
        assertEquals(1, checks)
        advanceTimeBy(3_600_000)
        assertEquals(2, checks)
        assertEquals(PresenceMode.BACKGROUND, registered.value)
        assertTrue(waiting.isActive)
        leaveHome.value = true
        runCurrent()
        assertTrue(waiting.isCompleted)
    }

    @Test fun retryOnlyIfStillNeededAfterBackoff() = runTest {
        val policy = MutableStateFlow(false)
        val needed = MutableStateFlow(true)
        val watcher = launch { policy.awaitKeyWork(needed, 8_000) }
        advanceTimeBy(7_999)
        assertTrue(watcher.isActive)
        needed.value = false
        advanceTimeBy(60_000)
        assertTrue(watcher.isActive)
        needed.value = true
        runCurrent()
        assertTrue(watcher.isCompleted)
    }

    @Test fun persistentFailureRetriesAtEightSecondsAndHomeOrWatchCanInterrupt() = runTest {
        val policy = MutableStateFlow(false)
        val needed = MutableStateFlow(true)
        val first = launch { policy.awaitKeyWork(needed, 8_000) }
        advanceTimeBy(8_000)
        runCurrent()
        assertTrue(first.isCompleted)
        val next = launch { policy.awaitKeyWork(needed, 8_000) }
        advanceTimeBy(1)
        policy.value = true
        runCurrent()
        assertTrue(next.isCompleted)
    }
}
