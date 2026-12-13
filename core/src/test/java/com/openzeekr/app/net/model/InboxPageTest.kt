package com.openzeekr.app.net.model

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class InboxPageTest {
    private fun msg(id: Int) = InboxMessage("$id", "Message $id", null, null, null, null, id.toLong(), false)

    @Test fun initialHistoryUsesTheServerClockAndDoesNotReplay() {
        val history = listOf(msg(9), msg(10))
        val seed = InboxWatermark.seed(history)
        assertEquals(false, history.any(seed::isNew))
        assertEquals(true, seed.isNew(msg(11)))
        assertEquals(true, InboxWatermark.seed(emptyList()).isNew(msg(1)))
    }

    @Test fun recoverDelayedFeedAndKeepTiedTimestampsDistinct() {
        val alarm = InboxWatermark(10, emptySet())
        val charging = alarm.advance(listOf(msg(14)))
        assertTrue(alarm.isNew(msg(13)))
        assertFalse(charging.isNew(msg(14)))
        val tied = msg(15).copy(timeMs = 14L)
        assertTrue(charging.isNew(tied))
        val both = charging.advance(listOf(tied))
        assertFalse(both.isNew(tied))
        assertFalse(both.isNew(msg(14)))
        assertFalse(both.isNew(msg(20).copy(read = true)))
        assertEquals(msg(14).eventKey(), msg(99).copy(redirectUrl = "zeekr://inbox?msgId=14").eventKey())
    }

    @Test fun paginationMergesByIdAndOnlyContinuesFullCategories() = runBlocking {
        val first = readInboxPage(InboxCursor(1, mapOf("A" to listOf("VEHICLE"), "B" to emptyList())), 2) {
            if (it == "A") listOf(msg(4), msg(3)) else listOf(msg(2))
        }
        val cursor = requireNotNull(first.next)
        assertEquals(2, cursor.page)
        assertEquals(setOf("A"), cursor.categories.keys)
        assertEquals(listOf("VEHICLE"), first.messages.first().categoryHints)
        val second = readInboxPage(cursor, 2) { listOf(msg(3), msg(1)) }
        assertEquals(listOf("4", "3", "2", "1"), mergeInboxMessages(first.messages, second.messages).map { it.id })
        assertNull(readInboxPage(requireNotNull(second.next), 2) { emptyList() }.next)
    }

    @Test fun failedCategoryDoesNotCommitAPartialPageAndSameCursorCanRetry() = runBlocking {
        val cursor = InboxCursor(2, mapOf("A" to emptyList(), "B" to emptyList()))
        assertTrue(runCatching {
            readInboxPage(cursor, 2) { if (it == "A") listOf(msg(3)) else error("offline") }
        }.isFailure)
        val retried = readInboxPage(cursor, 2) { if (it == "A") listOf(msg(3)) else listOf(msg(1)) }
        assertEquals(listOf("3", "1"), retried.messages.map { it.id })
        assertNull(retried.next)
    }
}
