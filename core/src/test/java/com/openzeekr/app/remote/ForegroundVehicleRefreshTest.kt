package com.openzeekr.app.remote

import com.openzeekr.app.net.model.BasicVehicleStatusVo
import com.openzeekr.app.net.model.VehicleStatusBean
import com.openzeekr.app.net.model.SwitchEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ForegroundVehicleRefreshTest {
    @Test fun eventsDuringRequestsWakeSubscribedReadersAndCoalesce() = runBlocking {
        val refresh = ForegroundVehicleRefresh()
        val calls = Channel<Int>(Channel.UNLIMITED)
        val finishRead = CompletableDeferred<Unit>()
        val jobs = (1..2).map { id ->
            launch {
                refresh.observe(VehicleReading.STATUS) {
                    calls.send(id)
                    finishRead.await()
                }
            }
        }
        try {
            withTimeout(8_000L) {
                assertEquals(setOf(1, 2), setOf(calls.receive(), calls.receive()))
                refresh.request(VehicleReading.SECURITY)
                repeat(5) { refresh.request(VehicleReading.STATUS) }
                finishRead.complete(Unit)
                assertEquals(setOf(1, 2), setOf(calls.receive(), calls.receive()))
            }
        } finally {
            jobs.forEach { it.cancelAndJoin() }
        }
        refresh.requestAll()
        check(calls.tryReceive().isFailure)
    }

    @Test fun idleOrUnrelatedEventsDoNotReread() = runBlocking {
        val refresh = ForegroundVehicleRefresh()
        val calls = Channel<Unit>(Channel.UNLIMITED)
        val reader = launch { refresh.observe(VehicleReading.STATUS) { calls.send(Unit) } }
        try {
            withTimeout(3_000L) { calls.receive() }
            refresh.request(VehicleReading.FRIDGE)
            assertEquals(null, withTimeoutOrNull(1_250L) { calls.receive() })
            refresh.requestAll()
            withTimeout(3_000L) { calls.receive() }
        } finally { reader.cancelAndJoin() }
    }

    @Test fun onlyRemoteControlPushesForTheSelectedCarTriggerRelevantReads() {
        val link = "zeekr-overseas://deliverRemoteControlPush?data=example"
        val sentry = SwitchEvent(vins = setOf("car"), reportCodes = setOf("RSM_1_1"))
        assertEquals(setOf(VehicleReading.SECURITY), remotePushReadings(link, sentry, "car"))
        assertEquals(setOf(VehicleReading.FRIDGE), remotePushReadings(link, sentry.copy(names = setOf("Fridge"), reportCodes = emptySet()), "car"))
        assertEquals(setOf(VehicleReading.STATUS, VehicleReading.CHARGE_LIMIT), remotePushReadings(link, sentry.copy(reportCodes = setOf("RCS_1_1_1")), "car"))
        assertEquals(setOf(VehicleReading.STATUS), remotePushReadings(link, SwitchEvent(vins = setOf("car")), "car"))
        assertEquals(emptySet<VehicleReading>(), remotePushReadings(link, sentry, "other"))
        assertEquals(emptySet<VehicleReading>(), remotePushReadings(link, sentry.copy(vins = setOf("car", "other")), "car"))
        assertEquals(emptySet<VehicleReading>(), remotePushReadings("zeekr-overseas://news?redirect=deliverRemoteControlPush", sentry, "car"))
    }

    @Test fun heartbeatSignalsOncePerNewReportAndSelection() {
        val hints = VehicleReportHints()
        assertEquals(false, hints.hasNewReport("a", 100, null))
        assertEquals(false, hints.hasNewReport("a", 100, 90))
        assertEquals(true, hints.hasNewReport("a", 110, 100))
        assertEquals(false, hints.hasNewReport("a", 110, 100))
        assertEquals(false, hints.hasNewReport("a", 108, 100))
        assertEquals(false, hints.hasNewReport("a", null, 100))
        assertEquals(false, hints.hasNewReport("a", 114, 114))
        assertEquals(true, hints.hasNewReport("b", 75, 70))
    }

    @Test fun olderCloudResponseCannotMoveDashboardBackwards() {
        val now = 1_800_000_000_000L
        val recent = VehicleStatusBean(basicVehicleStatus = BasicVehicleStatusVo(speed = 12), updateTime = now)
        val older = recent.copy(basicVehicleStatus = BasicVehicleStatusVo(speed = 0), updateTime = now - 60_000)
        assertSame(recent, newestVehicleReport(recent, older, now))
        assertSame(recent, newestVehicleReport(older, recent, now))
        val corrected = older.copy(updateTime = now)
        assertSame(corrected, newestVehicleReport(recent, corrected, now))
        val legacy = older.copy(updateTime = null)
        assertSame(legacy, newestVehicleReport(recent, legacy, now))
        assertSame(recent, newestVehicleReport(older.copy(updateTime = Long.MAX_VALUE), recent, now))
    }
}
