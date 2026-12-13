package com.openzeekr.app.util

import com.openzeekr.app.net.model.InboxMessage
import com.openzeekr.app.util.CarNotifier.Source
import com.openzeekr.app.util.CarNotifier.timeKey
import org.junit.Assert.*
import org.junit.Test

class CarAlertReceiptTest {
    private val inbox = InboxMessage("original-id", "Alert", "Private text", null, null, null, 1L, false)
    private val push = inbox.copy(id = "transport-id", redirectUrl = "zeekr://inbox?msgId=original-id")

    @Test fun inboxCopyDoesNotOverwriteTheEarlierPush() {
        val first = requireNotNull(CarNotifier.receipt("one", Source.PUSH, push, ""))
        assertEquals(Source.PUSH.timeKey("one"), first.timeKey)
        assertFalse(first.history.contains("original-id"))
        assertFalse(first.history.contains("Private text"))
        assertNull(CarNotifier.receipt("one", Source.INBOX, inbox, first.history))
    }

    @Test fun latePushDoesNotTakeCreditForAnInboxAlert() {
        val first = requireNotNull(CarNotifier.receipt("one", Source.INBOX, inbox, ""))
        assertEquals(Source.INBOX.timeKey("one"), first.timeKey)
        assertNotEquals(Source.PUSH.timeKey("one"), first.timeKey)
        assertNull(CarNotifier.receipt("one", Source.PUSH, push, first.history))
        val other = requireNotNull(CarNotifier.receipt("two", Source.INBOX, inbox, ""))
        assertNotEquals(first.timeKey, other.timeKey)
        assertNotEquals(first.notificationId, other.notificationId)
    }
}
