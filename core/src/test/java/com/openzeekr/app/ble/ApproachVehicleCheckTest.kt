package com.openzeekr.app.ble

import com.openzeekr.app.ble.ApproachVehicleCheck.State
import com.openzeekr.app.net.model.AdditionalStatusVo
import com.openzeekr.app.net.model.BasicVehicleStatusVo
import com.openzeekr.app.net.model.DrivingSafetyStatusVo
import com.openzeekr.app.net.model.VehicleStatusBean
import com.openzeekr.app.remote.EncounterParkingRead
import com.openzeekr.app.remote.ParkingTarget
import com.openzeekr.app.remote.ProximityAction
import com.openzeekr.app.remote.VehicleSnapshot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class ApproachVehicleCheckTest {
    private val vin = "009"
    private var now = 1_800_000_000_000L
    private fun report(
        locked: String? = "1", engine: String? = "engine-off", speed: Int? = 0, at: Long? = now,
    ) = VehicleSnapshot(
        vin, VehicleStatusBean(
            basicVehicleStatus = BasicVehicleStatusVo(engineStatus = engine, speed = speed),
            additionalVehicleStatus = AdditionalStatusVo(
                drivingSafetyStatus = DrivingSafetyStatusVo(centralLockingStatus = locked)),
            updateTime = at,
        ), checkedAt = now,
    )

    @Test fun departureRequiresAConfirmedParkedUnlockedCarFromTheNewLookup() {
        val parked = report(locked = "0", at = now - 27_000)
        assertEquals(State.UNLOCKED, ApproachVehicleCheck.departureState(vin, parked, parked, now))
        assertEquals(State.STALE, ApproachVehicleCheck(vin, { parked }, {}, { now }).state())
        assertEquals(State.STALE, ApproachVehicleCheck.departureState(vin, parked, parked, now, now - 10_000))
        for ((snapshot, expected) in listOf(
            report(locked = "0", at = now - 60_000) to State.UNLOCKED,
            report(locked = "0", at = now - 60_001) to State.STALE,
            report(locked = "0", at = now + 1) to State.STALE,
            report(locked = "0", at = null) to State.INCOMPLETE,
            report(locked = "0", engine = null) to State.INCOMPLETE,
            report(locked = "0", speed = null) to State.INCOMPLETE,
            report(locked = "0", speed = -1) to State.INCOMPLETE,
            report(locked = "0", speed = 10) to State.IN_USE,
            report(locked = "0", engine = "engine-on") to State.IN_USE,
            report(locked = null) to State.INCOMPLETE,
            report() to State.PARKED_LOCKED,
            parked.copy(vin = "7X") to State.UNAVAILABLE,
            parked.copy(error = "timeout") to State.UNAVAILABLE,
            null to State.UNAVAILABLE,
        )) assertEquals(expected, ApproachVehicleCheck.departureState(vin, snapshot, snapshot, now))
        assertEquals(State.UNAVAILABLE, ApproachVehicleCheck.departureState(vin, null, parked, now))
        assertEquals(State.UNAVAILABLE, ApproachVehicleCheck.departureState(vin, parked, report(), now))
        assertEquals(State.UNAVAILABLE, ApproachVehicleCheck.departureState(vin, parked, null, now))
    }

    @Test fun quickWalkAwayCannotReuseTheUnlockedReportFromApproach() = runBlocking {
        val target = ParkingTarget("driver", "account", "server", vin, emptyList())
        val lookup = EncounterParkingRead(this, now = { now })
        val unlocked = report(locked = "0")
        val approach = lookup.start(target, action = ProximityAction.APPROACH) { it.report = unlocked }
        assertSame(unlocked, lookup.result(approach))
        now += 600
        val locked = report()
        val departure = lookup.start(target, action = ProximityAction.WALK_AWAY) { it.report = locked }
        assertNotSame(approach, departure)
        assertSame(departure, lookup.start(target, action = ProximityAction.WALK_AWAY) { error("duplicate read") })
        val response = lookup.result(departure)
        assertEquals(State.PARKED_LOCKED, ApproachVehicleCheck.departureState(vin, response, locked, now))
        assertNull(lookup.result(approach))
    }

    @Test fun aStalePreliminaryReportGetsOneActionReadAndOnlyFreshParkedLockedCanUnlock() = runBlocking {
        val target = ParkingTarget("driver", "account", "server", vin, emptyList())
        for (fresh in listOf(false, true)) {
            val lookup = EncounterParkingRead(this, now = { now })
            var snapshot = report(locked = "0", at = now - 52_530)
            lookup.start(target) { it.report = snapshot }.join()
            now += 1_013
            var queries = 0
            val check = ApproachVehicleCheck(vin, { snapshot }, {
                lookup.result(lookup.start(target, action = ProximityAction.APPROACH) {
                    queries++
                    if (fresh) snapshot = report()
                    it.report = snapshot
                })
            }, { now })
            repeat(3) { check.refreshIfNeeded() }
            assertEquals(1, queries)
            assertEquals(fresh, ApproachArrival().permitsUnlock(vin, check.state()))
        }
    }

    @Test fun aFreshReportDecidesWithoutWaitingOrFetching() = runBlocking {
        for ((snapshot, expected) in listOf(
            report() to State.PARKED_LOCKED,
            report(at = now - 15_000) to State.PARKED_LOCKED,
            report(locked = "0") to State.UNLOCKED,
            report(speed = 20) to State.IN_USE,
            report(engine = "engine-on") to State.IN_USE,
            report(engine = "engine-on", locked = null, speed = null) to State.IN_USE,
        )) {
            val check = ApproachVehicleCheck(vin, { snapshot }, { error("Unexpected refresh") }, { now })
            check.refreshIfNeeded()
            assertEquals(expected, check.state())
            assertEquals(expected == State.PARKED_LOCKED, ApproachArrival().permitsUnlock(vin, check.state()))
        }
    }

    @Test fun oldMissingAndRejectedReportsNeverAuthorizeUnlockEvenAfterOneRefresh() = runBlocking {
        for (snapshot in listOf(
            null, report(at = now - 15_001), report(at = now - 332_000), report(at = now + 1),
            report(at = null), report(at = 0), report(locked = null), report(locked = "unknown"),
            report(engine = null), report(engine = " "), report(speed = null), report(speed = -1),
            report().copy(error = "offline"), report().copy(vin = "7X"),
        )) {
            var reads = 0
            val check = ApproachVehicleCheck(vin, { snapshot }, { reads++ }, { now })
            val arrival = ApproachArrival()
            repeat(3) {
                check.refreshIfNeeded()
                assertFalse(arrival.permitsUnlock(vin, check.state()))
            }
            assertEquals(1, reads)
            assertFalse(arrival.unlockedByApproach)
        }
    }

    @Test fun oneRefreshCanPermitUnlockButLaterVehicleFeedbackOverridesItBeforeSendOrRetry() = runBlocking {
        var snapshot = report(at = now - 332_000)
        var reads = 0
        val check = ApproachVehicleCheck(vin, { snapshot }, { target ->
            assertEquals(vin, target)
            reads++
            snapshot = report()
        }, { now })
        check.refreshIfNeeded()
        val arrival = ApproachArrival()
        assertTrue(arrival.permitsUnlock(vin, check.state()))
        snapshot = report(locked = "0")
        assertFalse(arrival.permitsUnlock(vin, check.state()))
        now += 16_000
        check.refreshIfNeeded()
        assertEquals(1, reads)
        assertEquals(State.STALE, check.state())
    }

    @Test fun refreshThatFindsAnActiveOrUnlockedCarEndsThisApproach() = runBlocking {
        for (response in listOf(report(locked = "0"), report(engine = "engine-on"), report(speed = 12))) {
            var snapshot = report(at = now - 332_000)
            val arrival = ApproachArrival()
            val check = ApproachVehicleCheck(vin, { snapshot }, { snapshot = response }, { now })
            assertTrue(arrival.sample(0, true, false, true, false))
            check.refreshIfNeeded()
            assertFalse(arrival.permitsUnlock(vin, check.state()))
            snapshot = report()
            assertFalse(arrival.permitsUnlock(vin, check.state()))
            assertFalse(arrival.sample(20_000, true, false, true, false))
        }
    }

    @Test fun anApproachFromBeforeTheHomeDepartureCheckCannotOverrideTheTrip() {
        val arrival = ApproachArrival()
        assertTrue(arrival.sample(0, true, false, true, false))
        arrival.onTripFromHome(vin, 1_000L)
        assertFalse(arrival.permitsUnlock(vin, State.PARKED_LOCKED))
    }

    @Test fun skippedArrivalRequiresDepartureAndAStableReturnEvenIfTheCarLocksMeanwhile() {
        for (reason in State.entries.filter { it != State.PARKED_LOCKED }) {
            val arrival = ApproachArrival()
            fun near(at: Long) = arrival.sample(at, near = true, far = false, eligible = true, blocked = false)
            assertTrue(near(0L))
            assertFalse(arrival.permitsUnlock(vin, reason))
            assertFalse(arrival.unlockedByApproach)
            assertFalse(arrival.waitingForDeparture)
            assertFalse(arrival.onVehicleLocked(vin, 500L, 500L, manual = false))
            assertFalse(arrival.permitsUnlock(vin, State.PARKED_LOCKED))
            arrival.sample(1_000L, near = false, far = true, eligible = true, blocked = false)
            arrival.observeRange(1_000L, near = false, far = true)
            assertFalse(near(1_400L))
            arrival.observeRange(1_400L, near = true, far = false)
            arrival.onAuthenticatedDrop(vin, 2_000L, 5_000L)
            arrival.onAuthenticatedLink(vin, 3_000L)
            assertFalse(near(4_000L))
            for (t in 5_000L..10_000L step 1_000L) arrival.observeRange(t, near = false, far = true)
            assertFalse(near(11_000L))
            assertTrue(near(12_000L))
            assertTrue(arrival.permitsUnlock(vin, State.PARKED_LOCKED))
        }
    }

    @Test fun aSustainedDisconnectAllowsTheNextApproach() {
        val arrival = ApproachArrival()
        assertFalse(arrival.permitsUnlock(vin, State.UNAVAILABLE))
        arrival.onAuthenticatedDrop(vin, 100L, 5_000L)
        arrival.onAuthenticatedLink(vin, 6_000L)
        assertFalse(arrival.sample(6_000L, true, false, true, false))
        assertTrue(arrival.sample(7_000L, true, false, true, false))
        assertTrue(arrival.permitsUnlock(vin, State.PARKED_LOCKED))
    }

    @Test fun aLateLockedReportCannotOverrideDepartureOrAnExclusionDuringTheRead() = runBlocking {
        for (exclusion in listOf(true, false)) {
            val command = ApproachUnlock()
            val reply = CompletableDeferred<VehicleSnapshot>()
            var snapshot: VehicleSnapshot? = null
            val check = ApproachVehicleCheck(vin, { snapshot }, { snapshot = reply.await() }, { now })
            val arrival = ApproachArrival()
            var writes = 0
            command.start(this) {
                check.refreshIfNeeded()
                if (command.stillNear && arrival.permitsUnlock(vin, check.state())) writes++
            }
            yield()
            if (exclusion) command.cancel() else command.leaveRange()
            reply.complete(report())
            yield()
            assertEquals(0, writes)
        }
    }
}
