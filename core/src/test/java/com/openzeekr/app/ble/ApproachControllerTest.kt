package com.openzeekr.app.ble

import android.content.Context
import kotlinx.coroutines.flow.first
import android.os.SystemClock
import com.openzeekr.app.ble.MotionMonitor.Motion
import com.openzeekr.app.config.ConfigStore
import com.openzeekr.app.config.SecretsConfig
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
    private var signal: Int? = -81
    private var bufferedRadio = false
    private var lastStepAtMs = 0L
    private var resets = 0
    private var passive = false
    private val fallbackLocks = mutableListOf<String>()
    private var samples = 0
    private var idleChecks = 0
    private val presence = MutableStateFlow(false)
    private val key = PassiveKeyTarget(cfg.userId, cfg.accountUuid, cfg.baseUrl, cfg.vin, "phone", "key")
    private var zoneDelay = 0L
    private var zoneChecks = 0
    private var statusReads = 0
    private var readStatus: suspend () -> VehicleSnapshot? = { null }
    private var beforeWrite: () -> Unit = {}
    private val writes = mutableListOf<Long>()

    private fun parkedReport(age: Long = 14_920, speed: Int = 0) =
        approachReport(cfg.vin, System.currentTimeMillis(), age, speed)

    private fun reading(age: Long = 0, locks: Int = 0xaa, doors: Int = 0xaa) {
        val now = System.currentTimeMillis()
        probe.receive(DkPayload.wrap(1, ((now - age) / 1000).toInt(), ByteArray(16).apply {
            this[0] = doors.toByte()
            this[1] = locks.toByte()
            this[11] = if (locks == 0x55) 1 else 3
        }), now)
    }

    private fun exercise(initialAge: Long = 133_094, block: suspend TestScope.(ProximityController) -> Unit) = runTest {
        val store = mock(ConfigStore::class.java)
        doReturn(settings).`when`(store).config
        doAnswer { settings.value }.`when`(store).current()
        val radio = mock(DkBleManager::class.java)
        val session = mock(RealDkSession::class.java)
        doReturn(link).`when`(radio).state
        doReturn(presence).`when`(radio).presence
        doAnswer { presence.value }.`when`(radio).carInRange
        doAnswer { idleChecks++; true }.`when`(radio).hasCredential
        doAnswer { resets++; link.value = DkBleManager.State.IDLE; Unit }.`when`(radio).disconnect()
        doReturn(session).`when`(radio).session
        doReturn(MutableStateFlow(true)).`when`(radio).adapterEnabled
        doReturn(key).`when`(radio).passiveKeyTarget(cfg)
        doAnswer { probe.reports }.`when`(radio).entryReportsFor(key, cfg)
        var previous: Int? = null
        doAnswer {
            samples++
            if (bufferedRadio) previous.also { previous = signal } else signal
        }.`when`(radio).pollRemoteRssi()
        doReturn(cfg.vin).`when`(session).establishedVin
        doAnswer { probe.walkAway }.`when`(session).walkAwayReadingsFor(key)
        doAnswer {
            beforeWrite()
            if (it.getArgument<() -> Boolean>(2)()) {
                writes += currentTime
                ControlResult.CONFIRMED
            } else null
        }.`when`(session).unlockOnApproach(eq(cfg.vin) ?: cfg.vin, eq(1_500L), any<() -> Boolean>() ?: { false })
        val sensor = mock(MotionMonitor::class.java)
        doReturn(true).`when`(sensor).hasSource
        doAnswer { passive }.`when`(sensor).requiresMotionFallback
        doAnswer { lastStepAtMs }.`when`(sensor).lastStepAtMs
        doReturn(motion).`when`(sensor).state
        doReturn(inVehicle).`when`(sensor).inVehicle
        doAnswer { onStep = it.getArgument(0); Unit }.`when`(sensor).onMovingEdge = any()
        val controller = ProximityController(mock(Context::class.java), store, mock(DkLockController::class.java),
            radio, sensor, this, cloudLock = { fallbackLocks += it; true }, parkedInside = home, proximitySnapshot = dashboard,
            refreshForKeyAction = { vin ->
                assertEquals(cfg.vin, vin)
                statusReads++
                readStatus()?.also { dashboard.value = it }
            }, parkedZone = {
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

    @Test fun noCarInRangeWaitsForAnEvent() = exercise { controller ->
        link.value = DkBleManager.State.IDLE
        advanceTimeBy(60_000)
        assertEquals(0, samples)
        assertEquals(0, statusReads)
        assertFalse(controller.wakeLockNeeded.value)
        assertEquals(1, idleChecks)
        presence.value = true
        runCurrent()
        assertTrue(controller.wakeLockNeeded.value)
        link.value = DkBleManager.State.SESSION_READY
        advanceTimeBy(1_100)
        assertTrue(samples > 0)
    }

    @Test fun idlePresenceWaitEndsWhenScanOffloadIsDisabled() = exercise { controller ->
        link.value = DkBleManager.State.IDLE
        advanceTimeBy(2_000)
        assertFalse(controller.wakeLockNeeded.value)
        settings.value = cfg.copy(presenceOffloadEnabled = false)
        runCurrent()
        assertTrue(controller.wakeLockNeeded.value)
        assertEquals(0, statusReads)
        assertTrue(writes.isEmpty())
    }

    @Test fun freshLockNeedsNoWait() = exercise(initialAge = 2_000) { controller ->
        walkToDoor()
        assertEquals(listOf(7_200L), writes)
        assertEquals(0, statusReads)
        val event = controller.history.forKey(key).first().single()
        assertEquals(AutomaticKeyEvent.Trigger.APPROACH, event.trigger)
        assertEquals(AutomaticKeyEvent.Outcome.UNLOCK_ACCEPTED, event.outcome)
        assertTrue(controller.history.forKey(key.copy(vin = "other")).first().isEmpty())
    }

    @Test fun authenticationDuringAnApproachStartsFreshReadsImmediately() = exercise(initialAge = 1_000) { controller ->
        bufferedRadio = true
        link.value = DkBleManager.State.CONNECTED
        advanceTimeBy(900)
        assertNull(controller.state.value.rawRssi)
        link.value = DkBleManager.State.SESSION_READY
        advanceTimeBy(201)
        assertEquals(-81, controller.state.value.rawRssi)
        advanceTimeBy(1_100)
        signal = -55
        advanceTimeBy(3_000)
        assertEquals(1, writes.size)
        assertEquals(0, statusReads)
    }

    @Test fun connectingFarAndAuthenticatingInsideCannotReuseTheOldDistance() = exercise(initialAge = 1_000) {
        bufferedRadio = true
        link.value = DkBleManager.State.CONNECTED
        advanceTimeBy(4_000)
        signal = -52
        link.value = DkBleManager.State.SESSION_READY
        advanceTimeBy(5_000)
        assertTrue(writes.isEmpty())
        assertEquals(0, statusReads)
    }

    private fun TestScope.resumeWalking() {
        motion.value = Motion.MOVING
        checkNotNull(onStep).invoke()
        runCurrent()
    }

    // With the 009's -75 / -65 settings the usual edge starts at -72.
    // A late wake at -69 must still cover the full 10 dB gap.
    private fun TestScope.walkFromMiddle(start: Int = -69, steps: Int = 3) {
        signal = start
        advanceTimeBy(200)
        repeat(3) {
            if (it < steps) lastStepAtMs = SystemClock.elapsedRealtime()
            advanceTimeBy(500)
        }
    }

    @Test fun lateWakeWithThreeStepsRequiresStrongerArrivalAndUnlocksOnce() = exercise(initialAge = 1_000) {
        motion.value = Motion.STILL
        advanceTimeBy(50_000)
        bufferedRadio = true
        signal = -69
        resumeWalking()
        advanceTimeBy(200)
        walkFromMiddle()
        signal = -61
        advanceTimeBy(1_800)
        assertTrue(writes.isEmpty())
        signal = -57
        advanceTimeBy(4_000)
        assertEquals(1, writes.size)
        assertEquals(0, statusReads)
    }

    @Test fun middleSignalAndGenericMotionOrRepeatedStepAreInsufficient() = exercise(initialAge = 1_000) {
        walkFromMiddle(steps = 2)
        signal = -52
        advanceTimeBy(4_000)
        assertTrue(writes.isEmpty())
        assertEquals(0, statusReads)
    }

    @Test fun finalStepCanLandWhileWalkingAcrossTheGap() = exercise(initialAge = 1_000) {
        walkFromMiddle(steps = 2)
        signal = -67
        lastStepAtMs = SystemClock.elapsedRealtime()
        advanceTimeBy(500)
        signal = -56
        advanceTimeBy(2_000)
        assertEquals(1, writes.size)
    }

    @Test fun delayedStepsFromBeforeTheWakeCannotFillTheWalk() = exercise(initialAge = 1_000) {
        signal = -69
        for (oldStep in listOf(8_000L, 8_500L, 9_000L, 9_500L)) {
            lastStepAtMs = oldStep
            advanceTimeBy(500)
        }
        signal = -55
        advanceTimeBy(3_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun threeStepsAfterTheInitialWindowCannotReviveALateStart() = exercise(initialAge = 1_000) {
        signal = -69
        advanceTimeBy(3_100)
        walkFromMiddle()
        signal = -55
        advanceTimeBy(3_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun inVehicleStateCancelsAShortWalk() = exercise(initialAge = 1_000) {
        walkFromMiddle()
        inVehicle.value = true
        signal = -55
        advanceTimeBy(2_000)
        inVehicle.value = false
        advanceTimeBy(2_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun lateWakeStillRequiresTheStrongerSignalAfterARefresh() = exercise {
        walkFromMiddle()
        signal = -55
        advanceTimeBy(2_000)
        assertEquals(1, statusReads)
        signal = -62
        reading()
        advanceTimeBy(1_000)
        assertTrue(writes.isEmpty())
        signal = -55
        advanceTimeBy(1_000)
        assertEquals(1, writes.size)
        assertEquals(1, statusReads)
    }

    @Test fun walkingFromNearToMiddleAndBackCannotLookLikeALateWake() = exercise(initialAge = 1_000) {
        signal = -56
        advanceTimeBy(400)
        walkFromMiddle()
        signal = -52
        advanceTimeBy(3_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun wakingAlreadyBesideTheCarWithStepsStillCannotUnlock() = exercise(initialAge = 1_000) {
        walkFromMiddle(start = -52)
        signal = -50
        advanceTimeBy(4_000)
        assertTrue(writes.isEmpty())
        assertEquals(0, statusReads)
    }

    @Test fun enteringAndRelockingBreaksAShortWalk() = exercise(initialAge = 1_000) {
        walkFromMiddle()
        reading(locks = 0x55)
        reading()
        signal = -53
        advanceTimeBy(3_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun lateWakeCannotOverrideHomeOrAStaleLock() = exercise {
        walkFromMiddle()
        signal = -55
        advanceTimeBy(2_000)
        assertEquals(1, statusReads)
        assertTrue(writes.isEmpty())
        home.value = true
        runCurrent()
        reading()
        advanceTimeBy(3_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun replay009At185634AfterAnIdleBluetoothConnection() = exercise(initialAge = 291_325) { controller ->
        dashboard.value = parkedReport(age = 329_906)
        motion.value = Motion.STILL
        advanceTimeBy(50_000)
        // The first value on wake belongs to the previous asynchronous read.
        // Hold each subsequent measurement until the next one in the trace.
        signal = -95
        resumeWalking()
        signal = -72
        advanceTimeBy(3_001)
        signal = -74
        advanceTimeBy(1_997)
        motion.value = Motion.STILL // 18:56:32.323 to 18:56:32.801
        advanceTimeBy(478)
        resumeWalking()
        advanceTimeBy(518)
        reading(age = 1_319)
        advanceTimeBy(210)
        signal = -56
        advanceTimeBy(392)
        reading(age = 921)
        for (level in listOf(-59, -59, -58, -57, -59, -60, -63, -62)) {
            signal = level
            advanceTimeBy(202)
        }
        assertEquals(1, writes.size)
        assertTrue(writes.single() in 57_204L..58_210L)
        assertTrue(controller.isUnlocked)
        assertEquals(1, zoneChecks)
        assertEquals(0, statusReads)
        advanceTimeBy(6_000)
        assertEquals(1, writes.size)
    }

    private fun TestScope.replayDecember22IdleWalk() {
        signal = -79
        advanceTimeBy(3_001)
        motion.value = Motion.STILL
        advanceTimeBy(10_773)
        resumeWalking()
        for ((index, db) in listOf(-68,-70,-69,-70,-68,-69,-69,-70,-69,-67,-66,-67,-65,-66,-67,-69,-72,-73,
            -74,-73,-70,-69,-70,-67,-64,-66,-70,-70,-72,-73,-75,-77).withIndex()) {
            if (index == 24) motion.value = Motion.STILL // stopped at the door
            signal = db
            advanceTimeBy(200)
            runCurrent()
        }
    }

    @Test fun december22At1718ResumesInTheMiddleOfTheWalk() = exercise {
        readStatus = { delay(500); parkedReport(age = 500) }
        replayDecember22IdleWalk()
        assertEquals(1, statusReads)
        assertEquals(1, writes.size)
    }

    @Test fun reportAfterLastCloseReadingCannotAuthorizeTheEarlierApproach() = exercise {
        readStatus = { delay(3_000); parkedReport(age = 500) }
        replayDecember22IdleWalk()
        advanceTimeBy(10_000)
        assertEquals(1, statusReads)
        assertTrue(writes.isEmpty())
    }

    @Test fun december22At1718WithCurrentParkedReportUnlocksOnce() = exercise(initialAge = 1000) {
        replayDecember22IdleWalk()
        assertEquals(1, writes.size)
        assertEquals(0, statusReads)
    }

    @Test fun december22At1727DipBeforeOneSecondDoesNotRestartWalk() = exercise {
        dashboard.value = parkedReport(age = 1_000)
        advanceTimeBy(6_000)
        for (db in listOf(-72,-63,-63,-64,-65,-65,-63,-67,-65,-65,-66,-69,-68,-66,-63,-63,-64,-65,-62)) {
            signal = db
            advanceTimeBy(200)
        }
        assertEquals(1, writes.size)
        assertTrue(writes.single() < 8_200L)
        assertEquals(0, statusReads)
    }

    @Test fun wakingAlreadyInsideAfterStrongFarReadingsIsNotAWalk() = exercise(initialAge = 1200) {
        advanceTimeBy(3_001)
        motion.value = Motion.STILL
        advanceTimeBy(10_773)
        signal = -55
        resumeWalking()
        advanceTimeBy(4_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun silentArmedLinkRecyclesOnceWithoutLeavingTheCar() = exercise(initialAge = 1200) {
        walkToDoor(stop = false)
        signal = null
        advanceTimeBy(31_500)
        assertEquals(1, resets)
        assertEquals(1, writes.size)
    }

    @Test fun oneCachedDistantSampleBeforeSleepCannotUnlockInside() = exercise(initialAge = 2_000) { controller ->
        motion.value = Motion.STILL
        advanceTimeBy(50_000)
        signal = -95
        resumeWalking()
        assertNull(controller.state.value.rawRssi)
        signal = -55
        advanceTimeBy(5_000)
        assertTrue(writes.isEmpty())
        assertEquals(0, zoneChecks)
    }

    @Test fun movingFromTheEdgeRequiresTheFullSignalGainAtTheDoor() = exercise(initialAge = 2_000) {
        signal = -72
        advanceTimeBy(3_000)
        signal = -65
        advanceTimeBy(2_000)
        assertTrue(writes.isEmpty())
        signal = -56
        advanceTimeBy(600)
        signal = -65
        advanceTimeBy(2_000)
        assertTrue(writes.isEmpty())
        signal = -56
        advanceTimeBy(2_000)
        assertEquals(1, writes.size)
    }

    @Test fun cabinSignalFluctuationsWithoutADistantWalkDoNotUnlock() = exercise(initialAge = 2_000) {
        signal = -69
        advanceTimeBy(3_000)
        signal = -74
        advanceTimeBy(400)
        signal = -55
        advanceTimeBy(4_000)
        assertTrue(writes.isEmpty())
        assertEquals(0, zoneChecks)
    }

    @Test fun strongerDoorSignalStillRequiredAfterWaitingForLock() = exercise {
        signal = -72
        advanceTimeBy(2_000)
        signal = -56
        advanceTimeBy(2_000)
        assertEquals(1, statusReads)
        signal = -65
        advanceTimeBy(600)
        reading()
        advanceTimeBy(1_000)
        assertTrue(writes.isEmpty())
        signal = -56
        advanceTimeBy(1_000)
        assertEquals(1, writes.size)
    }

    @Test fun manualUnlockSupersedesWalkFromTheEdge() = exercise { controller ->
        signal = -72
        advanceTimeBy(2_000)
        signal = -56
        advanceTimeBy(2_000)
        assertEquals(1, statusReads)
        controller.onManualDoorCommand(cfg.vin)
        reading()
        advanceTimeBy(2_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun enteringAndRelockingAfterAnEdgeReadingCancelsTheApproach() = exercise(initialAge = 2_000) {
        signal = -72
        advanceTimeBy(2_000)
        reading(locks = 0x55)
        reading()
        signal = -55
        advanceTimeBy(4_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun vehicleMotionAtTheDoorBlocksAnEdgeApproach() = exercise(initialAge = 2_000) {
        signal = -72
        advanceTimeBy(2_000)
        inVehicle.value = true
        signal = -55
        advanceTimeBy(2_000)
        inVehicle.value = false
        advanceTimeBy(2_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun idleBreaksTheWalkBeforeResumingInside() = exercise(initialAge = 2_000) {
        signal = -72
        advanceTimeBy(3_000)
        motion.value = Motion.STILL
        advanceTimeBy(5_000)
        val idleSamples = samples
        advanceTimeBy(5_000)
        assertEquals(idleSamples, samples)
        signal = -57
        resumeWalking()
        advanceTimeBy(3_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun collectFreshDistantReadingsQuicklyThenEaseOff() = exercise(initialAge = 2_000) {
        signal = -89
        advanceTimeBy(1_501)
        assertTrue(samples >= 3)
        advanceTimeBy(4_500)
        val afterBurst = samples
        advanceTimeBy(30_000)
        assertTrue(samples - afterBurst <= 11)
        assertTrue(writes.isEmpty())
        assertEquals(0, statusReads)
    }

    @Test fun replay009At180139GetsOneStatusReadWhileTheKeyIsSilent() = exercise(initialAge = 90_029) {
        // The last walk-away was verified 87.5 s earlier. Neither cached lock can authorize entry.
        dashboard.value = parkedReport(age = 88_703)
        readStatus = { delay(120); parkedReport(age = 1_300) }
        walkToDoor(stop = false)
        assertEquals(1, statusReads)
        assertTrue(writes.isEmpty())
        motion.value = Motion.STILL
        advanceTimeBy(120)
        runCurrent()
        assertTrue(writes.isEmpty()) // wait for fresh RSSI rather than acting on the network response
        advanceTimeBy(3_211) // the driver's widget tap was 3.331 s after approach detection
        assertEquals(1, writes.size)
        assertEquals(1, zoneChecks)
        advanceTimeBy(10_000)
        assertEquals(1, statusReads)
        assertEquals(1, writes.size)
    }

    @Test fun staleServerResponseCannotUnlockOrStartAPollLoop() = exercise { controller ->
        readStatus = { parkedReport(age = 88_703) }
        walkToDoor()
        advanceTimeBy(12_000)
        assertEquals(AutomaticKeyEvent.Outcome.STALE, controller.history.forKey(key).first().single().outcome)
        assertEquals(1, statusReads)
        assertTrue(writes.isEmpty())
    }

    @Test fun slowServerDoesNotHoldUpBluetoothOrCauseASecondWrite() = exercise {
        readStatus = { delay(2_900); parkedReport(age = 300) }
        walkToDoor()
        advanceTimeBy(250)
        reading()
        advanceTimeBy(500)
        assertEquals(1, writes.size)
        advanceTimeBy(3_000)
        assertEquals(1, statusReads)
        assertEquals(1, writes.size)
    }

    @Test fun failedStatusReadLeavesTheBluetoothListenerActive() = exercise {
        readStatus = { throw java.io.IOException("offline") }
        walkToDoor()
        advanceTimeBy(1_700)
        assertTrue(writes.isEmpty())
        reading()
        advanceTimeBy(500)
        assertEquals(1, writes.size)
        assertEquals(1, statusReads)
    }

    @Test fun refreshedMovingVehicleCannotUnlockEvenIfBluetoothLaterReportsLocked() = exercise {
        readStatus = { parkedReport(age = 500, speed = 5) }
        walkToDoor()
        advanceTimeBy(1_000)
        dashboard.value = parkedReport(age = 400)
        reading()
        advanceTimeBy(4_000)
        assertTrue(writes.isEmpty())
        assertEquals(1, statusReads)
    }

    @Test fun freshDashboardDoesNotRequestAnotherReading() = exercise {
        dashboard.value = parkedReport()
        walkToDoor()
        assertEquals(0, statusReads)
        assertEquals(1, writes.size)
    }

    @Test fun replay009AfternoonWithSilentKeyAndRecentParkedReport() = exercise(initialAge = 220_598) {
        // 15:20:59 and 15:21:02 were far. Then replay the approach at 200 ms
        // intervals. No further key report arrived until after manual unlock.
        signal = -78
        advanceTimeBy(3_000)
        signal = -82
        advanceTimeBy(3_000)
        val levels = listOf(-65, -65, -65, -64, -64, -63, -63, -66, -68, -68, -66, -67,
            -66, -66, -66, -64, -67, -68, -65, -65, -66, -65, -63, -60, -61, -59, -61)
        for ((index, level) in levels.withIndex()) {
            if (index == 4) dashboard.value = parkedReport()
            signal = level
            advanceTimeBy(200)
        }
        // The shallow dip at index 20 no longer erases close readings 18 and 19.
        assertEquals(listOf(10_600L), writes)
        assertEquals(1, zoneChecks)
        dashboard.value = parkedReport(age = 3_181)
        advanceTimeBy(12_000)
        assertEquals(1, writes.size)
    }

    @Test fun dashboardArrivingDuringWaitStillNeedsNewNearSamples() = exercise {
        walkToDoor()
        advanceTimeBy(3_000)
        dashboard.value = parkedReport(age = 1_000)
        runCurrent()
        assertTrue(writes.isEmpty())
        advanceTimeBy(500)
        assertEquals(listOf(10_400L), writes)
    }

    @Test fun expiringWhileCheckingTheZoneCanStillUseTheMorningBluetoothReport() = exercise {
        zoneDelay = 1_200
        dashboard.value = parkedReport(age = 59_000)
        walkToDoor()
        assertEquals(1, zoneChecks)
        // The virtual dispatcher doesn't advance System.currentTimeMillis().
        // Simulate the vehicle timestamp crossing 60 s before the lookup returns.
        dashboard.value = parkedReport(age = 60_200)
        advanceTimeBy(7_873)
        assertTrue(writes.isEmpty())
        reading()
        advanceTimeBy(2_000)
        assertEquals(1, writes.size)
    }

    @Test fun aDashboardUpdateCannotStartAnUnlockFromInsideOrAfterTheDeadline() = exercise {
        walkToDoor()
        advanceTimeBy(10_001)
        dashboard.value = parkedReport(age = 200)
        advanceTimeBy(1_000)
        motion.value = Motion.MOVING
        checkNotNull(onStep).invoke()
        advanceTimeBy(3_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun dashboardCannotOverrideAChangeDuringZoneCheck() = exercise {
        zoneDelay = 800
        dashboard.value = parkedReport()
        walkToDoor()
        assertEquals(1, zoneChecks)
        dashboard.value = parkedReport(age = 100, speed = 5)
        advanceTimeBy(2_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun parkedReportCannotOverrideEntryAndRelockDuringZoneCheck() = exercise {
        zoneDelay = 800
        dashboard.value = parkedReport()
        walkToDoor()
        assertEquals(1, zoneChecks)
        reading(locks = 0x55)
        reading()
        advanceTimeBy(2_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun leavingDuringZoneCheckRevokesDashboardConfirmation() = exercise {
        dashboard.value = parkedReport()
        zoneDelay = 1_000
        walkToDoor(stop = false)
        assertEquals(1, zoneChecks)
        signal = -94
        advanceTimeBy(2_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun doorOpeningAtTheWriteCallbackRevokesDashboardConfirmation() = exercise {
        dashboard.value = parkedReport()
        var reachedWrite = false
        beforeWrite = {
            reachedWrite = true
            dashboard.value = approachReport(cfg.vin, System.currentTimeMillis(), 0) { copy(doorOpenStatusDriver = "1") }
        }
        walkToDoor()
        assertTrue(reachedWrite)
        assertTrue(writes.isEmpty())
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

    @Test fun widgetTapWinsBeforeEitherReportConfirmsTheLock() = exercise { controller ->
        readStatus = { delay(2_800); parkedReport(age = 1_000) }
        walkToDoor()
        advanceTimeBy(2_700)
        controller.onManualDoorCommand(cfg.vin)
        dashboard.value = parkedReport(age = 1_200)
        reading()
        advanceTimeBy(10_000)
        assertTrue(writes.isEmpty())
        assertEquals(1, statusReads)
    }

    @Test fun manualCommandWhileQueuedPreventsAutomaticWrite() = exercise { controller ->
        readStatus = { parkedReport(age = 500) }
        var queued = false
        beforeWrite = { queued = true; controller.onManualDoorCommand(cfg.vin) }
        walkToDoor()
        advanceTimeBy(1_000)
        assertTrue(queued)
        assertTrue(writes.isEmpty())
        assertEquals(AutomaticKeyEvent.Outcome.MANUAL, controller.history.forKey(key).first().single().outcome)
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
        dashboard.value = parkedReport()
        signal = -56
        advanceTimeBy(2_000)
        assertEquals(0, statusReads)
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
        dashboard.value = parkedReport(age = 0)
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
        dashboard.value = parkedReport(age = 0)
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
        dashboard.value = approachReport(cfg.vin, System.currentTimeMillis(), 0) { copy(doorOpenStatusDriver = "1") }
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
        dashboard.value = parkedReport(age = 0)
        reading()
        advanceTimeBy(2_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun passiveSensorKeepsWatchAwakeAndLocksAfterWedge() = exercise(initialAge = 2_000) { controller ->
        passive = true
        walkToDoor()
        advanceTimeBy(1_000)
        assertTrue(controller.isUnlocked)
        assertTrue(controller.wakeLockNeeded.value)
        signal = null
        advanceTimeBy(55_000)
        assertEquals(listOf(cfg.vin), fallbackLocks)
    }
}
