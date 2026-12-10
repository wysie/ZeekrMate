package com.openzeekr.app.wear

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class WearControlsTest {
    @Test fun relayRemainsBoundToTheVehicleAndAccountFromTheSnapshot() {
        val snapshot = WearVehicleSnapshot(vehicle = WearVehicleId("account-A", "car-A"), tempUnit = "f")
        val displayed = WearVehicleSnapshot.decode(snapshot.encode())
        assertEquals("f", displayed.tempUnit)
        val request = WearControlRequest("one", requireNotNull(displayed.vehicle), WearControl.CLIMATE_ON, "20")
        val received = Json.decodeFromString<WearControlRequest>(Json.encodeToString(request))
        assertTrue(received.targets("account-A", "car-A"))
        assertFalse(received.targets("account-A", "car-B"))
        assertFalse(received.targets("account-B", "car-A"))
        assertNull(WearVehicleSnapshot.decode("""{"cloudOnline":true}""").vehicle)
    }

    @Test fun timedOutOrWrongNodeReplyCannotCompleteTheNextCommand() = runBlocking {
        val replies = WearControlReplies()
        assertNull(replies.await("phone", "old", 1) {})
        val next = async(start = CoroutineStart.UNDISPATCHED) { replies.await("phone", "new", 2_000) {} }
        replies.receive("phone", WearControlReply("old", "Old response"))
        replies.receive("other-phone", WearControlReply("new", "Wrong phone"))
        assertFalse(next.isCompleted)
        replies.receive("phone", WearControlReply("new", "Climate turned on"))
        assertEquals("Climate turned on", next.await())
    }

    @Test fun replyMayArriveDuringSend() = runBlocking {
        val replies = WearControlReplies()
        assertEquals("Done", replies.await("phone", "current", 1_000) {
            replies.receive("phone", WearControlReply("current", "Done"))
        })
    }
}
