package com.openzeekr.app.ble

import android.content.Context
import android.os.SystemClock
import com.openzeekr.app.ble.MotionMonitor.Motion
import com.openzeekr.app.config.ConfigStore
import com.openzeekr.app.config.SecretsConfig
import com.openzeekr.app.net.model.AdditionalStatusVo
import com.openzeekr.app.net.model.BasicVehicleStatusVo
import com.openzeekr.app.net.model.DrivingSafetyStatusVo
import com.openzeekr.app.net.model.VehicleStatusBean
import com.openzeekr.app.remote.VehicleSnapshot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito.*

/** Exercise the real monitor, entry decoder and final permission callback on a virtual clock. */
@OptIn(ExperimentalCoroutinesApi::class)
class ApproachControllerTest {
    private val cfg = SecretsConfig(vin = "009", userId = "driver", accessToken = "fixture",
        proximityEnabled = true, calibNearRssi = -55, calibFarRssi = -75)
    private val settings = MutableStateFlow(cfg)
    private val link = MutableStateFlow(DkBleManager.State.SESSION_READY)
    private val motion = MutableStateFlow(Motion.MOVING)
    private val inVehicle = MutableStateFlow(false)
    private val home = MutableStateFlow(false)
    private val dashboard = MutableStateFlow<VehicleSnapshot?>(null)
    private var onStep: (() -> Unit)? = null
    private var probe = BluetoothEntryProbe().apply { authenticated() }
    private var signal = -81
    private var samples = 0
    private var zoneDelay = 0L
    private var zoneChecks = 0
    private val writes = mutableListOf<Long>()

    private fun reading(age: Long = 0, locks: Int = 0xaa, doors: Int = 0xaa) {
        val now = System.currentTimeMillis()
        probe.receive(DkPayload.wrap(1, ((now - age) / 1000).toInt(), ByteArray(16).apply {
            this[0] = doors.toByte()
            this[1] = locks.toByte()
            this[11] = if (locks == 0x55) 1 else 3
        }), now)
    }

    private fun exercise(initialAge: Long = 133_094, block: TestScope.(ProximityController) -> Unit) = runTest {
        val key = PassiveKeyTarget(cfg.userId, cfg.accountUuid, cfg.baseUrl, cfg.vin, "phone", "key")
        val store = mock(ConfigStore::class.java)
        doReturn(settings).`when`(store).config
        doAnswer { settings.value }.`when`(store).current()
        val radio = mock(DkBleManager::class.java)
        val session = mock(RealDkSession::class.java)
        doReturn(link).`when`(radio).state
        doReturn(session).`when`(radio).session
        doReturn(MutableStateFlow(true)).`when`(radio).adapterEnabled
        doReturn(key).`when`(radio).passiveKeyTarget(cfg)
        doAnswer { probe.reports }.`when`(radio).entryReportsFor(key, cfg)
        doAnswer { samples++; signal }.`when`(radio).pollRemoteRssi()
        doReturn(cfg.vin).`when`(session).establishedVin
        doAnswer { probe.walkAway }.`when`(session).walkAwayReadingsFor(key)
        doAnswer {
            if (it.getArgument<() -> Boolean>(2)()) {
                writes += currentTime
                ControlResult.CONFIRMED
            } else null
        }.`when`(session).unlockOnApproach(eq(cfg.vin) ?: cfg.vin, eq(1_500L), any<() -> Boolean>() ?: { false })
        val sensor = mock(MotionMonitor::class.java)
        doReturn(true).`when`(sensor).hasSource
        doReturn(motion).`when`(sensor).state
        doReturn(inVehicle).`when`(sensor).inVehicle
        doAnswer { onStep = it.getArgument(0); Unit }.`when`(sensor).onMovingEdge = any()
        val controller = ProximityController(mock(Context::class.java), store, mock(DkLockController::class.java),
            radio, sensor, this, parkedInside = home, proximitySnapshot = dashboard, parkedZone = {
                if (it == ProximityController.ParkingZoneCheck.APPROACH) {
                    zoneChecks++
                    delay(zoneDelay)
                }
                home.value
            })
        mockStatic(SystemClock::class.java).use { clock ->
            clock.`when`<Long> { SystemClock.elapsedRealtime() }.thenAnswer { currentTime + 10_000L }
            reading(age = initialAge)
            controller.start()
            try { block(controller) } finally { controller.stop() }
        }
    }

    // Far at 0 and 3s. Cross -65 dBm at 6.2s. Stop partway through the
    // one-second close dwell, as the 009 log did at 09:33:56.282.
    private fun TestScope.walkToDoor(stop: Boolean = true) {
        advanceTimeBy(6_000)
        signal = -61
        advanceTimeBy(400)
        if (stop) motion.value = Motion.STILL
        advanceTimeBy(800)
        runCurrent()
    }

    @Test fun replay009StopsAtDoorAndReceivesLockAfter7873ms() = exercise { controller ->
        // Start with the filtered -81 at 09:33:52.469. Replay the subsequent
        // signal readings at the controller's 200ms cadence without scheduler jitter.
        fun samples(vararg levels: Int) {
            for (level in levels) {
                signal = level
                advanceTimeBy(200)
            }
        }
        advanceTimeBy(3_000)
        samples(-76, -72, -67, -63)
        motion.value = Motion.STILL
        samples(-61, -61, -59, -59, -64)
        val reportAt = currentTime - 200 + 7_873
        advanceTimeBy(365)
        motion.value = Motion.MOVING
        checkNotNull(onStep).invoke()
        samples(-66, -70, -69, -72, -75, -74, -73, -71, -69, -67, -72, -67,
            -64, -63, -63, -65, -64, -65, -71, -67, -65, -63, -64, -66, -65)
        motion.value = Motion.STILL
        assertTrue(writes.isEmpty())
        advanceTimeBy(500)
        val idleSamples = samples
        assertFalse(controller.wakeLockNeeded.value)
        advanceTimeBy(reportAt - currentTime)
        assertEquals(idleSamples, samples)
        assertEquals(0, zoneChecks)
        // The old app slept through this report. Simulate still being at the
        // door when the updated monitor asks for a fresh distance reading.
        reading()
        runCurrent()
        assertTrue(writes.isEmpty()) // first RSSI callback may predate the wait
        advanceTimeBy(500)
        assertEquals(listOf(reportAt + 200), writes)
        assertEquals(1, zoneChecks)
        assertTrue(controller.isUnlocked)
        reading()
        advanceTimeBy(4_000)
        assertEquals(1, writes.size)
    }

    @Test fun freshLockNeedsNoWait() = exercise(initialAge = 2_000) {
        walkToDoor()
        assertEquals(listOf(7_200L), writes)
    }

    @Test fun tenSecondsIsOneDeadlineEvenAfterAnOlderPacket() = exercise {
        walkToDoor()
        advanceTimeBy(6_000)
        reading(age = 30_000)
        advanceTimeBy(4_001)
        reading()
        advanceTimeBy(2_000)
        assertEquals(0, zoneChecks)
        assertTrue(writes.isEmpty())
    }

    @Test fun slowZoneLookupCannotExtendTheWindow() = exercise {
        walkToDoor()
        zoneDelay = 3_000
        advanceTimeBy(8_000)
        reading()
        advanceTimeBy(4_000)
        assertEquals(1, zoneChecks)
        assertTrue(writes.isEmpty())
    }

    @Test fun lastNearReadingCannotAuthorizeAnUnlockWhenTheNewSignalIsWeak() = exercise {
        walkToDoor()
        advanceTimeBy(7_873)
        reading()
        runCurrent()
        signal = -88
        advanceTimeBy(3_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun latePacketLeavesNoTimeToVerifyProximity() = exercise {
        walkToDoor()
        advanceTimeBy(9_950)
        reading()
        advanceTimeBy(3_000)
        assertEquals(0, zoneChecks)
        assertTrue(writes.isEmpty())
    }

    @Test fun manualLockAtDoorSupersedesDelayedUnlock() = exercise { controller ->
        walkToDoor()
        advanceTimeBy(1_000)
        controller.onVehicleLocked(cfg.vin, System.currentTimeMillis(), manual = true)
        reading()
        advanceTimeBy(3_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun stoppingBeforeFirstNearSampleDoesNotQualify() = exercise {
        advanceTimeBy(6_000)
        signal = -61
        motion.value = Motion.STILL
        advanceTimeBy(1_000)
        reading()
        advanceTimeBy(2_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun standingAtTheDoorWithoutAnApproachNeverQualifies() = exercise {
        signal = -56
        advanceTimeBy(2_000)
        reading()
        advanceTimeBy(3_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun movingAwayCancelsTheWaitEvenIfThePhoneComesCloseAgain() = exercise {
        walkToDoor(stop = false)
        signal = -95
        advanceTimeBy(400)
        signal = -55
        reading()
        advanceTimeBy(3_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun enteringAndRelockingBetweenSamplesBreaksTheWalk() = exercise {
        walkToDoor()
        reading(locks = 0x55)
        reading()
        advanceTimeBy(3_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun openDoorEvenBrieflyBreaksTheWalk() = exercise {
        walkToDoor()
        reading(doors = 0xa9)
        reading()
        advanceTimeBy(3_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun reconnectWithSameKeyCannotReuseTheWalk() = exercise {
        walkToDoor()
        probe.close()
        probe = BluetoothEntryProbe().apply { authenticated() }
        reading()
        advanceTimeBy(2_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun vehicleMotionCancelsEvenIfThePhoneThenStops() = exercise {
        walkToDoor()
        inVehicle.value = true
        runCurrent()
        inVehicle.value = false
        reading()
        advanceTimeBy(2_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun newerDashboardDoorEventCancelsEvenIfTheCarThenRelocks() = exercise {
        walkToDoor()
        dashboard.value = VehicleSnapshot(cfg.vin, VehicleStatusBean(updateTime = System.currentTimeMillis(),
            basicVehicleStatus = BasicVehicleStatusVo(speed = 0, engineStatus = "engine-off"),
            additionalVehicleStatus = AdditionalStatusVo(drivingSafetyStatus =
                DrivingSafetyStatusVo(doorOpenStatusDriver = "1"))))
        runCurrent()
        dashboard.value = null
        reading()
        advanceTimeBy(2_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun turningOffPhoneUnlockCancelsTheWait() = exercise {
        walkToDoor()
        settings.value = cfg.copy(autoUnlockOnApproach = false)
        runCurrent()
        settings.value = cfg
        reading()
        advanceTimeBy(2_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun enteringAnExclusionCancelsTheWait() = exercise {
        walkToDoor()
        home.value = true
        runCurrent()
        reading()
        advanceTimeBy(2_000)
        assertTrue(writes.isEmpty())
    }
}
