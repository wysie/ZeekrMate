package com.openzeekr.app.ble

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MotionWindowTest {
    @Test fun alreadyStillEndsWindowWithoutAnotherSensorEvent() = runBlocking {
        val motion = MutableStateFlow(MotionMonitor.Motion.STILL)
        assertEquals(MotionMonitor.Motion.STILL, withTimeout(2_000) { motion.awaitSustainedStillness(10) })
    }

    @Test fun movementCancelsPendingStillness() = runBlocking {
        val motion = flow {
            emit(MotionMonitor.Motion.STILL)
            emit(MotionMonitor.Motion.MOVING)
            kotlinx.coroutines.awaitCancellation()
        }
        assertNull(withTimeoutOrNull(200) { motion.awaitSustainedStillness(50) })
    }
}
