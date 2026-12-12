package com.openzeekr.app.ble

import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProximityRecoveryTest {
    @Test
    fun bluetoothRestartRestoresListeningWhileHomeStillBlocksTheKey() = runBlocking {
        withTimeout(3_000) {
            val radioOn = MutableStateFlow(true)
            val leaveHome = MutableStateFlow(false)
            val events = Channel<String>(Channel.UNLIMITED)
            val service = launch {
                radioOn.whileBluetoothOn {
                    try {
                        leaveHome.awaitParkedKeyChange(1_000) {
                            events.trySend("listening")
                            true
                        }
                        events.send("eligible")
                    } finally {
                        events.trySend("stopped")
                    }
                }
            }
            assertEquals("listening", events.receive())
            radioOn.value = false
            assertEquals("stopped", events.receive())
            radioOn.value = true
            assertEquals("listening", events.receive())
            assertTrue(events.tryReceive().isFailure)
            leaveHome.value = true
            assertEquals("eligible", events.receive())
            service.cancelAndJoin()
        }
    }

    @Test
    fun recoveringScannerRetriesLocallyAndWaitsForHomeToClear() = runBlocking {
        withTimeout(3_000) {
            val leaveHome = MutableStateFlow(false)
            val attempts = Channel<Int>(Channel.UNLIMITED)
            var count = 0
            val wait = launch {
                leaveHome.awaitParkedKeyChange(1) {
                    attempts.trySend(++count)
                    count == 2
                }
            }
            assertEquals(1, attempts.receive())
            assertEquals(2, attempts.receive())
            assertTrue(wait.isActive)
            leaveHome.value = true
            wait.join()
            assertEquals(2, count)
        }
    }

    @Test
    fun repeatedScanFailureNeverReleasesTheHomePause() = runBlocking {
        withTimeout(3_000) {
            val leaveHome = MutableStateFlow(false)
            val thirdAttempt = Channel<Unit>(1)
            var attempts = 0
            val leaveWait = launch {
                leaveHome.awaitParkedKeyChange(1) {
                    if (++attempts == 3) thirdAttempt.trySend(Unit)
                    false
                }
            }
            thirdAttempt.receive()
            assertTrue(leaveWait.isActive)
            leaveHome.value = true
            leaveWait.join()
            assertEquals(3, attempts)
        }
    }
}
