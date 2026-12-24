package com.openzeekr.app.remote

import com.openzeekr.app.ble.shouldSkipProximityAction
import com.openzeekr.app.config.GeoZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield

class ParkedProximityZoneTest {
    private val home = GeoZone(name = "Home", lat = 1.29, lng = 103.85, radiusMeters = 60.0)
    private val target = ParkingTarget("driver", "account", "server", "009", listOf(home))
    private val park = ParkedProximityZone().apply { select("driver/009", listOf(home)) }

    @Test fun followupHomeAfterDriving() {
        val now = System.currentTimeMillis()
        val prev = com.openzeekr.app.ble.approachReport("009", now, 20_000, speed = 35, engine = "engine-running")
        val current = com.openzeekr.app.ble.approachReport("009", now, 500, speed = null, engine = "engine-off")
        val raw = requireNotNull(current.status)
        val incoming = raw.copy(basicVehicleStatus = requireNotNull(raw.basicVehicleStatus).copy(
            position = com.openzeekr.app.net.model.PositionVo(home.lat, home.lng)))
        val selected = newestVehicleReport(prev.status, incoming, now)
        val control = ParkedProximityZone().apply { select("driver/009", listOf(home)) }
        control.recordReport(current.copy(status = incoming), "009", now, true) { _, _ -> true }
        assertTrue(control.inside.value)
        park.recordReport(current.copy(status = selected), "009", now, true) { _, _ -> true }
        assertTrue(park.inside.value)
    }

    @Test fun renamingHomeKeepsThePauseButRemovingTheKeyRuleClearsIt() {
        park.recordVehicle(5_000L, moving = false, inside = true)
        park.select("driver/009", listOf(home.copy(name = "Flat")))
        assertTrue(park.inside.value)
        park.select("driver/009", emptyList())
        assertFalse(park.inside.value)
    }

    @Test fun firstPresenceAndApproachUseTheSamePendingHomeRead() = runBlocking {
        val car = CompletableDeferred<Boolean>()
        val lookup = EncounterParkingRead(this, now = { 10L })
        var reads = 0
        val first = lookup.start(target) {
            reads++
            park.recordVehicle(1_000, moving = false, inside = car.await())
        }
        yield() // Radio authentication is still in progress.
        val approach = lookup.start(target) { error("duplicate vehicle query") }
        assertTrue(first === approach)
        car.complete(true)
        approach.join()
        assertEquals(1, reads)
        assertTrue(shouldSkipProximityAction(park.state(1_100)))
    }

    @Test fun nearEntryReusesParkingDataAndSharesAnExpiredLookup() = runBlocking {
        var now = 0L
        var reads = 0
        val lookup = EncounterParkingRead(this, now = { now })
        val first = lookup.start(target) { reads++ }
        first.join()
        now = 37_000L // The phone detected the car well before reaching the door.
        assertSame(first, lookup.start(target) { error("ordinary presence should reuse the result") })
        val reply = CompletableDeferred<Unit>()
        now = 90_001L
        val check = lookup.start(target) { reads++; reply.await() }
        assertNotSame(first, check)
        yield()
        assertSame(check, lookup.start(target) { error("duplicate Home read") })
        assertSame(check, lookup.start(target) { error("duplicate approach read") })
        reply.complete(Unit)
        check.join()
        assertSame(check, lookup.start(target) { error("duplicate near-entry read") })
        assertEquals(2, reads)
    }

    @Test fun returnTo009CanRefreshTheLockInsideTheParkingCacheWindow() = runBlocking {
        var now = 0L
        val lookup = EncounterParkingRead(this, now = { now })
        val departure = lookup.start(target, forKeyAction = true) { it.report = VehicleSnapshot("009") }
        departure.join()
        // At 18:01:38 the location from 18:00:08.700 was still reusable.
        now = 89_306L
        assertSame(departure, lookup.start(target) { error("duplicate location read") })
        // One second later the signal qualified. The 60 s lock limit had long expired.
        now = 90_327L
        val arrival = lookup.start(target, forKeyAction = true) { it.report = VehicleSnapshot("009", checkedAt = now) }
        assertNotSame(departure, arrival)
        assertEquals(now, lookup.result(arrival)?.checkedAt)
        assertSame(arrival, lookup.start(target) { error("duplicate zone confirmation") })
        now += 65_000L
        assertNotSame(arrival, lookup.start(target, forKeyAction = true) { })
    }

    @Test fun walkAwayNeedsItsOwnReadEvenOneSecondAfterNearEntry() = runBlocking {
        var now = 41_013L
        val lookup = EncounterParkingRead(this, now = { now })
        val stale = VehicleSnapshot("009", checkedAt = now)
        val near = lookup.start(target) { it.report = stale }
        assertSame(stale, lookup.result(near))
        now = 42_026L
        val fresh = VehicleSnapshot("009", checkedAt = now)
        val action = lookup.start(target, forKeyAction = true) { it.report = fresh }
        assertNotSame(near, action)
        assertSame(fresh, lookup.result(action))
        assertNull(lookup.result(near))
        assertSame(action, lookup.start(target) { error("duplicate parking check") })
        assertNotSame(action, lookup.start(target, forKeyAction = true) { it.report = fresh })
    }

    @Test fun overlappingChecksShareOneResponseAndFailureCannotReuseAnEarlierSuccess() = runBlocking {
        var now = 0L
        val lookup = EncounterParkingRead(this, now = { now })
        val reply = CompletableDeferred<VehicleSnapshot>()
        val first = lookup.start(target) { it.report = reply.await() }
        yield()
        val shared = lookup.start(target, forKeyAction = true) { error("duplicate read") }
        val valid = VehicleSnapshot("009", checkedAt = now)
        reply.complete(valid)
        assertSame(first, shared)
        assertSame(valid, lookup.result(shared))
        now += 6_000
        val failed = lookup.start(target, forKeyAction = true) { /* transport failed */ }
        assertNull(lookup.result(failed))
        assertNull(lookup.result(shared))
        assertNull(lookup.result(null))
    }

    @Test fun unavailableEncounterReadTimesOutAndDoesNotBlockUnknownParking() = runBlocking {
        val lookup = EncounterParkingRead(this, now = { 0L }, timeoutMs = 20)
        lookup.start(target) { awaitCancellation() }.join()
        assertFalse(shouldSkipProximityAction(park.state(1_000)))
    }

    @Test fun aSlowTransportCannotKeepTheUnknownParkingDecisionWaiting() = runBlocking {
        val lookup = EncounterParkingRead(this, now = { 0L }, timeoutMs = 20)
        val transportFinished = CompletableDeferred<Unit>()
        try {
            withTimeout(1_000L) {
                lookup.start(target) {
                    withContext(NonCancellable) { transportFinished.await() }
                }.join()
            }
            assertFalse(shouldSkipProximityAction(park.state(1_000)))
        } finally {
            transportFinished.complete(Unit)
        }
    }

    @Test fun homeExitRecordsTheEvidenceThatChangedTheDecision() {
        val reasons = mutableListOf<String>()
        val zone = ParkedProximityZone(onHomeCleared = reasons::add)
        zone.select("driver/009", listOf(home))
        zone.recordVehicle(1_000, moving = false, inside = true, odometer = 100)
        zone.recordVehicle(2_000, moving = false, inside = null, odometer = 101)
        zone.recordVehicle(3_000, moving = false, inside = true)
        zone.recordNearbyPhone(4_000, inside = false, clearlyAway = true)
        assertEquals(listOf("vehicle odometer increased", "nearby phone reported parking outside the zone"), reasons)
    }

    @Test
    fun restartRestoresHomeOnlyForTheSameCarAndZonesAndRecognisesSubsequentTravel() {
        val memory = mutableMapOf<Pair<String, List<GeoZone>>, ParkedProximityZone.SavedHome>()
        fun restart() = ParkedProximityZone(
            loadHome = { car, zones -> memory[car to zones] },
            saveHome = { car, zones, fix ->
                if (fix == null) memory.remove(car to zones) else memory[car to zones] = fix
            },
        )
        restart().apply {
            select("owner/009", listOf(home))
            recordVehicle(1000, moving = false, inside = true, odometer = 50)
            recordVehicle(2000, moving = false, inside = true, odometer = 50)
        }
        restart().apply {
            select("other/009", listOf(home))
            assertFalse(inside.value)
            select("owner/009", listOf(home.copy(radiusMeters = 30.0)))
            assertFalse(inside.value)
            select("owner/009", listOf(home))
            assertTrue(inside.value)
            recordVehicle(1500, moving = false, inside = false)
            assertTrue(inside.value)
            recordVehicle(3000, moving = false, inside = null, odometer = 51)
            assertFalse(inside.value)
        }
        assertFalse(restart().apply { select("owner/009", listOf(home)) }.inside.value)
    }

    @Test
    fun earlyPauseAppliesOnlyToTheCurrentParkedCarAndZone() {
        assertFalse(park.inside.value)
        park.recordVehicle(1_000, moving = false, inside = true)
        assertTrue(park.inside.value)
        park.recordNearbyPhone(1_200, inside = false)
        assertTrue(park.inside.value)
        park.recordVehicle(2_000, moving = true, inside = null)
        assertFalse(park.inside.value)
        park.recordNearbyPhone(1_500, inside = true)
        assertFalse(park.inside.value)
        park.recordVehicle(3_000, moving = false, inside = true)
        assertTrue(park.inside.value)
        park.recordVehicle(4_000, moving = false, inside = false)
        assertFalse(park.inside.value)
        park.recordVehicle(5_000, moving = false, inside = true)
        park.select("driver/other", listOf(home))
        assertFalse(park.inside.value)
        park.recordVehicle(6_000, moving = false, inside = true)
        park.select("driver/other", emptyList())
        assertFalse(park.inside.value)
    }

    @Test
    fun walkingPastTheBoundaryDoesNotChangeWhereTheCarIsParked() {
        park.recordNearbyPhone(at = 1_000, inside = true)
        park.recordNearbyPhone(at = 12_000, inside = false)
        val parkedInside = park.state(now = 12_000)
        assertEquals(true, parkedInside)
        assertTrue(shouldSkipProximityAction(parkedInside))
    }

    @Test
    fun returningToTheCarAwayFromHomeDoesNotReuseAnOldInsideReading() {
        park.recordVehicle(at = 1_000, moving = false, inside = true)
        park.recordNearbyPhone(at = 3_601_000, inside = false)
        assertEquals(false, park.state(now = 3_602_000))
        assertFalse(shouldSkipProximityAction(park.state(now = 3_602_000)))
    }

    @Test
    fun aClearlyDistantNewPhoneFixCanAlsoCorrectARecentInsideReading() {
        park.recordVehicle(at = 20_000, moving = false, inside = true)
        park.recordNearbyPhone(at = 15_000, inside = false, clearlyAway = true)
        assertEquals(true, park.state(now = 21_000))
        park.recordNearbyPhone(at = 25_000, inside = false, clearlyAway = true)
        assertEquals(false, park.state(now = 26_000))
    }

    @Test
    fun silentBluetoothLinkAndCloudRetriesLeaveConfirmedHomeExcluded() {
        val fixAt = 1_000L
        park.recordNearbyPhone(at = fixAt, inside = true)
        for (ageSeconds in listOf(74L, 127L, 693L)) {
            val now = fixAt + ageSeconds * 1_000L
            park.recordNearbyPhone(at = now, inside = null)
            park.recordVehicle(at = now, moving = false, inside = null)
            assertTrue("walk-away or approach at ${ageSeconds}s", shouldSkipProximityAction(park.state(now)))
        }
    }

    @Test
    fun cloudBackstopCanRefreshAnOlderHomeFixBeforeItsFinalDecision() {
        park.recordNearbyPhone(at = 1_000, inside = true)
        assertEquals(true, park.state(now = 75_000, recentOnly = true))
        assertNull(park.state(now = 128_000, recentOnly = true))
        park.recordVehicle(at = 128_000, moving = false, inside = null)
        assertTrue(shouldSkipProximityAction(park.state(now = 128_000)))

        park.recordVehicle(at = 130_000, moving = false, inside = false)
        assertFalse(shouldSkipProximityAction(park.state(now = 130_100)))
    }

    @Test
    fun drivingBetweenBluetoothEncountersEndsTheHomeExclusionEvenWithoutCoordinates() {
        park.recordNearbyPhone(at = 1_000, inside = true)
        park.recordVehicle(at = 200_000, moving = true, inside = null)
        park.recordVehicle(at = 210_000, moving = false, inside = null)
        park.recordNearbyPhone(at = 1_000, inside = true)
        assertNull(park.state(now = 211_000))
        assertFalse(shouldSkipProximityAction(park.state(now = 211_000)))
    }

    @Test
    fun odometerAdvanceEndsParkingWhenTheAppMissedTheDrive() {
        park.recordVehicle(at = 1_000, moving = false, inside = true, odometer = 7200)
        park.recordNearbyPhone(at = 9_000, inside = true)
        park.recordVehicle(at = 10_000, moving = false, inside = null, odometer = 7200)
        assertEquals(true, park.state(now = 120_000))
        park.recordVehicle(at = 200_000, moving = false, inside = null, odometer = 7201)
        park.recordNearbyPhone(at = 190_000, inside = true)
        assertNull(park.state(now = 201_000))
        park.recordVehicle(at = 200_000, moving = false, inside = false, odometer = 7201)
        assertEquals(false, park.state(now = 201_000))
    }

    @Test
    fun distanceRecordedBeforeArrivalDoesNotCancelTheNewHomeFix() {
        park.recordVehicle(at = 1_000, moving = false, inside = false, odometer = 7200)
        park.recordNearbyPhone(at = 200_000, inside = true)
        park.recordVehicle(at = 210_000, moving = false, inside = null, odometer = 7210)
        assertEquals(true, park.state(now = 900_000))
    }

    @Test
    fun newInsideFixKeepsHomeExcluded() {
        park.recordVehicle(at = 1_000, moving = false, inside = true)
        park.recordNearbyPhone(at = 60_000, inside = true)
        assertTrue(shouldSkipProximityAction(park.state(now = 120_000)))
    }

    @Test
    fun newerVehicleEvidenceCanMoveTheCarOutOfTheZone() {
        park.recordNearbyPhone(at = 20_000, inside = true)
        park.recordVehicle(at = 10_000, moving = false, inside = false)
        assertEquals(true, park.state(now = 25_000))

        park.recordVehicle(at = 30_000, moving = true, inside = null)
        park.recordNearbyPhone(at = 29_000, inside = true)
        assertNull(park.state(now = 31_000))
        park.recordNearbyPhone(at = 32_000, inside = true)
        assertNull(park.state(now = 35_000))

        park.recordVehicle(at = 40_000, moving = false, inside = false)
        assertEquals(false, park.state(now = 42_000))
    }

    @Test
    fun unknownAndOutsideParkingLocationsBothAllowProximityActions() {
        assertNull(park.state(now = 1_000))
        park.recordNearbyPhone(at = 2_000, inside = false)
        val outside = park.state(now = 7_000)
        assertEquals(false, outside)
        assertFalse(shouldSkipProximityAction(outside))

        val unknown = park.state(now = 100_000)
        assertNull(unknown)
        assertFalse(shouldSkipProximityAction(unknown))
    }

    @Test
    fun changingVehicleOrDeletingZonesDropsPreviousParkingEvidence() {
        park.recordVehicle(at = 1_000, moving = false, inside = true)
        park.select("driver/7X", listOf(home))
        assertNull(park.state(now = 2_000))
        park.select("driver/7X", emptyList())
        assertEquals(false, park.state(now = 3_000))
    }

    @Test fun simultaneousLocationAndVehicleUpdatesPreserveTheNewestParkingEvidence() {
        val workers = java.util.concurrent.Executors.newFixedThreadPool(2)
        val start = java.util.concurrent.CountDownLatch(1)
        try {
            val older = workers.submit {
                start.await()
                for (at in 1L..100L) park.recordVehicle(at, moving = false, inside = true)
            }
            val newer = workers.submit {
                start.await()
                park.recordVehicle(101L, moving = false, inside = false)
            }
            start.countDown()
            older.get()
            newer.get()
            assertEquals(false, park.state(102L))
        } finally { workers.shutdownNow() }
    }
}
