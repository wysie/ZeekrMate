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
        // On the same uninterrupted locked session, a long pause does not expire approach evidence.
        assertEquals(State.CLOUD_LOCKED, result(entry, tick = 21_001))
        assertFalse(approach(entry).state(Stage.CHECK, entry, cached, true, now, 2000).confirmsApproach)
        val trip = ApproachArrival().apply { onTripFromHome(vin, 1_000) }
        assertFalse(trip.permitsUnlock(vin, result(entry)))
    }

    @Test fun onlyCompleteCurrentStationaryReportsCanConfirmStaleBluetooth() {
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
            null, report(at = null), report(), approachReport(vin, now, -16_000),
            approachReport("other", now, 1000), approachReport(vin, now, 1000).copy(error = "timeout"),
            approachReport(vin, now, 1000, speed = null), approachReport(vin, now, 1000, speed = -1),
            approachReport(vin, now, 1000, speed = 1),
            approachReport(vin, now, 1000, speed = null, engine = "engine-running"),
            approachReport(vin, now, 1000, speed = 2, engine = "engine-on"),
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

    @Test fun zeroSpeedWorksWithAnyPowerStateOnBothLockSources() {
        for ((age, expected) in listOf(2_000L to State.BLE_LOCKED, 90_000L to State.CLOUD_LOCKED)) {
            val key = bluetooth(age = age)
            val check = approach(key, atDoor = true)
            for (power in listOf("engine-running", "engine-on", "engine-off", "standby", null)) {
                val stopped = approachReport(vin, now, 500, engine = power)
                for (stage in Stage.entries) {
                    assertEquals(expected, check.state(stage, key, stopped, true, now, 2000))
                }
                val moving = approachReport(vin, now, 500, speed = 1, engine = power)
                assertEquals(State.IN_USE, check.state(Stage.BEFORE_SEND, key, moving, true, now, 2000))
            }
        }
    }

    @Test fun anInvalidZeroIsNotAConfirmedStop() {
        val key = bluetooth()
        val check = approach(key, atDoor = true)
        val snapshot = report(engine = "engine-running")
        val status = requireNotNull(snapshot.status)
        for (flag in listOf("false", "0", "INVALID")) {
            val invalid = snapshot.copy(status = status.copy(
                basicVehicleStatus = requireNotNull(status.basicVehicleStatus).copy(speedValidity = flag)
            ))
            assertEquals(State.WAITING_FOR_STATUS, check.state(Stage.CHECK, key, invalid, true, now, 2000))
            assertEquals(State.STALE, check.state(Stage.BEFORE_SEND, key, invalid, true, now, 2000))
        }
    }

    @Test fun freshBluetoothWorksOfflineAndStillRespectsRecentContradictions() {
        val entry = bluetooth(age = 41_262)
        val check = approach(entry, atDoor = true)
        // Fresh BLE lock works offline, with stale cloud snapshots, or with parked/stopped cloud reports.
        for (cached in listOf(
            null,
            report(at = now - 26_422),
            report(locked = "0", at = now - 45_000),
            report(speed = 2, at = now - 90_000),
            report(at = null),
            report(speed = null),
            report(at = now + 20_000),
            report(locked = "0").copy(vin = "other"),
            report().copy(error = "timeout"),
        )) {
            assertEquals(State.BLE_LOCKED, check.state(Stage.CHECK, entry, cached, true, now, 2000))
            assertEquals(State.BLE_LOCKED, check.state(Stage.BEFORE_SEND, entry, cached, true, now, 2000))
        }
        // Recent powered-on car without valid speed==0 or recent negative/invalid speed still blocks unlock.
        for (cached in listOf(
            report(speed = null, engine = "engine-running"),
            report(speed = null, engine = "engine-running").copy(error = "timeout"),
            report(speed = -1),
        )) {
            assertEquals(State.WAITING_FOR_STATUS, check.state(Stage.CHECK, entry, cached, true, now, 2000))
            assertEquals(State.STALE, check.state(Stage.BEFORE_SEND, entry, cached, true, now, 2000))
        }
        // Recent credible movement or open/unlocked contradiction survives a failed refresh.
        val moving = report(speed = 8, engine = "engine-running")
        assertEquals(State.IN_USE, check.state(Stage.CHECK, entry, moving.copy(error = "timeout"), true, now, 2000))
        assertEquals(State.IN_USE, check.state(Stage.BEFORE_SEND, entry, moving.copy(error = "timeout"), true, now, 2000))
        val unbrakedMotion = report(speed = 8, engine = "engine-off")
        assertEquals(State.IN_USE, check.state(Stage.CHECK, entry, unbrakedMotion.copy(error = "timeout"), true, now, 2000))
        assertEquals(State.DOOR_OPEN, check.state(Stage.CHECK, entry, report(door = "1").copy(error = "timeout"), true, now, 2000))
        assertEquals(State.UNLOCKED, check.state(Stage.CHECK, entry, report(locked = "0").copy(error = "timeout"), true, now, 2000))
        // Parked 009 artifact (speed=8 with engine-off and electric park brake engaged) does not block fresh BLE.
        val parkedArtifact = approachReport(vin, now, 1_000, speed = 8, engine = "engine-off") {
            copy(electricParkBrakeStatus = "1")
        }
        assertEquals(State.BLE_LOCKED, check.state(Stage.CHECK, entry, parkedArtifact, true, now, 2000))
        assertEquals(State.BLE_LOCKED, check.state(Stage.BEFORE_SEND, entry, parkedArtifact, true, now, 2000))
        // Explicitly valid positive speed still blocks even with engine-off and park brake.
        val parkedArtifactStatus = requireNotNull(parkedArtifact.status)
        for (flag in listOf("1", "true", "VALID")) {
            val explicitlyValid = parkedArtifact.copy(status = parkedArtifactStatus.copy(
                basicVehicleStatus = requireNotNull(parkedArtifactStatus.basicVehicleStatus).copy(
                    speed = 55, speedValidity = flag, speedUnit = "km/h",
                ),
            ))
            assertEquals(State.IN_USE, check.state(Stage.CHECK, entry, explicitlyValid, true, now, 2000))
            assertEquals(State.IN_USE, check.state(Stage.BEFORE_SEND, entry, explicitlyValid, true, now, 2000))
        }
        // Engine running with park brake still counts as credible movement.
        val runningWithBrake = approachReport(vin, now, 1_000, speed = 8, engine = "engine-running") {
            copy(electricParkBrakeStatus = "1")
        }
        assertEquals(State.IN_USE, check.state(Stage.CHECK, entry, runningWithBrake, true, now, 2000))
        assertEquals(State.INCOMPLETE, check.state(Stage.CHECK, entry, approachReport(vin, now, 0) {
            copy(doorLockStatusPassenger = "0")
        }, true, now, 2000))
        assertEquals(State.UNAVAILABLE, check.state(Stage.CHECK, null, report(), true, now, 2000))
        assertEquals(State.INCOMPLETE, check.state(Stage.CHECK, bluetooth(null), report(), true, now, 2000))
        assertEquals(State.UNLOCKED, check.state(Stage.CHECK, bluetooth(false), report(), true, now, 2000))
        assertEquals(State.STALE, check.state(Stage.CHECK, bluetooth(age = -16_000), report(), true, now, 2000))
        assertEquals(State.STALE, check.state(Stage.CHECK, bluetooth(age = 60_001), report(), true, now, 2000))
    }

    @Test fun insideOrReconnectedCannotUseOldMovementOrAnIdenticalLockReading() {
        val entry = bluetooth()
        val result = approach(entry, atDoor = true)
        assertEquals(State.BLE_LOCKED, result.state(Stage.CHECK, entry, report(), true, now, 2000))
        fun final(latest: BluetoothEntryReport?, cached: VehicleSnapshot? = null, moving: Boolean = true,
                  tick: Long = 2100) = result.state(Stage.BEFORE_SEND, latest, cached, moving, now, tick)
        assertEquals(State.MOTION_BLOCKED, final(entry, moving = false))
        assertEquals(State.NO_APPROACH, final(bluetooth()))
        // Same uninterrupted locked session retains approach evidence even after > 20 s pause.
        assertEquals(State.BLE_LOCKED, final(entry, tick = 21_001))
        assertEquals(State.UNAVAILABLE, final(null))
        assertEquals(State.UNLOCKED, final(bluetooth(false)))
        assertEquals(State.INCOMPLETE, final(bluetooth(null)))
        assertEquals(State.UNLOCKED, final(entry, report(locked = "0", at = now - 2000)))
        assertEquals(State.DOOR_OPEN, final(entry, report(door = "1")))
        assertEquals(State.IN_USE, final(entry, report(speed = 1)))
        assertEquals(State.BLE_LOCKED, final(entry, report(engine = "engine-on")))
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
        // Going STILL preserves already-established evidence on the same locked session,
        // while a new session or unlock immediately clears it.
        path.observe(6300, now, entry, far = false, moving = false)
        assertNotNull(path.current())
        path.observe(6400, now, bluetooth(false), far = false, moving = false)
        assertNull(path.take())
    }

    @Test fun december23At133920FirstCrossingStartsOneCheckBeforeTheManualUnlock() {
        // The key reported locked at 13:38:17. The user tapped the widget at
        // 13:39:29.746. Only the signal and Bluetooth times are from the trace.
        val key = bluetooth(age = 42_742)
        val path = ApproachPath()
        val arrival = ApproachArrival()
        val checks = mutableListOf<Long>()
        val readings = listOf(
            Triple(7_479L, -90, -91), Triple(10_483L, -87, -88), Triple(13_486L, -85, -87),
            Triple(16_488L, -74, -79), Triple(19_491L, -69, -73), Triple(19_692L, -67, -69),
            Triple(19_894L, -69, -69), Triple(20_096L, -71, -70), Triple(20_298L, -66, -67),
            Triple(20_500L, -64, -65), Triple(20_702L, -65, -65), Triple(20_905L, -67, -66),
            Triple(21_107L, -68, -67), Triple(26_974L, -59, -62),
        )
        for ((tick, raw, filtered) in readings) {
            val near = filtered >= -65
            path.observe(tick, now + tick, key, maxOf(raw, filtered) <= -72, moving = tick < 23_824, near = near)
            if (!arrival.sample(tick, near, filtered <= -75, eligible = true, blocked = false)) continue
            checks += tick
            val check = ApproachVehicleCheck(vin, path.take())
            assertEquals(State.WAITING_FOR_STATUS, check.state(Stage.CHECK, key, null, true, now + tick, tick))
            val parked = approachReport(vin, now + tick, 500)
            assertEquals(State.CLOUD_LOCKED, check.state(Stage.RECHECK, key, parked, true, now + tick, tick))
        }
        assertEquals(listOf(20_500L), checks)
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
        val cloud = report(at = now - 5_000) // simulate a recently parked car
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
                val near = filtered >= -65
                path.observe(tick, now + tick, entry, far = maxOf(raw, filtered) <= -72, moving = true, near = near)
                if (arrival.sample(tick, near, far, eligible = true, blocked = false)) {
                    val check = ApproachVehicleCheck(vin, path.take())
                    val state = check.state(Stage.CHECK, entry, cloud, true, now + tick, tick)
                    if (arrival.permitsUnlock(vin, state)) permitted += time
                }
            }
            assertEquals(if (samples == trace) listOf(6204) else emptyList<Int>(), permitted)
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
                path.observe(tick, now + time, entry, far, moving = true, near = filtered >= -65)
                if (arrival.sample(tick, filtered >= -65, far, true, false)) {
                    val check = ApproachVehicleCheck(vin, path.take())
                    val cached = report(at = now + time - 26_422)
                    if (arrival.permitsUnlock(vin, check.state(Stage.CHECK, entry, cached, true, now + time, tick)))
                        permitted.add(time)
                }
            }
            assertEquals(if (locked == true) listOf(39952) else emptyList<Int>(), permitted)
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
        val decision = checkNotNull(sample(27612, relocked, -63, -65))
        assertNull(sample(28621, relocked, -59, -58))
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
            report(locked = "0", engine = "engine-running") to State.IN_USE,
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
        assertTrue(arrival.sample(1000, true, false, true, false))
        arrival.onTripFromHome(vin, 1_000L)
        assertFalse(arrival.permitsUnlock(vin, State.BLE_LOCKED))
    }

    @Test fun skippedArrivalRequiresDepartureEvenIfTheCarLocksMeanwhile() {
        for (reason in State.entries.filterNot { it.confirmsApproach }) {
            val arrival = ApproachArrival()
            fun near(at: Long) = arrival.sample(at, near = true, far = false, eligible = true, blocked = false)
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
            assertTrue(near(12_000L))
            assertTrue(arrival.permitsUnlock(vin, State.BLE_LOCKED))
        }
    }

    @Test fun aSustainedDisconnectAllowsTheNextApproach() {
        val arrival = ApproachArrival()
        assertFalse(arrival.permitsUnlock(vin, State.UNAVAILABLE))
        arrival.onAuthenticatedDrop(vin, 100L, 5_000L)
        arrival.onAuthenticatedLink(vin, 6_000L)
        assertTrue(arrival.sample(7_000L, true, false, true, false))
        assertTrue(arrival.permitsUnlock(vin, State.BLE_LOCKED))
    }

    @Test fun aLateZoneCheckCannotOverrideDepartureOrAnExclusion() = runBlocking {
        for (exclusion in listOf(true, false)) {
            val command = ApproachUnlock()
            val reply = CompletableDeferred<Unit>()
            val entry = bluetooth()
            val check = approach(entry, atDoor = true)
            val arrival = ApproachArrival()
            var writes = 0
            command.start(this) {
                assertTrue(arrival.permitsUnlock(vin, check.state(Stage.CHECK, entry, report(), true, now, 2000)))
                reply.await()
                if (command.stillNear && arrival.permitsUnlock(vin,
                        check.state(Stage.BEFORE_SEND, entry, report(), true, now, 2200))) writes++
            }
            yield()
            if (exclusion) command.cancel() else command.leaveRange()
            reply.complete(Unit)
            yield()
            assertEquals(0, writes)
        }
    }

    @Test fun sleepingParkedCarCanConfirmContinuousFreshBleSession() {
        // Connect at t=-121s with fresh BLE lock (age 2.1s on receipt), stay silently connected
        // until now (bleReportAgeMs = 123_050), then live cloud GET returns sleeping parked 009.
        val receivedAt = now - 120_919L
        val entry = BluetoothEntryReport(
            receivedAtMs = receivedAt,
            approachSwitch = false, automaticUnlock = true,
            walkAwaySwitch = false, automaticLock = true,
            lock = BluetoothLockReading(true, receivedAt - 2_131L),
        )
        val check = approach(entry, atDoor = true)
        fun sleeping(
            age: Long = 208_742L,
            checkedAge: Long = 100L,
            engine: String? = "engine-off",
            speed: Int? = 0,
            doors: DrivingSafetyStatusVo.() -> DrivingSafetyStatusVo = { copy(electricParkBrakeStatus = "1") },
        ) = approachReport(vin, now, age, speed = speed, engine = engine, doors = doors)
            .copy(checkedAt = now - checkedAge)

        assertEquals(
            State.CLOUD_LOCKED,
            check.state(Stage.RECHECK, entry, sleeping(), true, now, 2000, waitingSince = now - 200, bleLockedThroughout = true),
        )
        assertEquals(
            State.CLOUD_LOCKED,
            check.state(Stage.BEFORE_SEND, entry, sleeping(), true, now, 2000, waitingSince = now - 200, bleLockedThroughout = true),
        )
        // Must NOT confirm if BLE wasn't continuously locked, wasn't fresh on receipt, check is stale/pre-wait,
        // park brake/engine/doors aren't fully parked & locked, or recent motion occurred.
        assertEquals(
            State.STALE,
            check.state(Stage.BEFORE_SEND, entry, sleeping(), true, now, 2000, bleLockedThroughout = false),
        )
        val staleOnReceipt = bluetooth(age = 123_050)
        assertEquals(
            State.STALE,
            approach(staleOnReceipt, atDoor = true)
                .state(Stage.BEFORE_SEND, staleOnReceipt, sleeping(), true, now, 2000, bleLockedThroughout = true),
        )
        assertEquals(
            State.BLE_LOCKED,
            check.state(Stage.CHECK, entry, sleeping(checkedAge = 16_000), true, now, 2000, bleLockedThroughout = true),
        )
        assertEquals(
            State.WAITING_FOR_STATUS,
            check.state(Stage.RECHECK, entry, sleeping(checkedAge = 500), true, now, 2000, waitingSince = now - 200, bleLockedThroughout = true),
        )
        // A contradicting recent cloud reading (e.g., powered-on or unlocked) still overrides
        // the offline continuous-BLE fast path.
        assertEquals(
            State.WAITING_FOR_STATUS,
            check.state(
                Stage.CHECK,
                entry,
                approachReport(vin, now, age = 500, speed = null, engine = "engine-running"),
                true, now, 2000, bleLockedThroughout = true,
            ),
        )
        for (invalid in listOf(
            sleeping().copy(error = "timeout"),
            sleeping(doors = { copy(electricParkBrakeStatus = "0") }),
            sleeping(doors = { copy(electricParkBrakeStatus = null) }),
            sleeping(engine = "engine-on"),
            sleeping(speed = 1),
            sleeping(doors = { copy(electricParkBrakeStatus = "1", centralLockingStatus = "0") }),
            sleeping(doors = { copy(electricParkBrakeStatus = "1", doorLockStatusPassenger = "0") }),
            sleeping(doors = { copy(electricParkBrakeStatus = "1", doorOpenStatusDriver = "1") }),
        )) {
            assertFalse(
                check.state(Stage.BEFORE_SEND, entry, invalid, true, now, 2000, waitingSince = now - 200, bleLockedThroughout = true).confirmsApproach,
            )
        }
        assertEquals(
            State.IN_USE,
            check.state(Stage.BEFORE_SEND, entry, sleeping(), true, now, 2000, recentMotionAt = now - 5_000, bleLockedThroughout = true),
        )
    }

    @Test fun encounterEvidenceSurvivesDoorPauseAndRequiresPostResetConfirmation() {
        val entry = bluetooth(age = 2_000)
        val path = ApproachPath()
        path.observe(0, now - 7_000, entry, far = true, moving = true)
        path.observe(2_000, now - 5_000, entry, far = true, moving = true)
        path.pause(3_000)
        // Pausing 3.5 s (or 10 s) at the door preserves established encounter evidence on the same
        // uninterrupted locked period.
        path.observe(6_500, now, entry, far = false, moving = true, near = true)
        assertNotNull(path.current())
        assertTrue(path.current()!!.reachedDoor)
        // Cold post-reset reading initiates confirmation without authorizing entry alone;
        // the warmed-up follow-up reading confirms door proximity.
        assertFalse(path.observeDoorSignal(atDoor = true, far = false, coldPostReset = true))
        assertTrue(path.observeDoorSignal(atDoor = true, far = false, coldPostReset = false))
        // A different locked session resets the encounter.
        path.observe(7_000, now, bluetooth(age = 2_000), far = false, moving = true, near = true)
        assertNull(path.take())
    }

    @Test fun continuousLockedBleRejectsNewerCloudContradictionsPastSixtySeconds() {
        val receivedAt = now - 120_919L
        val entry = BluetoothEntryReport(
            receivedAtMs = receivedAt,
            approachSwitch = false, automaticUnlock = true,
            walkAwaySwitch = false, automaticLock = true,
            lock = BluetoothLockReading(true, receivedAt - 2_131L),
        )
        val check = approach(entry, atDoor = true)
        // Cloud report is > 60 s old (age = 90_000), so !recent, but NEWER than lock.reportedAtMs (123_050).
        fun newerCloud(
            engine: String? = "engine-off",
            speed: Int? = 0,
            doors: DrivingSafetyStatusVo.() -> DrivingSafetyStatusVo = { copy(electricParkBrakeStatus = "1") },
        ) = approachReport(vin, now, age = 90_000L, speed = speed, engine = engine, doors = doors)

        // Healthy parked/locked cloud report newer than BLE lock still confirms offline.
        assertEquals(
            State.BLE_LOCKED,
            check.state(Stage.CHECK, entry, newerCloud(), true, now, 2000, waitingSince = null, bleLockedThroughout = true),
        )
        // Any contradiction newer than the BLE lock must block continuousLockedBle even with waitingSince = null.
        for (invalid in listOf(
            newerCloud(engine = "engine-on"),
            newerCloud(speed = 1, doors = { copy(electricParkBrakeStatus = "0") }),
            newerCloud(doors = { copy(electricParkBrakeStatus = "0") }),
            newerCloud(doors = { copy(electricParkBrakeStatus = "1", centralLockingStatus = "0") }),
            newerCloud(doors = { copy(electricParkBrakeStatus = "1", doorLockStatusPassenger = "0") }),
            newerCloud(doors = { copy(electricParkBrakeStatus = "1", doorOpenStatusDriver = "1") }),
        )) {
            assertFalse(
                "Expected contradiction to reject offline unlock: $invalid",
                check.state(Stage.BEFORE_SEND, entry, invalid, true, now, 2000, waitingSince = null, bleLockedThroughout = true).confirmsApproach,
            )
        }
    }

    @Test fun departureStateDefersWhenAnyClosureIsOpenAndIgnoresParkedSpeedArtifact() {
        fun report(
            speed: Int? = 0,
            validity: String? = null,
            engine: String? = "engine-off",
            doors: DrivingSafetyStatusVo.() -> DrivingSafetyStatusVo = {
                copy(centralLockingStatus = "0", electricParkBrakeStatus = "1")
            },
        ): VehicleSnapshot {
            val base = approachReport(vin, now, age = 1_500L, speed = speed, engine = engine, doors = doors)
            val status = requireNotNull(base.status)
            return base.copy(status = status.copy(
                basicVehicleStatus = requireNotNull(status.basicVehicleStatus).copy(speedValidity = validity),
            ))
        }

        // Any open door, trunk, or hood must return DOOR_OPEN so walk-away waits instead of locking.
        for (openPanel in listOf<DrivingSafetyStatusVo.() -> DrivingSafetyStatusVo>(
            { copy(centralLockingStatus = "0", electricParkBrakeStatus = "1", doorOpenStatusDriver = "1") },
            { copy(centralLockingStatus = "0", electricParkBrakeStatus = "1", doorOpenStatusPassenger = "1") },
            { copy(centralLockingStatus = "0", electricParkBrakeStatus = "1", doorOpenStatusDriverRear = "1") },
            { copy(centralLockingStatus = "0", electricParkBrakeStatus = "1", doorOpenStatusPassengerRear = "1") },
            { copy(centralLockingStatus = "0", electricParkBrakeStatus = "1", trunkOpenStatus = "1") },
            { copy(centralLockingStatus = "0", electricParkBrakeStatus = "1", engineHoodOpenStatus = "1") },
        )) {
            val snap = report(doors = openPanel)
            assertEquals(State.DOOR_OPEN, ApproachVehicleCheck.departureState(vin, snap, snap, now))
        }

        // Parked 009 firmware artifact (speed=6, engine-off, parkBrake=1, speedValidity=null) -> UNLOCKED.
        val artifact = report(speed = 6, validity = null)
        assertEquals(State.UNLOCKED, ApproachVehicleCheck.departureState(vin, artifact, artifact, now))

        // Explicitly valid positive speed -> IN_USE; explicitly invalid speedValidity -> INCOMPLETE.
        val movingValid = report(speed = 6, validity = "valid")
        assertEquals(State.IN_USE, ApproachVehicleCheck.departureState(vin, movingValid, movingValid, now))
        val invalidSpeed = report(speed = 0, validity = "invalid")
        assertEquals(State.INCOMPLETE, ApproachVehicleCheck.departureState(vin, invalidSpeed, invalidSpeed, now))

        // Missing or negative speed must NOT qualify as parkedBrake artifact even with EPB="1".
        val missingSpeed = report(speed = null, validity = null)
        assertEquals(State.INCOMPLETE, ApproachVehicleCheck.departureState(vin, missingSpeed, missingSpeed, now))
        val negativeSpeed = report(speed = -1, validity = null)
        assertEquals(State.INCOMPLETE, ApproachVehicleCheck.departureState(vin, negativeSpeed, negativeSpeed, now))
    }

    @Test fun recentVehicleMotionIgnoresStaleStationarySnapshot() {
        val motion = RecentVehicleMotion()
        val movingSnap = approachReport(vin, now, age = 5_000L, speed = 15, engine = "engine-on")
        motion.observe(movingSnap, now)
        assertEquals(now - 5_000L, motion.recentMotionAt(vin, now))

        // Missing or negative speed with EPB="1" must not erase recent credible movement.
        val missingSpeed = approachReport(vin, now, age = 1_000L, speed = null, engine = "engine-off",
            doors = { copy(electricParkBrakeStatus = "1") })
        motion.observe(missingSpeed, now)
        assertEquals(now - 5_000L, motion.recentMotionAt(vin, now))

        // An expired (> 60 s old) stationary snapshot must not erase newer credible movement.
        val staleStationary = approachReport(vin, now, age = 90_000L, speed = 0, engine = "engine-off")
        motion.observe(staleStationary, now)
        assertEquals(now - 5_000L, motion.recentMotionAt(vin, now))

        // A newer valid stationary snapshot clears it cleanly.
        val freshStationary = approachReport(vin, now, age = 1_000L, speed = 0, engine = "engine-off")
        motion.observe(freshStationary, now)
        assertNull(motion.recentMotionAt(vin, now))
    }
}
