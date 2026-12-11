package com.openzeekr.app.wear

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class WearControlsTest {
    @Test fun laterIndependentUnlockSupersedesTheWatchLockEvenWithoutAnIntermediateLockedReport() {
        val local = WatchLockReading("A", true, 1_000L)
        val before = WearVehicleSnapshot(vehicle = WearVehicleId("owner", "A"), locked = false, lockReportedAt = 990L)
        assertEquals(local, local.reconcile(before))
        assertEquals(local, local.reconcile(before.copy(lockReportedAt = 1_000L)))
        val newer = before.copy(lockReportedAt = 1_030L)
        val unlocked = local.reconcile(WearVehicleSnapshot.decode(newer.encode()))
        assertFalse(unlocked.locked)
        assertEquals(unlocked, unlocked.reconcile(before.copy(locked = true)))
        assertTrue(unlocked.reconcile(newer.copy(locked = true, lockReportedAt = 1_040L)).locked)
    }

    @Test fun missingLockStateOrVehicleTimestampAndAnotherCarsReportCannotOverwriteTheWatchLock() {
        val local = WatchLockReading("A", false, 2_000L)
        val report = WearVehicleSnapshot(vehicle = WearVehicleId("owner", "A"), locked = true, updatedAt = 3_000L)
        assertEquals(local, local.reconcile(report))
        assertEquals(local, local.reconcile(report.copy(locked = null, lockReportedAt = 3_000L)))
        assertEquals(local, local.reconcile(report.copy(vehicle = WearVehicleId("owner", "B"), lockReportedAt = 3_000L)))
    }

    @Test fun temperatureOnlySnapshotClearsRunningPowerAndKeepsCabinReading() {
        val running = WearVehicleSnapshot(cloudOnline = true, acOn = true, insideTempC = 26.0)
        assertEquals(true, WearVehicleSnapshot.decode(running.encode()).acOn)
        val partial = WearVehicleSnapshot.decode(running.copy(acOn = null, insideTempC = 27.0).encode())
        assertNull(partial.acOn)
        assertEquals(27.0, partial.insideTempC)
        assertTrue(partial.cloudOnline)
        assertEquals(false, WearVehicleSnapshot.decode(running.copy(acOn = false).encode()).acOn)
        assertNull(WearVehicleSnapshot.decode("""{"insideTempC":27}""").acOn)
    }

    @Test fun oldPhonesCanConfirmRunningButCannotConfirmOff() {
        assertNull(WearVehicleSnapshot.decode("""{"acOn":false}""").acOn)
        assertEquals(true, WearVehicleSnapshot.decode("""{"acOn":true}""").acOn)
        assertNull(WearVehicleSnapshot.decode(WearVehicleSnapshot(acOn = null).encode()).acOn)
        assertEquals(false, WearVehicleSnapshot.decode(WearVehicleSnapshot(acOn = false).encode()).acOn)
    }

    @Test fun lockRequiresDisplayedVinUnlessStandalone() {
        assertEquals("CAR-A", watchLockTargetVin(false, "CAR-A", "CAR-A"))
        assertNull(watchLockTargetVin(false, "CAR-B", "CAR-A"))
        assertNull(watchLockTargetVin(false, null, "CAR-A"))
        assertNull(watchLockTargetVin(true, "CAR-B", ""))
        assertEquals("CAR-A", watchLockTargetVin(true, null, "CAR-A"))
    }

    @Test fun snapshotTimeoutAndLateRepliesCannotCompleteAnotherRequest() = runBlocking {
        val replies = WearReplies<WearVehicleSnapshot>()
        assertNull(replies.await("phone", "expired", 1) {})
        val poll = async(start = CoroutineStart.UNDISPATCHED) { replies.await("phone", "poll", 2000) {} }
        val retry = async(start = CoroutineStart.UNDISPATCHED) { replies.await("phone", "retry", 2000) {} }
        val snapshot = WearVehicleSnapshot(acOn = true)
        assertFalse(replies.receive("phone", "expired", snapshot))
        assertFalse(replies.receive("other-phone", "retry", snapshot))
        assertTrue(replies.receive("phone", "retry", snapshot))
        assertEquals(snapshot, retry.await())
        assertFalse(poll.isCompleted)
        assertTrue(replies.receive("phone", "poll", snapshot))
        assertEquals(snapshot, poll.await())
    }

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
