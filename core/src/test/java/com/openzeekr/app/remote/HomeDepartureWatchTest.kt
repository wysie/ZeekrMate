package com.openzeekr.app.remote

import com.openzeekr.app.ble.ApproachArrival
import com.openzeekr.app.net.model.BasicVehicleStatusVo
import com.openzeekr.app.ble.DkBleManager
import com.openzeekr.app.ble.TestCar
import com.openzeekr.app.ble.WalkAwaySession
import com.openzeekr.app.config.GeoZone
import com.openzeekr.app.config.SavedLocation
import com.openzeekr.app.config.SecretsConfig
import com.openzeekr.app.net.model.AdditionalStatusVo
import com.openzeekr.app.net.model.DrivingSafetyStatusVo
import com.openzeekr.app.net.model.PositionVo
import com.openzeekr.app.net.model.VehicleStatusBean
import com.openzeekr.app.remote.SentryAutoArmer.NearbyZoneFix
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class HomeDepartureWatchTest {
    private val zones = listOf(GeoZone(name = "Home"))
    private val cfg = SecretsConfig(vin = "009", userId = "driver", accessToken = "test",
        proximityEnabled = true, savedLocations = zones.map { SavedLocation(it, pauseKey = true) })
    private val home = ParkedProximityZone().apply {
        select("driver/009", zones)
        recordVehicle(at = 1_000L, moving = false, inside = true, odometer = 100)
    }

    private fun report(at: Long, lock: String? = "0") = VehicleSnapshot("009",
        VehicleStatusBean(additionalVehicleStatus = AdditionalStatusVo(
            drivingSafetyStatus = DrivingSafetyStatusVo(centralLockingStatus = lock)), updateTime = at), checkedAt = at)

    private fun target(config: SecretsConfig = cfg, excluded: Boolean = true, key: Boolean = true,
                       nearby: Boolean = true, snapshot: VehicleSnapshot? = report(2_000L)) =
        HomeDepartureWatch.target(config, excluded, key, nearby, snapshot)

    private val car = requireNotNull(ParkingTarget.from(cfg))
    private val inside = NearbyZoneFix(true, 10_000L)
    private val edge = NearbyZoneFix(false, 20_000L, clearlyAway = false)
    private val outside = NearbyZoneFix(false, 30_000L, clearlyAway = true)

    @Test fun continuousBluetoothAndOneOutsideFixVerifyTravelBeforeWalkAway() = runBlocking {
        var now = 1_000L
        val lookup = EncounterParkingRead(this, now = { now })
        val reads = mutableListOf<Long>()
        lookup.start(car) { reads += now }.join()
        val session = WalkAwaySession()
        HomeDepartureWatch.observe(flowOf(target()), { selectedZones ->
            assertEquals(zones, selectedZones)
            flow {
                emit(inside)
                emit(edge)
                assertEquals(listOf(1_000L), reads)
                now = outside.at
                emit(outside)
                fail("Location listener should be gone after the first clear exit")
            }
        }) { selected, at ->
            assertEquals(outside.at, at)
            assertEquals("009", selected.vin)
            assertTrue(home.inside.value)
            lookup.start(car, verifyDeparture = true) {
                reads += now
                home.recordVehicle(now, false, null, odometer = 101)
            }.join()
            !home.inside.value
        }
        lookup.start(car) { error("unexpected duplicate read on reconnect") }.join()
        assertEquals(listOf(1_000L, 30_000L), reads)
        assertFalse(home.inside.value)
        assertNull(session.observe(DkBleManager.State.IDLE, null))
        assertNull(session.observe(DkBleManager.State.SESSION_READY, "009"))
        assertEquals("009", session.observe(DkBleManager.State.IDLE, null)?.vin)
    }

    @Test fun stayingAtHomeOrLackingAPhoneFixNeverStartsARead() = runBlocking {
        for (fixes in listOf(emptyFlow(), flowOf(inside, edge, inside, edge))) {
            HomeDepartureWatch.observe(flowOf(target(), target(snapshot = report(600_000L))), { fixes }) { _, _ ->
                error("a new timestamp or a boundary fix must not trigger a read")
            }
        }
        assertTrue(home.inside.value)
    }

    @Test fun phoneLeavingWithoutTheCarNeverClearsHomeOrKeepsChecking() = runBlocking {
        var checks = 0
        var subscriptions = 0
        HomeDepartureWatch.observe(flowOf(target(), target(snapshot = report(32_000L)), target()), {
            subscriptions++
            flowOf(outside, outside.copy(at = 90_000L))
        }) { _, at ->
            checks++
            home.recordVehicle(32_000L, false, true, 100)
            home.confirmedHomeSince(at)
        }
        assertEquals(1, subscriptions)
        assertEquals(1, checks)
        assertTrue(home.inside.value)
    }

    @Test fun duplicateOutsideFixDoesNotRetryFailedVerification() = runBlocking {
        var checks = 0
        HomeDepartureWatch.observe(flowOf(target(), target()), { flowOf(outside, outside) }) { _, _ ->
            checks++
            false
        }
        assertEquals(1, checks)
        assertTrue(home.inside.value)
    }

    @Test fun earlyEncounterReplyCannotConsumeTheOnlyDepartureCheck() = runBlocking {
        val lookup = EncounterParkingRead(this, now = { 20_000L })
        val reply = CompletableDeferred<Unit>()
        var requests = 0
        lookup.start(car) {
            requests++
            reply.await()
            home.recordVehicle(25_000L, false, true)
        }
        HomeDepartureWatch.observe(flowOf(target()), {
            flowOf(outside, outside.copy(at = 45_000L))
        }) { selected, at ->
            val read = lookup.start(selected, verifyDeparture = true) {
                requests++
                home.recordVehicle(46_000L, true, null)
            }
            reply.complete(Unit)
            read.join()
            !home.inside.value || home.confirmedHomeSince(at)
        }
        assertEquals(2, requests)
        assertFalse(home.inside.value)
    }

    @Test fun onlyOneNewPassiveFixMayRetryAnInconclusiveRead() = runBlocking {
        val calls = mutableListOf<Long>()
        HomeDepartureWatch.observe(flowOf(target()), {
            flowOf(outside, outside, edge, outside.copy(at = 45_000L), outside.copy(at = 60_000L))
        }) { _, at ->
            calls += at
            home.recordVehicle(25_000L, false, true) // response predates exit
            home.confirmedHomeSince(at)
        }
        assertEquals(listOf(outside.at, outside.at), calls)
        assertTrue(home.inside.value)
    }

    @Test fun freshTravelWithNearbyKeySuppressesReconnectRegardlessOfWhichReadWins() {
        val moving = report(35_000L).let {
            it.copy(status = it.status!!.copy(basicVehicleStatus = BasicVehicleStatusVo(speed = 32)))
        }
        for (nearby in listOf(true, false)) {
            val zone = ParkedProximityZone().apply {
                select("driver/009", zones)
                recordVehicle(34_000L, false, true)
            }
            val arrival = ApproachArrival()
            val trip = zone.recordReport(moving, "009", 36_000L, nearby) { _, _ -> true }
            if (trip) arrival.onTripFromHome("009", 36_000L)
            assertFalse(zone.recordReport(moving, "009", 36_100L, nearby) { _, _ -> true })
            arrival.onAuthenticatedLink("009", 37_000L)
            assertEquals(!nearby, arrival.sample(37_000L, true, false, true, false))
            assertFalse(arrival.sample(38_000L, true, false, true, false))
        }
    }

    @Test fun stationaryPoweredOnCarStillUsesTheHomeExclusion() {
        val zone = ParkedProximityZone().apply { select("driver/009", zones) }
        fun stopped(at: Long) = report(at, lock = "1").let {
            it.copy(status = it.status!!.copy(basicVehicleStatus = BasicVehicleStatusVo(
                speed = 0, engineStatus = "engine-running", position = PositionVo(1.0, 2.0),
            )))
        }
        zone.recordReport(stopped(35_000), "009", 36_000, true) { _, _ -> true }
        assertTrue(zone.inside.value)
        zone.recordReport(stopped(37_000), "009", 38_000, true) { _, _ -> false }
        assertFalse(zone.inside.value)
    }

    @Test fun staleTravelOrAnotherCarCannotSuppressAnApproach() {
        val moving = report(35_000L).let {
            it.copy(status = it.status!!.copy(basicVehicleStatus = BasicVehicleStatusVo(speed = 32)))
        }
        assertFalse(home.recordReport(moving, "7X", 36_000L, true) { _, _ -> false })
        assertTrue(home.inside.value)
        assertFalse(home.recordReport(moving, "009", 120_000L, true) { _, _ -> false })
    }

    @Test fun lossOfPresenceRelockAndSwitchingCarsEndTheOldSubscription() = runBlocking {
        withTimeout(2_000L) {
            val newCar = target(cfg.copy(vin = "7X"), snapshot = report(3_000L).copy(vin = "7X"))
            val events = mutableListOf<String>()
            val targets = flow {
                emit(target())
                emit(target(nearby = false))
                emit(target())
                emit(target(snapshot = report(4_000L, "1")))
                emit(target())
                emit(newCar)
                emit(null) // End the new encounter as well.
            }
            HomeDepartureWatch.observe(targets, {
                flow {
                    events += "start"
                    try { awaitCancellation() } finally { events += "end" }
                }
            }) { _, _ -> error("lost encounter") }
            assertEquals(List(4) { listOf("start", "end") }.flatten(), events)
        }
    }

    @Test fun unavailableOrWrongVehicleCannotStartAWatch() {
        assertNotNull(target())
        assertNull(target(excluded = false))
        assertNull(target(key = false))
        assertNull(target(nearby = false))
        assertNull(target(snapshot = null))
        assertNull(target(snapshot = report(2_000L, null)))
        assertNull(target(snapshot = report(2_000L, "1")))
        assertNull(target(snapshot = report(2_000L).copy(vin = "7X")))
        assertNull(target(snapshot = report(2_000L).copy(error = "offline")))
        assertNull(target(cfg.copy(presenceOffloadEnabled = false)))
        assertNull(target(cfg.copy(proximityEnabled = false)))
        assertNull(target(cfg.copy(accessToken = "")))
        assertNull(target(cfg.copy(savedLocations = emptyList())))
        assertNotEquals(target(), target(cfg.copy(accountUuid = "another account")))
    }

    @Test fun approachCanCheckTheVehicleEvenWithoutExclusionZones() {
        val selected = cfg.copy(savedLocations = emptyList())
        assertNull(ParkingTarget.from(selected))
        assertEquals("009", ParkingTarget.from(selected, requireZones = false)?.vin)
        assertNull(ParkingTarget.from(selected.copy(accessToken = ""), requireZones = false))
        assertNull(ParkingTarget.from(selected.copy(proximityEnabled = false), requireZones = false))
    }

    @Test fun presenceChangesReachTheWatchWithoutConnectingTheKey() {
        val radio = DkBleManager(android.content.ContextWrapper(null))
        assertFalse(radio.presence.value)
        radio.setCredential(TestCar.key())
        val results = listOf(TestCar.advert())
        assertNotNull(radio.primeFromPresence(results))
        assertNotNull(target(nearby = radio.presence.value))
        assertEquals(DkBleManager.State.IDLE, radio.state.value)
        assertTrue(radio.onPresenceLost(results))
        assertNull(target(nearby = radio.presence.value))
        assertFalse(radio.carInRange)
    }

    @Test fun departureSharesAnInFlightEncounterRead() = runBlocking {
        val lookup = EncounterParkingRead(this, now = { 20_000L })
        val reply = CompletableDeferred<Unit>()
        var checkedForDeparture = false
        val first = lookup.start(car) { check ->
            reply.await()
            checkedForDeparture = check.departure
        }
        yield()
        assertSame(first, lookup.start(car, verifyDeparture = true) { error("already reading") })
        reply.complete(Unit)
        first.join()
        assertTrue(checkedForDeparture)
    }

    @Test fun switchingCarsAndBackDiscardsTheOriginalLateReply() = runBlocking {
        withTimeout(2_000L) {
            val lookup = EncounterParkingRead(this, now = { 20_000L })
            val other = car.copy(vin = "7X")
            val started = CompletableDeferred<Unit>()
            val response = CompletableDeferred<Unit>()
            val lateReply = CompletableDeferred<Boolean>()
            val first = lookup.start(car, verifyDeparture = true) { check ->
                withContext(NonCancellable) {
                    started.complete(Unit)
                    response.await()
                }
                lateReply.complete(check.accepts(car))
            }
            started.await()
            try {
                lookup.start(other) { check ->
                    assertFalse(check.accepts(car))
                    assertTrue(check.accepts(other))
                }.join()
                first.join()
                lookup.start(car) { assertTrue(it.accepts(car)) }.join()
            } finally {
                response.complete(Unit)
            }
            assertFalse(lateReply.await())
        }
    }

    @Test fun completedDepartureCannotUpgradeAnUnrelatedCarOrAccount() = runBlocking {
        val lookup = EncounterParkingRead(this, now = { 10_000L })
        val other = requireNotNull(ParkingTarget.from(cfg.copy(accountUuid = "other")))
        val checks = mutableListOf<Boolean>()
        lookup.start(car, verifyDeparture = true) { checks += it.departure }.join()
        lookup.start(other) { checks += it.departure }.join()
        assertEquals(listOf(true, false), checks)
        assertEquals(car, ParkingTarget.from(cfg.copy(accessToken = "refreshed")))
        assertNotEquals(car, ParkingTarget.from(cfg.copy(vin = "7X")))
        assertNotEquals(car, ParkingTarget.from(cfg.copy(savedLocations = listOf(SavedLocation(GeoZone(name = "Office"), pauseKey = true)))))
    }
}
