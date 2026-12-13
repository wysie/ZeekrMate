package com.openzeekr.app.net.model

data class InboxCursor(val page: Int, val categories: Map<String, List<String>>)
data class InboxPage(
    val messages: List<InboxMessage>,
    val next: InboxCursor?,
    /** Polling keeps independent watermarks so a delayed category cannot lose its alerts. */
    val feeds: Map<String, List<InboxMessage>> = mapOf("home" to messages),
)

/** Publish a page only after all its category requests succeed. A retry reads the same cursor. */
internal suspend fun readInboxPage(
    cursor: InboxCursor,
    pageSize: Int,
    fetch: suspend (String) -> List<InboxMessage>,
): InboxPage {
    val feeds = mutableMapOf<String, List<InboxMessage>>()
    val more = mutableMapOf<String, List<String>>()
    for ((category, hints) in cursor.categories) {
        val page = fetch(category)
        if (page.size >= pageSize) more[category] = hints
        feeds[category] = page.map { it.copy(category = it.category ?: category, categoryHints = (it.categoryHints + hints).distinct()) }
    }
    return InboxPage(mergeInboxMessages(emptyList(), feeds.values.flatten()),
        more.takeIf { it.isNotEmpty() }?.let { InboxCursor(cursor.page + 1, it) }, feeds)
}

fun mergeInboxMessages(existing: List<InboxMessage>, incoming: List<InboxMessage>): List<InboxMessage> =
    (existing + incoming).distinctBy { it.id ?: "${it.title}:${it.timeMs}:${it.body}" }.sortedByDescending { it.timeMs }

internal fun notificationDigest(value: String): String =
    java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
        java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray()))

internal fun InboxMessage.eventKey(): String {
    val query = messageQuery(redirectUrl)
    val event = listOf("msgId", "messageId", "noticeId", "inboxId")
        .firstNotNullOfOrNull { query[it]?.takeIf(String::isNotBlank) } ?: id?.takeIf(String::isNotBlank)
    return notificationDigest(event ?: "$title:$timeMs:$body")
}

internal data class InboxWatermark(val time: Long, val ids: Set<String>) {
    companion object {
        // A new installation should not replay old messages. Use the feed's clock for
        // subsequent reads, even if the phone is ahead of the service.
        fun seed(rows: List<InboxMessage>) = InboxWatermark(0L, emptySet()).advance(rows)
    }

    fun isNew(msg: InboxMessage): Boolean {
        val at = msg.timeMs ?: return false
        return !msg.read && (at > time || at == time && msg.eventKey() !in ids)
    }

    fun advance(rows: List<InboxMessage>): InboxWatermark {
        val newest = maxOf(time, rows.maxOfOrNull { it.timeMs ?: 0L } ?: 0L)
        val keys = rows.filter { it.timeMs == newest }.map { it.eventKey() }
        return InboxWatermark(newest, if (newest == time) ids + keys else keys.toSet())
    }
}
