package com.openzeekr.app.ble

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionActivityTest {
    @Test fun listenersWaitForNewActivityAndCanShareOneUpdate() = runBlocking {
        val session = SessionActivity()
        session.received()
        val first = async(start = CoroutineStart.UNDISPATCHED) { session.awaitNext(5_000) }
        val second = async(start = CoroutineStart.UNDISPATCHED) { session.awaitNext(5_000) }
        assertFalse(first.isCompleted)
        assertFalse(second.isCompleted)
        session.received()
        assertTrue(first.await())
        assertTrue(second.await())
    }

    @Test fun closingALinkCannotConfirmEitherAnOldOrANewCheck() = runBlocking {
        val old = SessionActivity()
        val waiter = async(start = CoroutineStart.UNDISPATCHED) { old.awaitNext(5_000) }
        old.close()
        old.received()
        SessionActivity().received()
        assertFalse(waiter.await())
        assertFalse(old.awaitNext(5_000))
    }

    @Test fun quietCarLeavesTheCheckUnconfirmed() = runBlocking {
        assertFalse(SessionActivity().awaitNext(5))
    }
}
