package com.openzeekr.app.net.model

import org.junit.Assert.assertEquals
import org.junit.Test

class TrunkReadingTest {
    private fun status(open: String?, lock: String?) =
        DrivingSafetyStatusVo(trunkOpenStatus = open, trunkLockStatus = lock).trunkReading().status

    @Test fun latchCanChangeWhileTailgateStaysDown() {
        assertEquals(TrunkStatus.LOCKED, status("0", "1"))
        assertEquals(TrunkStatus.UNLOCKED, status("0", "0"))
    }

    @Test fun raisedTailgateIsVisibleRegardlessOfLatch() {
        for (lock in listOf("0", "1", null)) assertEquals(TrunkStatus.OPEN, status("1", lock))
    }

    @Test fun missingOrUnrecognisedFlagsDoNotImplyLockedOrOpen() {
        assertEquals(TrunkStatus.CLOSED, status("0", null))
        assertEquals(TrunkStatus.CLOSED, status("0", "255"))
        assertEquals(TrunkStatus.UNLOCKED, status(null, "0"))
        assertEquals(TrunkStatus.UNKNOWN, status("255", null))
        assertEquals(TrunkStatus.UNKNOWN, status(null, null))
    }
}
