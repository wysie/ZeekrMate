package com.openzeekr.app.net.model

data class InboxCursor(val page: Int, val categories: Map<String, List<String>>)
data class InboxPage(val messages: List<InboxMessage>, val next: InboxCursor?)

/** Publish a page only after all its category requests succeed. A retry reads the same cursor. */
internal suspend fun readInboxPage(
    cursor: InboxCursor,
    pageSize: Int,
    fetch: suspend (String) -> List<InboxMessage>,
): InboxPage {
    val rows = mutableListOf<InboxMessage>()
    val more = mutableMapOf<String, List<String>>()
    for ((category, hints) in cursor.categories) {
        val page = fetch(category)
        if (page.size >= pageSize) more[category] = hints
        rows += page.map { it.copy(category = it.category ?: category, categoryHints = (it.categoryHints + hints).distinct()) }
    }
    return InboxPage(mergeInboxMessages(emptyList(), rows), more.takeIf { it.isNotEmpty() }?.let { InboxCursor(cursor.page + 1, it) })
}

fun mergeInboxMessages(existing: List<InboxMessage>, incoming: List<InboxMessage>): List<InboxMessage> =
    (existing + incoming).distinctBy { it.id ?: "${it.title}:${it.timeMs}:${it.body}" }.sortedByDescending { it.timeMs }
