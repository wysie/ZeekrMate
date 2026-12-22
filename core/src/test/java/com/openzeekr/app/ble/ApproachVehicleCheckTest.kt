package com.openzeekr.app.ble

import com.openzeekr.app.ble.ApproachVehicleCheck.State
import com.openzeekr.app.ble.ApproachVehicleCheck.Stage
import com.openzeekr.app.net.model.AdditionalStatusVo
import com.openzeekr.app.net.model.BasicVehicleStatusVo
import com.openzeekr.app.net.model.DrivingSafetyStatusVo
import com.openzeekr.app.net.model.VehicleStatusBean
import com.openzeekr.app.remote.EncounterParkingRead
import com.openzeekr.app.remote.ParkingTarget
import com.openzeekr.app.remote.VehicleSnapshot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

internal fun approachReport(
    vin: String, now: Long, age: Long, speed: Int? = 0, engine: String? = "engine-off",
    doors: DrivingSafetyStatusVo.() -> DrivingSafetyStatusVo = { this },
): VehicleSnapshot {
    val safety = DrivingSafetyStatusVo(
        centralLockingStatus = "1",
        doorLockStatusDriver = "1", doorLockStatusPassenger = "1",
        doorLockStatusDriverRear = "1", doorLockStatusPassengerRear = "1",
        doorOpenStatusDriver = "0", doorOpenStatusPassenger = "0",
        doorOpenStatusDriverRear = "0", doorOpenStatusPassengerRear = "0",
    ).doors()
    return VehicleSnapshot(vin, VehicleStatusBean(updateTime = now - age,
        basicVehicleStatus = BasicVehicleStatusVo(speed = speed, engineStatus = engine),
        additionalVehicleStatus = AdditionalStatusVo(drivingSafetyStatus = safety)), checkedAt = now)
}

class ApproachVehicleCheckTest {
    private val vin = "009"
    private var now = 1_800_000_000_000L
    private fun report(
        locked: String? = "1", engine: String? = "engine-off", speed: Int? = 0, at: Long? = now, door: String? = null,
    ) = VehicleSnapshot(
        vin, VehicleStatusBean(
            basicVehicleStatus = BasicVehicleStatusVo(engineStatus = engine, speed = speed),
            additionalVehicleStatus = AdditionalStatusVo(
                drivingSafetyStatus = DrivingSafetyStatusVo(centralLockingStatus = locked, doorOpenStatusPassenger = door)),
            updateTime = at,
        ), checkedAt = now,
    )

    private fun bluetooth(lock: Boolean? = true, age: Long = 2_000) =
        BluetoothEntryReport(now, false, true, false, true, lock?.let { BluetoothLockReading(it, now - age) })

    private fun approach(entry: BluetoothEntryReport, atDoor: Boolean = false): ApproachVehicleCheck {
        val path = ApproachPath()
        path.observe(0, now - 1500, entry, far = true, moving = true)
        path.observe(1000, now - 500, entry, far = true, moving = true)
        if (atDoor) path.observe(1500, now, entry, far = false, moving = true, near = true)
        return ApproachVehicleCheck(vin, path.take())
    }

    @Test fun cloudCanConfirmOnlyAnUnbrokenLockedWalkToTheDoor() {
        val entry = bluetooth(age = 220_598)
        val cached = approachReport(vin, now, 14_920).copy(checkedAt = now - 4_559)
        val check = approach(entry, atDoor = true)
        fun result(latest: BluetoothEntryReport?, moving: Boolean = true, tick: Long = 2000) =
            check.state(Stage.BEFORE_SEND, latest, cached, moving, now, tick)
        assertEquals(State.CLOUD_LOCKED, result(entry))
        assertFalse(result(null).confirmsApproach)
        assertFalse(result(bluetooth(null)).confirmsApproach)
        assertFalse(result(bluetooth(false)).confirmsApproach)
        assertFalse(result(bluetooth(age = 220_598)).confirmsApproach) // new session
        assertFalse(result(entry, moving = false).confirmsApproach)
        assertFalse(result(entry, tick = 21_001).confirmsApproach)
        assertFalse(approach(entry).state(Stage.CHECK, entry, cached, true, now, 2000).confirmsApproach)
        val trip = ApproachArrival().apply { onTripFromHome(vin, 1_000) }
        assertFalse(trip.permitsUnlock(vin, result(entry)))
    }

    @Test fun onlyCompleteCurrentParkedReportsCanConfirmStaleBluetooth() {
        val key = bluetooth(age = 133_094)
        val check = approach(key, atDoor = true)
        fun final(snapshot: VehicleSnapshot?) = check.state(Stage.BEFORE_SEND, key, snapshot, true, now, 2000)
        val parked = approachReport(vin, now, 59_941)
        assertEquals(State.CLOUD_LOCKED, final(parked))
        now += 59
        assertEquals(State.CLOUD_LOCKED, final(parked))
        now++
        assertEquals(State.STALE, final(parked.copy(checkedAt = now)))
        fun doors(change: DrivingSafetyStatusVo.() -> DrivingSafetyStatusVo) =
            approachReport(vin, now, 1000, doors = change)
        for (invalid in listOf(
            null, report(at = null), report(), approachReport(vin, now, -1),
            approachReport("other", now, 1000), approachReport(vin, now, 1000).copy(error = "timeout"),
            approachReport(vin, now, 1000, speed = null), approachReport(vin, now, 1000, speed = -1),
            approachReport(vin, now, 1000, speed = 1), approachReport(vin, now, 1000, engine = null),
            approachReport(vin, now, 1000, engine = "engine-on"),
            doors { copy(centralLockingStatus = null) }, doors { copy(centralLockingStatus = "0") },
            doors { copy(doorLockStatusDriver = "0") }, doors { copy(doorLockStatusPassenger = null) },
            doors { copy(doorLockStatusDriverRear = "2") }, doors { copy(doorLockStatusPassengerRear = "0") },
            doors { copy(doorOpenStatusDriver = "1") }, doors { copy(doorOpenStatusPassenger = null) },
            doors { copy(doorOpenStatusDriverRear = "unknown") }, doors { copy(doorOpenStatusPassengerRear = "1") },
        )) {
            assertFalse(check.state(Stage.CHECK, key, invalid, true, now, 2000).confirmsApproach)
            assertFalse(final(invalid).confirmsApproach)
        }
    }

    @Test fun aLockedApproachWorksWithoutCloudButCloudAloneCannotAuthorizeIt() {
        val entry = bluetooth(age = 41_262)
        val check = approach(entry)
        for (cached in listOf(null, report(at = now - 26_422), report(locked = "0", at = now - 45_000),
                report(speed = 2, at = now - 90_000), report(at = null), report(speed = null, engine = null),
                report(locked = "0").copy(vin = "other"), report().copy(error = "timeout"))) {
            assertEquals(State.BLE_LOCKED, check.state(Stage.CHECK, entry, cached, true, now, 2000))
        }
        assertEquals(State.UNAVAILABLE, check.state(Stage.CHECK, null, report(), true, now, 2000))
        assertEquals(State.INCOMPLETE, check.state(Stage.CHECK, bluetooth(null), report(), true, now, 2000))
        assertEquals(State.UNLOCKED, check.state(Stage.CHECK, bluetooth(false), report(), true, now, 2000))
        assertEquals(State.STALE, check.state(Stage.CHECK, bluetooth(age = -1), report(), true, now, 2000))
        assertEquals(State.STALE, check.state(Stage.CHECK, bluetooth(age = 60_001), report(), true, now, 2000))
    }

    @Test fun insideOrReconnectedCannotUseOldMovementOrAnIdenticalLockReading() {
        val entry = bluetooth()
        val result = approach(entry)
        assertEquals(State.BLE_LOCKED, result.state(Stage.CHECK, entry, null, true, now, 2000))
        fun final(latest: BluetoothEntryReport?, cached: VehicleSnapshot? = null, moving: Boolean = true,
                  tick: Long = 2100) = result.state(Stage.BEFORE_SEND, latest, cached, moving, now, tick)
        assertEquals(State.MOTION_BLOCKED, final(entry, moving = false))
        assertEquals(State.NO_APPROACH, final(bluetooth()))
        assertEquals(State.NO_APPROACH, final(entry, tick = 21_001))
        assertEquals(State.UNAVAILABLE, final(null))
        assertEquals(State.UNLOCKED, final(bluetooth(false)))
        assertEquals(State.INCOMPLETE, final(bluetooth(null)))
        assertEquals(State.UNLOCKED, final(entry, report(locked = "0", at = now - 2000)))
        assertEquals(State.DOOR_OPEN, final(entry, report(door = "1")))
        assertEquals(State.IN_USE, final(entry, report(speed = 1)))
        assertEquals(State.IN_USE, final(entry, report(engine = "engine-on")))
    }

    @Test fun nearOnlyWeakSpikeInterruptedMotionAndLongSamplingGapsAreNotApproaches() {
        val entry = bluetooth()
        for (gap in listOf(0L, 200L, 999L, 4501L)) {
            val path = ApproachPath()
            path.observe(0, now, entry, far = true, moving = true)
            path.observe(gap, now, entry, far = true, moving = true)
            path.observe(gap + 200, now, entry, far = false, moving = true)
            assertNull(path.take())
        }
        val path = ApproachPath()
        repeat(20) { path.observe(it * 200L, now, entry, far = false, moving = true) }
        assertEquals(State.NO_APPROACH, ApproachVehicleCheck(vin, path.take())
            .state(Stage.CHECK, entry, report(), true, now, 4000))
        path.observe(5000, now, entry, far = true, moving = true)
        path.observe(6200, now, entry, far = true, moving = true)
        path.observe(6300, now, entry, far = false, moving = false)
        assertNull(path.take())
    }

    @Test fun replay009At185634WithOnlyTheRecordedSamples() {
        // Elapsed ms from motion wake, raw RSSI and filtered RSSI. Omit the
        // cached -95 on wake. There are just two live readings before the door.
        val trace = listOf(
            Triple(3001, -72, -80), Triple(6002, -74, -76), Triple(6204, -56, -64),
            Triple(6406, -56, -59), Triple(6607, -59, -59), Triple(6809, -59, -59),
            Triple(7012, -58, -58), Triple(7214, -57, -57), Triple(7416, -59, -58),
        )
        val first = bluetooth(age = 291_325)
        val cloud = report(at = now - 322_690)
        for (samples in listOf(trace, trace.drop(1))) {
            val path = ApproachPath()
            val arrival = ApproachArrival()
            val permitted = mutableListOf<Int>()
            for ((time, raw, filtered) in samples) {
                val tick = time.toLong()
                val entry = if (time < 5994) first else first.copy(
                    receivedAtMs = now + if (time < 6596) 5994 else 6596,
                    lock = BluetoothLockReading(true, now + if (time < 6596) 4675 else 5675),
                )
                val far = maxOf(raw, filtered) <= -75
                val near = minOf(raw, filtered) >= -65 + path.doorOffsetDb
                path.observe(tick, now + tick, entry, far, moving = true, near = near,
                    withinEdge = maxOf(raw, filtered) <= -75 + ApproachPath.EDGE_DB)
                if (arrival.sample(tick, near, far, eligible = true, blocked = false)) {
                    val check = ApproachVehicleCheck(vin, path.take())
                    val state = check.state(Stage.CHECK, entry, cloud, true, now + tick, tick)
                    if (arrival.permitsUnlock(vin, state)) permitted += time
                }
            }
            assertEquals(if (samples == trace) listOf(7416) else emptyList<Int>(), permitted)
        }
    }

    @Test fun replay009ApproachWithChangeOnlyStatusAndOlderCloudReport() {
        // Measured raw and smoothed pairs with elapsed times. This log predates
        // Bluetooth lock logging, so exercise each possible lock interpretation.
        val trace = listOf(
            Triple(5306, -84, -84), Triple(8310, -82, -83), Triple(11314, -80, -82),
            Triple(33516, -88, -85), Triple(36518, -63, -72), Triple(36720, -66, -68),
            Triple(36923, -71, -69), Triple(37125, -74, -72), Triple(37326, -77, -75),
            Triple(37529, -81, -78), Triple(37731, -79, -78), Triple(37934, -76, -77),
            Triple(38136, -77, -77), Triple(38338, -78, -77), Triple(38541, -76, -76),
            Triple(38742, -73, -74), Triple(38944, -74, -74), Triple(39146, -72, -72),
            Triple(39346, -69, -70), Triple(39547, -68, -69), Triple(39750, -67, -67),
            Triple(39952, -64, -65), Triple(40155, -62, -63), Triple(40357, -60, -61),
            Triple(40559, -63, -62), Triple(40761, -63, -62), Triple(40964, -64, -63),
            Triple(41166, -62, -62), Triple(41368, -63, -62),
        )
        for (locked in listOf(true, false, null)) {
            val entry = bluetooth(locked, age = 298)
            val path = ApproachPath()
            val arrival = ApproachArrival().apply { onDeparture() }
            val permitted = mutableListOf<Int>()
            for ((time, raw, filtered) in trace) {
                val tick = time.toLong()
                val far = raw <= -75 && filtered <= -75
                path.observe(tick, now + time, entry, far, moving = true)
                if (arrival.sample(tick, raw >= -65 && filtered >= -65, far, true, false)) {
                    val check = ApproachVehicleCheck(vin, path.take())
                    val cached = report(at = now + time - 26_422)
                    if (arrival.permitsUnlock(vin, check.state(Stage.CHECK, entry, cached, true, now + time, tick)))
                        permitted.add(time)
                }
            }
            assertEquals(if (locked == true) listOf(40964) else emptyList<Int>(), permitted)
            assertNull(path.take())
        }
    }

    @Test fun enteringWithAnotherKeyThenRelockingInsideDoesNotFinishTheWalkToTheCar() {
        val path = ApproachPath()
        val arrival = ApproachArrival()
        // Reproduce the 009 signal pattern with simulated entry during the walk.
        // The phone is still reporting MOVING, the dashboard still says locked.
        val original = bluetooth(age = 0)
        fun sample(time: Long, entry: BluetoothEntryReport, raw: Int, filtered: Int): State? {
            val far = raw <= -75 && filtered <= -75
            val near = raw >= -65 && filtered >= -65
            path.observe(time, now + time, entry, far, moving = true, near = near)
            if (!arrival.sample(time, near, far, true, false)) return null
            val cloud = approachReport(vin, now + time, 1000)
            return ApproachVehicleCheck(vin, path.take()).state(Stage.CHECK, entry, cloud, true, now + time, time)
        }
        assertNull(sample(4140, original, -92, -92))
        assertNull(sample(7144, original, -95, -93))
        assertNull(sample(16158, original, -80, -81))
        assertNull(sample(19160, bluetooth(false), -78, -80))
        val relocked = BluetoothEntryReport(now + 19_700, false, true, false, true,
            BluetoothLockReading(true, now + 19_000))
        assertNull(sample(22163, relocked, -73, -75))
        assertNull(sample(27612, relocked, -63, -65))
        val decision = checkNotNull(sample(28621, relocked, -59, -58))
        assertEquals(State.NO_APPROACH, decision)
        assertFalse(arrival.permitsUnlock(vin, decision))
        assertNull(sample(30000, relocked, -52, -54))
    }

    @Test fun departureRequiresAConfirmedParkedUnlockedCarFromTheNewLookup() {
        val parked = report(locked = "0", at = now - 27_000)
        assertEquals(State.UNLOCKED, ApproachVehicleCheck.departureState(vin, parked, parked, now))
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
        val approach = lookup.start(target) { it.report = unlocked }
        assertSame(unlocked, lookup.result(approach))
        now += 600
        val locked = report()
        val departure = lookup.start(target, forKeyAction = true) { it.report = locked }
        assertNotSame(approach, departure)
        assertSame(departure, lookup.start(target, forKeyAction = true) { error("duplicate read") })
        val response = lookup.result(departure)
        assertEquals(State.PARKED_LOCKED, ApproachVehicleCheck.departureState(vin, response, locked, now))
        assertNull(lookup.result(approach))
    }

    @Test fun anApproachFromBeforeTheHomeDepartureCheckCannotOverrideTheTrip() {
        val arrival = ApproachArrival()
        assertFalse(arrival.sample(0, true, false, true, false))
        assertTrue(arrival.sample(1000, true, false, true, false))
        arrival.onTripFromHome(vin, 1_000L)
        assertFalse(arrival.permitsUnlock(vin, State.BLE_LOCKED))
    }

    @Test fun skippedArrivalRequiresDepartureAndAStableReturnEvenIfTheCarLocksMeanwhile() {
        for (reason in State.entries.filterNot { it.confirmsApproach }) {
            val arrival = ApproachArrival()
            fun near(at: Long) = arrival.sample(at, near = true, far = false, eligible = true, blocked = false)
            assertFalse(near(-1_000L))
            assertTrue(near(0L))
            assertFalse(arrival.permitsUnlock(vin, reason))
            assertFalse(arrival.unlockedByApproach)
            assertFalse(arrival.waitingForDeparture)
            assertFalse(arrival.onVehicleLocked(vin, 500L, 500L, manual = false))
            assertFalse(arrival.permitsUnlock(vin, State.BLE_LOCKED))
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
            assertTrue(arrival.permitsUnlock(vin, State.BLE_LOCKED))
        }
    }

    @Test fun aSustainedDisconnectAllowsTheNextApproach() {
        val arrival = ApproachArrival()
        assertFalse(arrival.permitsUnlock(vin, State.UNAVAILABLE))
        arrival.onAuthenticatedDrop(vin, 100L, 5_000L)
        arrival.onAuthenticatedLink(vin, 6_000L)
        assertFalse(arrival.sample(6_000L, true, false, true, false))
        assertTrue(arrival.sample(7_000L, true, false, true, false))
        assertTrue(arrival.permitsUnlock(vin, State.BLE_LOCKED))
    }

    @Test fun aLateZoneCheckCannotOverrideDepartureOrAnExclusion() = runBlocking {
        for (exclusion in listOf(true, false)) {
            val command = ApproachUnlock()
            val reply = CompletableDeferred<Unit>()
            val entry = bluetooth()
            val check = approach(entry)
            val arrival = ApproachArrival()
            var writes = 0
            command.start(this) {
                assertTrue(arrival.permitsUnlock(vin, check.state(Stage.CHECK, entry, null, true, now, 2000)))
                reply.await()
                if (command.stillNear && arrival.permitsUnlock(vin,
                        check.state(Stage.BEFORE_SEND, entry, null, true, now, 2200))) writes++
            }
            yield()
            if (exclusion) command.cancel() else command.leaveRange()
            reply.complete(Unit)
            yield()
            assertEquals(0, writes)
        }
    }
}
