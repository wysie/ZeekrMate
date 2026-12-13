package com.openzeekr.app.net.model

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonElement

/**
 * One in-memory history per account/vehicle polling session. The foreground inbox always reads
 * its full pages. Missing previews for non-empty feeds are common with grouped categories.
 */
internal class InboxPoll {
    private data class Marker(val latestId: String?, val latestTime: Long?, val unread: Int?) {
        fun confirmedBy(rows: List<InboxMessage>): Boolean {
            if (latestId == null) return unread == 0 && rows.none { !it.read }
            return rows.any { it.id == latestId && it.timeMs != null && (latestTime == null || it.timeMs == latestTime) }
        }
    }
    private data class Verified(val marker: Marker, val checkedAt: Long)
    private val verified = mutableMapOf<String, Verified>()

    suspend fun read(
        home: JsonElement,
        now: Long,
        pageSize: Int,
        fetch: suspend (String) -> List<InboxMessage>,
    ): InboxPage {
        val categories = Inbox.homeCategories(home)
        verified.keys.retainAll(categories.keys)
        if (categories.isEmpty()) return InboxPage(Inbox.parseHome(home), null)

        val previews = Inbox.parseHome(home).groupBy { it.category }
        val counts = Inbox.readSummary(home).counts
        val markers = mutableMapOf<String, Marker>()
        val needed = categories.filterKeys { feed ->
            val preview = previews[feed]?.singleOrNull()
            val count = counts[feed]
            // A stable positive count alone can hide a new alert and a read acknowledgement.
            if (preview?.id.isNullOrBlank() && count != 0) return@filterKeys true
            val marker = Marker(preview?.id, preview?.timeMs, count)
            markers[feed] = marker
            val last = verified[feed]
            last == null || last.marker != marker || now - last.checkedAt !in 0L until RECHECK_MS
        }

        val failed = mutableSetOf<String>()
        val page = readInboxPage(InboxCursor(1, needed), pageSize) { feed ->
            verified.remove(feed)
            try {
                val rows = fetch(feed)
                val marker = markers[feed]
                // The summary can update before the list does. Retry until that preview is present.
                if (marker != null && marker.confirmedBy(rows)) {
                    verified[feed] = Verified(marker, now)
                }
                rows
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed += feed
                emptyList()
            }
        }
        // A failed or skipped feed must never seed or advance its notification watermark.
        return page.copy(next = null, feeds = page.feeds - failed)
    }

    private companion object {
        const val RECHECK_MS = 30 * 60_000L
    }
}
