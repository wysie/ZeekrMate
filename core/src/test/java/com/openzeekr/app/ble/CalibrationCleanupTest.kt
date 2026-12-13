package com.openzeekr.app.ble

import kotlinx.coroutines.*
import org.junit.Assert.assertEquals
import org.junit.Test

class CalibrationCleanupTest {
    @Test fun cancellationStillExitsAfterStopFails() = runBlocking {
        val events = mutableListOf<String>()
        val task = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally {
                finishCalibration({ true }, true, { yield(); events += "stop"; error("link") },
                    { yield(); events += "exit" }, { events += "bond" })
            }
        }
        task.cancelAndJoin()
        assertEquals(listOf("stop", "exit", "bond"), events)
    }

    @Test fun neverSendExitToReplacementSession() = runBlocking {
        var same = true
        finishCalibration({ same }, true, { same = false }, { throw AssertionError() }, { throw AssertionError() })
        Unit
    }
}
