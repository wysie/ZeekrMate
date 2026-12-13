package com.openzeekr.app.net.model

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class InboxPollTest {
    private fun home(latest: String = "1", unread: Int = 1) = Json.parseToJsonElement(
        """[{"groupType":"VEHICLE",
            "noticeDTO":{"id":"$latest","title":"Alert","customTypeId":"alerts","createTime":100},
            "statistics":[{"typeName":"Alert","id":"alerts","unReadNum":$unread},
              {"typeName":"Log","id":"log","unReadNum":0}]}]"""
    )
    private fun row(id: String) = InboxMessage(id, "Alert", null, null, null, null, 100L, false)
    private fun sixFeeds() = Json.parseToJsonElement((1..6).joinToString(",", "[", "]") {
        """{"noticeDTO":{"id":"msg$it","customTypeId":"$it","title":"Info"}}"""
    })

    @Test fun quietHalfHourChecksEachVerifiedCategoryJustOnceAndThenRechecks() = runTest {
        val poll = InboxPoll()
        var reads = 0
        suspend fun tick(min: Long) = poll.read(sixFeeds(), min * 60_000L, 30) {
            reads++
            listOf(row("msg$it"))
        }
        assertEquals(6, tick(0).feeds.size)
        for (i in 1L..5L) assertTrue(tick(i * 5).feeds.isEmpty())
        assertEquals(6, reads)
        assertEquals(6, tick(30).feeds.size)
        assertEquals(12, reads)
    }

    @Test fun changedPreviewWithEqualTimeAndCountAndChangedCountWithSamePreviewBothFetch() = runTest {
        val poll = InboxPoll()
        poll.read(home(), 0, 30) { if (it == "log") emptyList() else listOf(row("1")) }
        val changed = poll.read(home("2"), 1, 30) { listOf(row("2"), row("1")) }
        assertEquals(setOf("alerts"), changed.feeds.keys)
        assertEquals(listOf("2", "1"), changed.messages.map { it.id })
        assertEquals(listOf("VEHICLE"), changed.messages.first().categoryHints)
        val count = poll.read(home("2", 2), 2, 30) { listOf(row("2")) }
        assertEquals(setOf("alerts"), count.feeds.keys)
    }

    @Test fun missingPreviewWithPositiveOrUnknownCountNeverSuppressesAlerts() = runTest {
        val home = Json.parseToJsonElement("""[
            {"id":"positive","typeName":"Alert","unReadNum":1},
            {"id":"missing","typeName":"Log"},
            {"id":"zero","typeName":"News","unReadNum":0}]""")
        val poll = InboxPoll()
        assertEquals(3, poll.read(home, 0, 30) { emptyList() }.feeds.size)
        assertEquals(setOf("positive", "missing"), poll.read(home, 1, 30) { emptyList() }.feeds.keys)
    }

    @Test fun failureDoesNotSeedWatermarkOrHideWorkingFeedAndLaggingFeedRetries() = runTest {
        val poll = InboxPoll()
        val partial = poll.read(home(), 0, 30) { if (it == "alerts") error("offline") else emptyList() }
        assertEquals(setOf("log"), partial.feeds.keys)
        val behind = poll.read(home(), 1, 30) { listOf(row("old")) }
        assertEquals(setOf("alerts"), behind.feeds.keys)
        val current = poll.read(home(), 2, 30) { listOf(row("1")) }
        assertEquals(listOf("1"), current.messages.map { it.id })
        assertTrue(poll.read(home(), 3, 30) { error("unchanged") }.feeds.isEmpty())
    }

    @Test fun contradictorySummaryOrDelayedTimestampCannotSuppressTheNextPoll() = runTest {
        val poll = InboxPoll()
        poll.read(home(), 0, 30) { listOf(row("1").copy(timeMs = 99L)) }
        val retried = poll.read(home(), 1, 30) { if (it == "log") emptyList() else listOf(row("1")) }
        assertEquals(setOf("alerts", "log"), retried.feeds.keys)
        assertTrue(poll.read(home(), 2, 30) { listOf(row("2")) }.feeds.isEmpty())
    }

    @Test fun missingListRetriesAndEmptyListIsValid() = runTest {
        val poll = InboxPoll()
        val partial = poll.read(home(), 0, 30) { Inbox.pollRows(Json.parseToJsonElement("{}")) }
        assertTrue(partial.feeds.isEmpty())
        val empty = poll.read(home(), 1, 30) { Inbox.pollRows(Json.parseToJsonElement("""{"records":[]}""")) }
        assertEquals(setOf("alerts", "log"), empty.feeds.keys)
        assertEquals(setOf("alerts"), poll.read(home(), 2, 30) { listOf(row("1")) }.feeds.keys)
    }

    @Test fun freshSessionAndReappearingCategoryFetchAgain() = runTest {
        val poll = InboxPoll()
        poll.read(home(), 0, 30) { listOf(row("1")) }
        assertEquals(2, InboxPoll().read(home(), 1, 30) { listOf(row("1")) }.feeds.size)
        poll.read(Json.parseToJsonElement("[]"), 2, 30) { emptyList() }
        assertEquals(2, poll.read(home(), 3, 30) { listOf(row("1")) }.feeds.size)
    }

    @Test fun cancellationsStopTheEntirePoll() = runTest {
        try {
            InboxPoll().read(home(), 0, 30) { throw CancellationException() }
            fail("cancellation swallowed")
        } catch (_: CancellationException) {
            // Expected on account change or service shutdown.
        }
    }
}
