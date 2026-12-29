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
import kotlinx.coroutines.launch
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
    private var resets = 0
    private var passive = false
    private var idleRecheck = false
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
    private var unlockReply: () -> ControlResult = { ControlResult.CONFIRMED }
    private var reconnectHandler: (() -> Boolean)? = null
    private val writes = mutableListOf<Long>()
    private val lockWrites = mutableListOf<Long>()

    private fun parkedUnlockedReport(age: Long = 5_623) =
        approachReport(cfg.vin, System.currentTimeMillis(), age, speed = 0, engine = "engine-off") {
            copy(
                centralLockingStatus = "0",
                doorLockStatusDriver = "0", doorLockStatusPassenger = "0",
                doorLockStatusDriverRear = "0", doorLockStatusPassengerRear = "0",
                electricParkBrakeStatus = "1",
            )
        }

    private fun parkedReport(age: Long = 14_920, speed: Int = 0) =
        approachReport(cfg.vin, System.currentTimeMillis(), age, speed)

    private fun parkedSpeedArtifact(age: Long = 13_012) =
        approachReport(cfg.vin, System.currentTimeMillis(), age, speed = 8, engine = "engine-off") {
            copy(electricParkBrakeStatus = "1")
        }

    private fun runningWithoutSpeed(age: Long = 13_012) =
        approachReport(cfg.vin, System.currentTimeMillis(), age, speed = null, engine = "engine-running")

    private fun reading(age: Long = 0, locks: Int = 0xaa, doors: Int = 0xaa) {
        val now = System.currentTimeMillis()
        probe.receive(DkPayload.wrap(1, ((now - age) / 1000).toInt(), ByteArray(16).apply {
            this[0] = doors.toByte()
            this[1] = locks.toByte()
            this[11] = if (locks == 0x55) 1 else 3
        }), now)
    }

    private fun exercise(initialAge: Long = 133_094, parked: Boolean = false, block: suspend TestScope.(ProximityController) -> Unit) = runTest {
        val store = mock(ConfigStore::class.java)
        doReturn(settings).`when`(store).config
        doAnswer { settings.value }.`when`(store).current()
        val radio = mock(DkBleManager::class.java)
        val session = mock(RealDkSession::class.java)
        doReturn(link).`when`(radio).state
        doReturn(presence).`when`(radio).presence
        doReturn(true).`when`(radio).presenceArmed
        doAnswer { presence.value }.`when`(radio).carInRange
        doAnswer { idleChecks++; true }.`when`(radio).hasCredential
        doAnswer { resets++; link.value = DkBleManager.State.IDLE; Unit }.`when`(radio).disconnect()
        doAnswer {
            if (reconnectHandler != null) reconnectHandler!!.invoke() else false
        }.`when`(radio).reconnectLast(anyBoolean())
        doReturn(session).`when`(radio).session
        doReturn(MutableStateFlow(true)).`when`(radio).adapterEnabled
        doReturn(key).`when`(radio).passiveKeyTarget(cfg)
        doAnswer { probe.reports }.`when`(radio).entryReportsFor(key, cfg)
        var previous: DkBleManager.RssiReading? = null
        var seq = 0L
        var injectPreReportReading: DkBleManager.RssiReading? = null
        doAnswer {
            samples++
            val nowTick = currentTime + 10_000L
            if (bufferedRadio) {
                val injected = injectPreReportReading
                if (injected != null) {
                    injectPreReportReading = null
                    seq++
                    previous = signal?.let { DkBleManager.RssiReading(it, nowTick, seq) }
                    injected
                } else {
                    val out = previous
                    seq++
                    previous = signal?.let { DkBleManager.RssiReading(it, nowTick, seq) }
                    out
                }
            } else {
                seq++
                signal?.let { DkBleManager.RssiReading(it, nowTick, seq) }
            }
        }.`when`(radio).pollRemoteRssiSample()
        doAnswer {
            val nowTick = currentTime + 10_000L
            seq++
            if (bufferedRadio) {
                previous = signal?.let { DkBleManager.RssiReading(it, nowTick, seq) }
            }
            seq
        }.`when`(radio).reprimeRemoteRssi()
        doAnswer { if (link.value == DkBleManager.State.SESSION_READY) cfg.vin else null }.`when`(session).establishedVin
        doAnswer { probe.walkAway }.`when`(session).walkAwayReadingsFor(key)
        doAnswer {
            beforeWrite()
            if (it.getArgument<() -> Boolean>(2)()) {
                writes += currentTime
                unlockReply()
            } else null
        }.`when`(session).unlockOnApproach(eq(cfg.vin) ?: cfg.vin, anyLong(), any<() -> Boolean>() ?: { false })
        doAnswer {
            lockWrites += currentTime
            ControlResult.CONFIRMED
        }.`when`(session).control(eq(DkProtocol.CTRL_LOCK), anyLong(), eq(cfg.vin))
        val sensor = mock(MotionMonitor::class.java)
        doReturn(true).`when`(sensor).hasSource
        doAnswer { passive }.`when`(sensor).requiresMotionFallback
        doAnswer { passive || idleRecheck }.`when`(sensor).requiresIdleRecheck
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
            if (parked) dashboard.value = parkedReport()
            reading(age = initialAge)
            controller.start()
            try { block(controller) } finally { controller.stop() }
        }
    }

    // Cross -65 dBm at 6.2s and optionally stop at the door.
    private fun TestScope.walkToDoor(stop: Boolean = true) {
        advanceTimeBy(6_000)
        signal = -61
        advanceTimeBy(400)
        if (stop) motion.value = Motion.STILL
        runCurrent()
    }


    @Test fun reviewFailedRefreshAfterMovement() = exercise(initialAge = 1_000) {
        dashboard.value = parkedReport(age = 2_000, speed = 8).copy(error = "timeout")
        walkToDoor()
        advanceTimeBy(12_000)
        assertEquals(0, writes.size)
    }
    @Test fun reviewParked009() = exercise {
        dashboard.value = parkedSpeedArtifact(age = 9416)
        arriveAtDoor()
        advanceTimeBy(10_000)
        assertEquals(0, statusReads)
        assertEquals(1, writes.size)
    }
    @Test fun reviewExplicitlyValidPositiveSpeed() = exercise(initialAge = 1_000) {
        val snap = parkedSpeedArtifact(age = 1_000)
        val status = requireNotNull(snap.status)
        dashboard.value = snap.copy(status = status.copy(basicVehicleStatus = requireNotNull(status.basicVehicleStatus).copy(
             speed = 55, speedValidity = "1", speedUnit = "km/h")))
        walkToDoor()
        advanceTimeBy(12_000)
        assertEquals(0, writes.size)
    }
    @Test fun reviewDrivingFollowedByPartialUpdate() = exercise(initialAge = 1_000) {
        dashboard.value = approachReport(cfg.vin, System.currentTimeMillis(), 2_000, speed = 35, engine = "engine-running")
        advanceTimeBy(4_000)
        val incoming = approachReport(cfg.vin, System.currentTimeMillis(), 500, speed = null, engine = null)
        val selected = com.openzeekr.app.remote.newestVehicleReport(dashboard.value?.status, requireNotNull(incoming.status), System.currentTimeMillis())
        dashboard.value = incoming.copy(status = selected)
        signal = -59
        advanceTimeBy(4_000)
        assertEquals(0, writes.size)
    }
    @Test fun reviewDelayedManualDuringReset() = recoveryTest("manual")
    @Test fun reviewDelayedNormalReset() = recoveryTest("normal")
    @Test fun reviewReopenedThenLockedBeforeReady() = recoveryTest("relocked")
    @Test fun reviewReopenedThenLockedAfterReady() = recoveryTest("after")
    @Test fun reviewOnlyUnlockedAfterReady() = recoveryTest("unlock")
    @Test fun reviewStaleWithoutCloud() = recoveryTest("nocloud")
    @Test fun reviewStaleLockAfterReset() = recoveryTest("stale")
    @Test fun reviewInVehicleDuringReset() = recoveryTest("riding")
    private fun recoveryTest(which: String) = exercise(initialAge = 1_000, parked = true) { controller ->
        var calls = 0
        unlockReply = { if (++calls <= 2) ControlResult.NO_RESPONSE else ControlResult.CONFIRMED }
        reconnectHandler = {
            link.value = DkBleManager.State.CONNECTING
            launch {
                delay(500)
                if (which == "manual") controller.onManualDoorCommand(cfg.vin)
                if (which == "riding") inVehicle.value = true
                delay(1000)
                probe = BluetoothEntryProbe().apply { authenticated() }
                if (which == "relocked") reading(locks = 0x55)
                if (which == "nocloud") dashboard.value = null
                if (which == "after" || which == "unlock") {
                    reading(locks = 0x55)
                    link.value = DkBleManager.State.SESSION_READY
                    if (which == "after") {
                        delay(75)
                        reading()
                    }
                } else {
                    reading(age = if (which == "stale" || which == "nocloud") 120_000 else 0)
                    link.value = DkBleManager.State.SESSION_READY
                }
            }
            true
        }
        walkToDoor(stop = false)
        advanceTimeBy(6_000)
        assertEquals(1,resets)
        assertEquals(if (which == "normal") 3 else 2,writes.size)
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
        // door and a recent stationary report when the lock arrives.
        dashboard.value = parkedReport()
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

    @Test fun freshLockNeedsNoWait() = exercise(initialAge = 2_000, parked = true) { controller ->
        walkToDoor()
        assertEquals(listOf(6_200L), writes)
        assertEquals(0, statusReads)
        val event = controller.history.forKey(key).first().single()
        assertEquals(AutomaticKeyEvent.Trigger.APPROACH, event.trigger)
        assertEquals(AutomaticKeyEvent.Outcome.UNLOCK_ACCEPTED, event.outcome)
        assertTrue(controller.history.forKey(key.copy(vin = "other")).first().isEmpty())
    }

    @Test fun authenticationDuringAnApproachStartsFreshReadsImmediately() = exercise(initialAge = 1_000, parked = true) { controller ->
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

    @Test fun connectingFarAndAuthenticatingInsideCannotReuseTheOldDistance() = exercise(initialAge = 1_000, parked = true) {
        bufferedRadio = true
        link.value = DkBleManager.State.CONNECTED
        advanceTimeBy(4_000)
        signal = -52
        link.value = DkBleManager.State.SESSION_READY
        advanceTimeBy(5_000)
        assertTrue(writes.isEmpty())
        assertEquals(0, statusReads)
    }

    private fun TestScope.authenticateWhileStill() {
        bufferedRadio = true
        motion.value = Motion.STILL
        link.value = DkBleManager.State.CONNECTED
        advanceTimeBy(3_300)
        assertEquals(0, samples)
        link.value = DkBleManager.State.SESSION_READY
        runCurrent()
    }

    // 009 at 19:34. Android stopped reporting movement 474 ms before discovery.
    // The first usable reading after authentication was already at the door.
    private fun TestScope.arriveAtDoor(
        stoppedFor: Long = 474, discovered: Boolean = true, duringWalk: () -> Unit = {},
        duringConnection: () -> Unit = {},
    ) {
        bufferedRadio = true
        link.value = DkBleManager.State.IDLE
        advanceTimeBy(5_000)
        duringWalk()
        motion.value = Motion.STILL
        advanceTimeBy(stoppedFor)
        presence.value = discovered
        link.value = DkBleManager.State.CONNECTING
        probe = BluetoothEntryProbe().apply { authenticated() }
        advanceTimeBy(328)
        link.value = DkBleManager.State.CONNECTED
        duringConnection()
        advanceTimeBy(3_030)
        reading(age = 1_859)
        signal = -58
        link.value = DkBleManager.State.SESSION_READY
        advanceTimeBy(201)
    }

    @Test fun firstCloseReadingAfterWalkingIntoRangeUnlocksOfflineDespiteParkedSpeedArtifact() = exercise {
        dashboard.value = parkedSpeedArtifact(age = 9_416)
        arriveAtDoor()
        assertEquals(0, statusReads)
        assertEquals(1, writes.size)
        advanceTimeBy(15_000)
        assertEquals(1, writes.size)
        assertEquals(0, statusReads)
    }

    @Test fun firstCloseReadingWithFreshStopWorksWithoutAnyPriorDoorAction() = exercise(parked = true) {
        arriveAtDoor()
        assertEquals(1, writes.size)
        assertEquals(0, statusReads)
    }

    @Test fun firstCloseReadingCannotOverrideAnUnconfirmedStopOrManualUnlock() = exercise { controller ->
        dashboard.value = runningWithoutSpeed(age = 9_416)
        readStatus = { dashboard.value }
        arriveAtDoor()
        advanceTimeBy(2_625)
        assertEquals(1, statusReads)
        assertTrue(writes.isEmpty())
        controller.onManualDoorCommand(cfg.vin)
        reading(locks = 0x55)
        dashboard.value = parkedReport(age = 0)
        advanceTimeBy(10_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun manualActionWhileWaitingForDiscoveryCancelsTheWalk() = exercise(parked = true) { controller ->
        arriveAtDoor(duringWalk = { controller.onManualDoorCommand(cfg.vin) })
        advanceTimeBy(3_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun manualActionDuringConnectionCancelsTheWalk() = exercise(parked = true) { controller ->
        arriveAtDoor { controller.onManualDoorCommand(cfg.vin) }
        advanceTimeBy(3_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun anEarlierWalkCannotAuthorizeALaterReconnect() = exercise(parked = true) {
        arriveAtDoor(stoppedFor = 30_000)
        advanceTimeBy(3_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun aCachedReconnectWithoutDiscoveryCannotUseTheWalk() = exercise(parked = true) {
        arriveAtDoor(discovered = false)
        advanceTimeBy(3_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun aKnownRideCannotUseTheWalk() = exercise(parked = true) {
        arriveAtDoor { inVehicle.value = true }
        advanceTimeBy(3_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun anUnlockAndRelockBeforeAuthenticationCancelsTheWalk() = exercise(parked = true) {
        arriveAtDoor { reading(locks = 0x55) }
        advanceTimeBy(3_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun delayedMotionOn009UnlocksOverBluetoothDespiteParkedSpeedArtifact() = exercise(initialAge = 2_086) { controller ->
        // At 19:02:56 the key authenticated while STILL with the 009's parked speed=8 artifact.
        dashboard.value = parkedSpeedArtifact()
        authenticateWhileStill()
        assertTrue(controller.wakeLockNeeded.value)
        advanceTimeBy(2_000)
        assertEquals(0, statusReads)
        assertTrue(writes.isEmpty())
        signal = -54
        advanceTimeBy(3_000)
        assertEquals(0, statusReads)
        assertEquals(1, zoneChecks)
        assertEquals(1, writes.size)
        resumeWalking()
        advanceTimeBy(10_000)
        assertEquals(1, writes.size)
    }

    @Test fun stillAfterAuthenticationStopsSamplingWithoutPollingTheCloud() = exercise(initialAge = 1_000) { controller ->
        authenticateWhileStill()
        advanceTimeBy(1_800)
        assertTrue(samples >= 3)
        advanceTimeBy(11_000)
        val atRest = samples
        assertFalse(controller.wakeLockNeeded.value)
        signal = -53
        advanceTimeBy(30_000)
        assertEquals(atRest, samples)
        assertEquals(0, statusReads)
        assertTrue(writes.isEmpty())
    }

    @Test fun missingSignalDuringStillWindowDoesNotReconnectOrRetry() = exercise(initialAge = 1_000) { controller ->
        signal = null
        authenticateWhileStill()
        advanceTimeBy(13_000)
        assertTrue(samples > 5)
        val atRest = samples
        advanceTimeBy(30_000)
        assertEquals(atRest, samples)
        assertFalse(controller.wakeLockNeeded.value)
        assertEquals(0, resets)
        assertEquals(0, statusReads)
        assertTrue(fallbackLocks.isEmpty())
        assertTrue(writes.isEmpty())
    }

    @Test fun shortSignalDipWithoutStepsCannotArmAnUnlockOrLock() = exercise(initialAge = 1_000, parked = true) {
        authenticateWhileStill()
        advanceTimeBy(400)
        signal = -54
        advanceTimeBy(3_000)
        signal = -92
        advanceTimeBy(12_000)
        assertTrue(writes.isEmpty())
        assertTrue(fallbackLocks.isEmpty())
        assertEquals(0, statusReads)
    }

    @Test fun aLateApproachCanFinishBeforeTheFirstStepNotification() = exercise(initialAge = 1_000, parked = true) {
        authenticateWhileStill()
        advanceTimeBy(9_500)
        signal = -54
        advanceTimeBy(2_500)
        assertEquals(1, writes.size)
        assertEquals(0, statusReads)
    }

    @Test fun authenticationAlreadyInsideWithNoStepsIsNotAnApproach() = exercise(initialAge = 1_000, parked = true) {
        signal = -53
        authenticateWhileStill()
        advanceTimeBy(15_000)
        assertTrue(samples > 0)
        assertTrue(writes.isEmpty())
        assertEquals(0, statusReads)
    }

    @Test fun inVehicleOverridesFreshAuthentication() = exercise(initialAge = 1_000, parked = true) {
        inVehicle.value = true
        authenticateWhileStill()
        advanceTimeBy(2_000)
        signal = -54
        advanceTimeBy(3_000)
        assertTrue(writes.isEmpty())
        assertEquals(0, statusReads)
    }

    @Test fun disabledApproachDoesNotWakeForAuthentication() = exercise(initialAge = 1_000, parked = true) { controller ->
        settings.value = cfg.copy(autoUnlockOnApproach = false)
        authenticateWhileStill()
        advanceTimeBy(2_000)
        assertFalse(controller.wakeLockNeeded.value)
        assertEquals(0, samples)
        assertTrue(writes.isEmpty())
    }

    private fun TestScope.resumeWalking() {
        motion.value = Motion.MOVING
        checkNotNull(onStep).invoke()
        runCurrent()
    }

    private fun TestScope.walkFromEdge(start: Int = -72) {
        signal = start
        advanceTimeBy(1_700)
    }

    @Test fun wakeOutsideTheDoorRangeDoesNotNeedStepCountsOrAnExtraStrongFinish() =
        exercise(initialAge = 1_000, parked = true) {
            motion.value = Motion.STILL
            advanceTimeBy(50_000)
            bufferedRadio = true
            signal = -72
            resumeWalking()
            walkFromEdge()
            signal = -61
            advanceTimeBy(1_800)
            assertEquals(1, writes.size)
            signal = -57
            advanceTimeBy(4_000)
            assertEquals(1, writes.size)
            assertEquals(0, statusReads)
        }

    @Test fun aShortSignalSwingInsideTheCabinCannotQualify() = exercise(initialAge = 1_000, parked = true) {
        walkFromEdge(start = -69)
        signal = -52
        advanceTimeBy(4_000)
        assertTrue(writes.isEmpty())
        assertEquals(0, statusReads)
    }

    @Test fun poweredOnStationary009UnlocksOnceAtTheFirstCrossing() = exercise(initialAge = 2_000) {
        dashboard.value = approachReport(cfg.vin, System.currentTimeMillis(), 500, engine = "engine-running") {
            copy(electricParkBrakeStatus = "0")
        }
        walkToDoor(stop = false)
        assertEquals(listOf(6_200L), writes)
        advanceTimeBy(6_000)
        assertEquals(1, writes.size)
        assertEquals(0, statusReads)
    }

    @Test fun aSingleRefreshCanConfirmAStationaryPoweredOnCarWithASilentKey() = exercise {
        readStatus = { delay(500); approachReport(cfg.vin, System.currentTimeMillis(), 100, engine = "engine-on") }
        walkToDoor()
        assertTrue(writes.isEmpty())
        advanceTimeBy(1_500)
        assertEquals(1, writes.size)
        assertEquals(1, statusReads)
    }

    @Test fun movementBeforeTheWriteCancelsAPoweredOnApproach() = exercise(initialAge = 2_000) {
        dashboard.value = approachReport(cfg.vin, System.currentTimeMillis(), 500, engine = "engine-running")
        var reachedWrite = false
        beforeWrite = {
            reachedWrite = true
            dashboard.value = approachReport(cfg.vin, System.currentTimeMillis(), 0, speed = 1, engine = "engine-running")
        }
        walkToDoor()
        assertTrue(reachedWrite)
        assertTrue(writes.isEmpty())
    }

    @Test fun poweredOnStationaryCarCannotUnlockOnACabinReconnect() = exercise(initialAge = 1_000) {
        dashboard.value = approachReport(cfg.vin, System.currentTimeMillis(), 500, engine = "engine-running")
        link.value = DkBleManager.State.CONNECTED
        signal = -51
        advanceTimeBy(1_000)
        link.value = DkBleManager.State.SESSION_READY
        advanceTimeBy(6_000)
        assertTrue(writes.isEmpty())
        assertEquals(0, statusReads)
    }

    @Test fun freshBluetoothLockUnlocksOfflineWhenCloudIsUnavailable() = exercise(initialAge = 1_000) {
        walkToDoor()
        assertEquals(0, statusReads)
        assertEquals(1, writes.size)
    }

    @Test fun poweredOnWithoutValidSpeedChecksOnceAndWaitsForZero() = exercise(initialAge = 1_000) {
        dashboard.value = approachReport(cfg.vin, System.currentTimeMillis(), 500, speed = null, engine = "engine-running")
        readStatus = { delay(1_500); approachReport(cfg.vin, System.currentTimeMillis(), 100, speed = 0, engine = "engine-running") }
        walkToDoor()
        assertEquals(1, statusReads)
        assertTrue(writes.isEmpty())
        advanceTimeBy(3_000)
        assertEquals(1, writes.size)
        assertEquals(1, statusReads)
    }

    @Test fun recentBluetoothCanConfirmDoorsWhenTheParkingUpdateOmitsThem() = exercise(initialAge = 2_000) {
        dashboard.value = approachReport(cfg.vin, System.currentTimeMillis(), 500, speed = null, engine = "engine-running")
        readStatus = {
            delay(500)
            approachReport(cfg.vin, System.currentTimeMillis(), 100) {
                copy(centralLockingStatus = null, doorLockStatusDriver = null)
            }
        }
        walkToDoor()
        assertTrue(writes.isEmpty())
        advanceTimeBy(1_500)
        assertEquals(1, writes.size)
        assertEquals(1, statusReads)
    }

    @Test fun poweredOnWithUnknownSpeedCannotUnlockWhenRefreshFails() = exercise(initialAge = 1_000) {
        dashboard.value = approachReport(cfg.vin, System.currentTimeMillis(), 500, speed = null, engine = "engine-running")
        walkToDoor()
        advanceTimeBy(12_000)
        assertEquals(1, statusReads)
        assertTrue(writes.isEmpty())
        dashboard.value = parkedReport()
        advanceTimeBy(5_000)
        assertTrue(writes.isEmpty())
        assertEquals(1, statusReads)
    }

    @Test fun freshBluetoothLockCannotOverrideMovingCarAtTheDoor() = exercise(initialAge = 1_000) {
        dashboard.value = parkedReport(speed = 5)
        walkToDoor(stop = false)
        dashboard.value = parkedReport()
        advanceTimeBy(5_000)
        assertTrue(writes.isEmpty())
        assertEquals(0, statusReads)
    }

    @Test fun failedCloudRefreshPreservesRecentMovementBlock() = exercise(initialAge = 1_000) {
        dashboard.value = parkedReport(speed = 8).copy(error = "timeout")
        walkToDoor(stop = false)
        advanceTimeBy(3_000)
        assertTrue(writes.isEmpty())
        assertEquals(0, statusReads)
    }

    @Test fun poweredOnWithoutSpeedRequiresNewerStoppedReport() = exercise(initialAge = 1_000) {
        dashboard.value = runningWithoutSpeed()
        readStatus = { runningWithoutSpeed(age = 1_000) }
        walkToDoor()
        assertEquals(1, statusReads)
        advanceTimeBy(12_000)
        assertEquals(1, statusReads)
        assertTrue(writes.isEmpty())
    }

    @Test fun credibleMovementReturningAtWriteBlocksUnlock() = exercise(initialAge = 1_000) {
        dashboard.value = runningWithoutSpeed()
        readStatus = { parkedReport(age = 1_000) }
        var reachedWrite = false
        beforeWrite = { reachedWrite = true; dashboard.value = parkedReport(age = 0, speed = 8) }
        walkToDoor()
        advanceTimeBy(2_000)
        assertTrue(reachedWrite)
        assertEquals(1, statusReads)
        assertTrue(writes.isEmpty())
    }

    @Test fun manualWidgetUnlockWinsWhileWaitingForCloudStatus() = exercise(initialAge = 1_000) { controller ->
        dashboard.value = runningWithoutSpeed()
        readStatus = { delay(2_000); parkedReport(age = 500) }
        authenticateWhileStill()
        advanceTimeBy(2_000)
        signal = -54
        advanceTimeBy(1_800)
        assertEquals(1, statusReads)
        controller.onManualDoorCommand(cfg.vin)
        reading(locks = 0x55)
        advanceTimeBy(12_000)
        assertTrue(writes.isEmpty())
        assertEquals(AutomaticKeyEvent.Outcome.MANUAL, controller.history.forKey(key).first().single().outcome)
    }

    @Test fun inVehicleStateCancelsAShortWalk() = exercise(initialAge = 1_000, parked = true) {
        walkFromEdge()
        inVehicle.value = true
        signal = -55
        advanceTimeBy(2_000)
        inVehicle.value = false
        advanceTimeBy(2_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun postRefreshRequiresFreshCloseSignalAtTheChosenThreshold() = exercise {
        walkFromEdge()
        signal = -55
        advanceTimeBy(2_000)
        assertEquals(1, statusReads)
        signal = -70
        advanceTimeBy(800)
        dashboard.value = parkedReport()
        advanceTimeBy(1_000)
        assertTrue(writes.isEmpty())
        signal = -55
        advanceTimeBy(1_000)
        assertEquals(1, writes.size)
        assertEquals(1, statusReads)
    }

    @Test fun walkingFromNearToMiddleAndBackCannotLookLikeALateWake() = exercise(initialAge = 1_000, parked = true) {
        signal = -56
        advanceTimeBy(400)
        walkFromEdge(start = -69)
        signal = -52
        advanceTimeBy(3_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun wakingAlreadyBesideTheCarWithStepsStillCannotUnlock() = exercise(initialAge = 1_000, parked = true) {
        walkFromEdge(start = -52)
        signal = -50
        advanceTimeBy(4_000)
        assertTrue(writes.isEmpty())
        assertEquals(0, statusReads)
    }

    @Test fun enteringAndRelockingBreaksAShortWalk() = exercise(initialAge = 1_000, parked = true) {
        walkFromEdge()
        reading(locks = 0x55)
        reading()
        signal = -53
        advanceTimeBy(3_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun lateWakeCannotOverrideHomeOrAStaleLock() = exercise {
        walkFromEdge()
        signal = -55
        advanceTimeBy(2_000)
        assertEquals(1, statusReads)
        assertTrue(writes.isEmpty())
        home.value = true
        runCurrent()
        dashboard.value = parkedReport()
        reading()
        advanceTimeBy(3_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun replay009At185634AfterAnIdleBluetoothConnection() = exercise(initialAge = 291_325) { controller ->
        dashboard.value = parkedReport(age = 329_906)
        readStatus = { parkedReport(age = 500) }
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
        assertTrue(writes.single() in 56_204L..58_210L)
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

    @Test fun december22At1718WithCurrentParkedReportUnlocksOnce() = exercise(initialAge = 1000, parked = true) {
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

    @Test fun pausedApproachOnSameLockedSessionStillUnlocksAfterTwoDoorSamples() = exercise(initialAge = 1200, parked = true) {
        // Walking far (-81 dBm) on a locked session, pausing 10.7 s STILL, then stepping up to
        // -55 dBm preserves encounter-based approach evidence (unlike the old 3 s pause cutoff).
        advanceTimeBy(3_001)
        motion.value = Motion.STILL
        advanceTimeBy(10_773)
        signal = -55
        resumeWalking()
        advanceTimeBy(1_000)
        assertEquals(1, writes.size)
    }

    @Test fun silentArmedLinkRecyclesOnceWithoutLeavingTheCar() = exercise(initialAge = 1200, parked = true) {
        walkToDoor(stop = false)
        signal = null
        advanceTimeBy(31_500)
        assertEquals(1, resets)
        assertEquals(1, writes.size)
    }

    @Test fun oneCachedDistantSampleBeforeSleepCannotUnlockInside() = exercise(initialAge = 2_000, parked = true) { controller ->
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

    @Test fun crossingAtTheConfiguredThresholdOnceIsEnough() = exercise(initialAge = 2_000, parked = true) {
        walkFromEdge()
        signal = -66
        advanceTimeBy(2_000)
        assertTrue(writes.isEmpty())
        signal = -64
        advanceTimeBy(400)
        assertEquals(1, writes.size)
        signal = -67
        advanceTimeBy(2_000)
        signal = -55
        advanceTimeBy(2_000)
        assertEquals(1, writes.size)
    }

    @Test fun cabinSignalFluctuationsWithoutADistantWalkDoNotUnlock() = exercise(initialAge = 2_000, parked = true) {
        signal = -69
        advanceTimeBy(3_000)
        signal = -74
        advanceTimeBy(400)
        signal = -55
        advanceTimeBy(4_000)
        assertTrue(writes.isEmpty())
        assertEquals(0, zoneChecks)
    }

    @Test fun configuredThresholdStillAppliesAfterWaitingForParking() = exercise {
        signal = -72
        advanceTimeBy(2_000)
        signal = -56
        advanceTimeBy(2_000)
        assertEquals(1, statusReads)
        signal = -68
        advanceTimeBy(600)
        dashboard.value = parkedReport()
        advanceTimeBy(1_000)
        assertTrue(writes.isEmpty())
        signal = -64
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
        dashboard.value = parkedReport()
        reading()
        advanceTimeBy(2_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun enteringAndRelockingAfterAnEdgeReadingCancelsTheApproach() = exercise(initialAge = 2_000, parked = true) {
        signal = -72
        advanceTimeBy(2_000)
        reading(locks = 0x55)
        reading()
        signal = -55
        advanceTimeBy(4_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun vehicleMotionAtTheDoorBlocksAnEdgeApproach() = exercise(initialAge = 2_000, parked = true) {
        signal = -72
        advanceTimeBy(2_000)
        inVehicle.value = true
        signal = -55
        advanceTimeBy(2_000)
        inVehicle.value = false
        advanceTimeBy(2_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun idleStillPreservesQualifiedApproachOnSameLockedSession() = exercise(initialAge = 2_000, parked = true) {
        signal = -72
        advanceTimeBy(3_000)
        motion.value = Motion.STILL
        advanceTimeBy(5_000)
        val idleSamples = samples
        advanceTimeBy(5_000)
        assertEquals(idleSamples, samples)
        signal = -57
        resumeWalking()
        advanceTimeBy(1_000)
        assertEquals(1, writes.size)
    }

    @Test fun collectFreshDistantReadingsQuicklyThenEaseOff() = exercise(initialAge = 2_000, parked = true) {
        signal = -89
        advanceTimeBy(1_501)
        assertTrue(samples >= 3)
        advanceTimeBy(4_500)
        val afterBurst = samples
        advanceTimeBy(30_000)
        // Moving far-approach polling is capped at 1 s (~30 samples in 30 s) instead of 200 ms (~150).
        assertTrue(samples - afterBurst <= 32)
        assertTrue(writes.isEmpty())
        assertEquals(0, statusReads)
    }

    @Test fun replay009At180139GetsOneStatusReadWhileTheKeyIsSilent() = exercise(initialAge = 90_029) {
        // The last walk-away was verified 87.5 s earlier. Neither cached lock can authorize entry.
        dashboard.value = parkedReport(age = 88_703)
        readStatus = { delay(120); parkedReport(age = 1_300) }
        advanceTimeBy(6_000)
        signal = -61
        advanceTimeBy(200)
        runCurrent()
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

    @Test fun freshBluetoothConfirmsImmediatelyEvenWhenParkingCheckIsSlow() = exercise {
        readStatus = { delay(2_900); parkedReport(age = 300) }
        walkToDoor()
        advanceTimeBy(250)
        reading()
        advanceTimeBy(600)
        assertEquals(1, statusReads)
        assertEquals(1, writes.size)
    }

    @Test fun freshBluetoothLockUnlocksEvenWhenParkingReadIsOffline() = exercise {
        readStatus = { throw java.io.IOException("offline") }
        walkToDoor()
        advanceTimeBy(1_700)
        assertTrue(writes.isEmpty())
        reading()
        advanceTimeBy(1_000)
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
        // The first crossing starts the check. Because active 200 ms polling ran during the wait,
        // the next fresh close reading immediately unlocks without discarding an extra cycle.
        assertEquals(listOf(7_000L), writes)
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
        assertEquals(listOf(9_600L), writes)
    }

    @Test fun expiringDuringZoneCheckRequiresAnotherParkedReading() = exercise {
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
        advanceTimeBy(400)
        assertTrue(writes.isEmpty())
        dashboard.value = parkedReport()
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
        // Speed and power are known, but the cloud report has no lock data.
        dashboard.value = approachReport(cfg.vin, System.currentTimeMillis(), 500) {
            copy(centralLockingStatus = null)
        }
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
        dashboard.value = parkedReport()
        reading()
        advanceTimeBy(4_000)
        assertEquals(1, zoneChecks)
        assertTrue(writes.isEmpty())
    }

    @Test fun lastNearReadingCannotAuthorizeAnUnlockWhenTheNewSignalIsWeak() = exercise {
        walkToDoor()
        advanceTimeBy(7_873)
        dashboard.value = parkedReport()
        reading()
        runCurrent()
        signal = -88
        advanceTimeBy(3_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun latePacketLeavesNoTimeToVerifyProximity() = exercise {
        walkToDoor()
        advanceTimeBy(9_750)
        dashboard.value = parkedReport()
        reading()
        advanceTimeBy(3_000)
        assertEquals(0, zoneChecks)
        assertTrue(writes.isEmpty())
    }

    @Test fun widgetTapWinsBeforeEitherReportConfirmsTheLock() = exercise { controller ->
        readStatus = { delay(3_200); parkedReport(age = 1_000) }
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
        dashboard.value = parkedReport()
        reading()
        advanceTimeBy(3_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun stoppingBeforeFirstNearSampleDoesNotQualify() = exercise {
        advanceTimeBy(6_000)
        signal = -61
        motion.value = Motion.STILL
        advanceTimeBy(1_000)
        dashboard.value = parkedReport()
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
        dashboard.value = parkedReport()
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
        dashboard.value = parkedReport()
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
        dashboard.value = parkedReport()
        reading()
        advanceTimeBy(2_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun newerDashboardDoorEventCancelsEvenIfTheCarThenRelocks() = exercise {
        walkToDoor()
        dashboard.value = approachReport(cfg.vin, System.currentTimeMillis(), 0) { copy(doorOpenStatusDriver = "1") }
        runCurrent()
        dashboard.value = parkedReport()
        reading()
        advanceTimeBy(2_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun turningOffPhoneUnlockCancelsTheWait() = exercise {
        walkToDoor()
        settings.value = cfg.copy(autoUnlockOnApproach = false)
        runCurrent()
        settings.value = cfg
        dashboard.value = parkedReport()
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

    @Test fun passiveSensorKeepsWatchAwakeAndLocksAfterWedge() = exercise(initialAge = 2_000, parked = true) { controller ->
        passive = true
        walkToDoor()
        advanceTimeBy(1_000)
        assertTrue(controller.isUnlocked)
        assertTrue(controller.wakeLockNeeded.value)
        signal = null
        advanceTimeBy(55_000)
        assertEquals(listOf(cfg.vin), fallbackLocks)
    }

    @Test fun discoveryWalkSurvivesLateBluetoothReportAndInitialNullRssi() = exercise {
        bufferedRadio = true
        link.value = DkBleManager.State.IDLE
        advanceTimeBy(5_000)
        motion.value = Motion.STILL
        advanceTimeBy(400)
        presence.value = true
        link.value = DkBleManager.State.CONNECTING
        probe = BluetoothEntryProbe().apply { authenticated() }
        advanceTimeBy(300)
        link.value = DkBleManager.State.CONNECTED
        advanceTimeBy(2_000)
        // Authenticate BEFORE 0x0121 arrives and with an initial null RSSI read.
        signal = null
        link.value = DkBleManager.State.SESSION_READY
        advanceTimeBy(250)
        reading(age = 500)
        signal = -58
        advanceTimeBy(1_500)
        assertEquals(1, writes.size)
        assertEquals(0, statusReads)
    }

    @Test fun noResponseOnApproachUnlockRetriesOnceAndConfirms() = exercise(initialAge = 1_000) { controller ->
        var calls = 0
        unlockReply = { if (++calls == 1) ControlResult.NO_RESPONSE else ControlResult.CONFIRMED }
        walkToDoor()
        advanceTimeBy(1_000)
        assertEquals(2, writes.size)
        assertEquals(0, resets)
        assertTrue(controller.isUnlocked)
    }

    @Test fun staleSessionNoResponseTwiceRecoversViaResetLinkAndUnlocks() = exercise(initialAge = 1_000) { controller ->
        var calls = 0
        unlockReply = { if (++calls <= 2) ControlResult.NO_RESPONSE else ControlResult.CONFIRMED }
        reconnectHandler = {
            probe = BluetoothEntryProbe().apply { authenticated() }
            reading(age = 0)
            link.value = DkBleManager.State.SESSION_READY
            true
        }
        walkToDoor(stop = false)
        advanceTimeBy(3_000)
        assertEquals(1, resets)
        assertEquals(3, writes.size)
        assertTrue(controller.isUnlocked)
    }

    @Test fun manualDoorCommandDuringStaleLinkRecoveryCancelsRetry() = exercise(initialAge = 1_000) { controller ->
        var calls = 0
        unlockReply = { if (++calls <= 2) ControlResult.NO_RESPONSE else ControlResult.CONFIRMED }
        reconnectHandler = {
            // Link is down (establishedVin == null) during resetLink() recovery.
            assertEquals(DkBleManager.State.IDLE, link.value)
            controller.onManualDoorCommand(cfg.vin)
            probe = BluetoothEntryProbe().apply { authenticated() }
            reading(age = 0)
            link.value = DkBleManager.State.SESSION_READY
            true
        }
        walkToDoor(stop = false)
        advanceTimeBy(3_000)
        assertEquals(1, resets)
        assertEquals(2, writes.size)
        assertFalse(controller.isUnlocked)
        assertEquals(AutomaticKeyEvent.Outcome.NO_REPLY, controller.history.forKey(key).first().single().outcome)
    }

    @Test fun manualLockConfirmedDuringStaleLinkRecoveryCancelsRetry() = exercise(initialAge = 1_000) { controller ->
        var calls = 0
        unlockReply = { if (++calls <= 2) ControlResult.NO_RESPONSE else ControlResult.CONFIRMED }
        reconnectHandler = {
            assertEquals(DkBleManager.State.IDLE, link.value)
            controller.onVehicleLocked(cfg.vin, System.currentTimeMillis(), manual = true)
            probe = BluetoothEntryProbe().apply { authenticated() }
            reading(age = 0)
            link.value = DkBleManager.State.SESSION_READY
            true
        }
        walkToDoor(stop = false)
        advanceTimeBy(3_000)
        assertEquals(1, resets)
        assertEquals(2, writes.size)
        assertFalse(controller.isUnlocked)
    }

    @Test fun unlockThenRelockDuringStaleLinkRecoveryCancelsRetry() = exercise(initialAge = 1_000, parked = true) { controller ->
        var calls = 0
        unlockReply = { if (++calls <= 2) ControlResult.NO_RESPONSE else ControlResult.CONFIRMED }
        reconnectHandler = {
            probe = BluetoothEntryProbe().apply { authenticated() }
            reading(locks = 0x55)
            reading(age = 0)
            link.value = DkBleManager.State.SESSION_READY
            true
        }
        walkToDoor(stop = false)
        advanceTimeBy(3_000)
        assertEquals(1, resets)
        assertEquals(2, writes.size)
        assertFalse(controller.isUnlocked)
    }

    @Test fun expiredBluetoothLockAfterStaleLinkRecoveryDoesNotUseEarlierCloudReport() = exercise(initialAge = 1_000, parked = true) { controller ->
        var calls = 0
        unlockReply = { if (++calls <= 2) ControlResult.NO_RESPONSE else ControlResult.CONFIRMED }
        reconnectHandler = {
            probe = BluetoothEntryProbe().apply { authenticated() }
            reading(age = 120_000)
            link.value = DkBleManager.State.SESSION_READY
            true
        }
        walkToDoor(stop = false)
        advanceTimeBy(3_000)
        assertEquals(1, resets)
        assertEquals(2, writes.size)
        assertFalse(controller.isUnlocked)
    }

    @Test fun explicitlyValidPositiveSpeedStillBlocksEvenWithEngineOffAndParkBrake() = exercise(initialAge = 1_000) {
        val snap = parkedSpeedArtifact(age = 1_000)
        val status = requireNotNull(snap.status)
        dashboard.value = snap.copy(status = status.copy(
            basicVehicleStatus = requireNotNull(status.basicVehicleStatus).copy(
                speed = 55, speedValidity = "1", speedUnit = "km/h",
            ),
        ))
        walkToDoor()
        advanceTimeBy(3_000)
        assertTrue(writes.isEmpty())
    }

    @Test fun rejectedApproachUnlockNeverRetriesOrResetsLink() = exercise(initialAge = 1_000) { controller ->
        unlockReply = { ControlResult.REJECTED }
        walkToDoor()
        advanceTimeBy(3_000)
        assertEquals(1, writes.size)
        assertEquals(0, resets)
        assertFalse(controller.isUnlocked)
    }

    @Test fun receiptStatusCodeRejectsNonOkCodes() {
        assertEquals(0x1000, RealDkSession.receiptStatusCode(byteArrayOf(0, 1, 0, 0, 0, 0, 0x10, 0x00)))
        assertEquals(0x1040, RealDkSession.receiptStatusCode(byteArrayOf(0, 1, 0, 0, 0, 0, 0x10, 0x40)))
        assertEquals(0x1000, RealDkSession.receiptStatusCode(byteArrayOf(0, 1, 0, 0, 0, 0)))
    }

    @Test fun actedAttemptOnOneCarDoesNotBlockAnotherCar() {
        val arrival = ApproachArrival()
        assertTrue(arrival.sample(1_000L, near = true, far = false, eligible = true, blocked = false, vin = "CAR_A"))
        arrival.onAuthenticatedDrop("CAR_A", 2_000L, 5_000L)
        arrival.onAuthenticatedLink("CAR_B", 3_000L)
        assertTrue(arrival.sample(3_200L, near = true, far = false, eligible = true, blocked = false, vin = "CAR_B"))
    }

    @Test fun walkAwayCheckSurvivesBriefRssiBounceWhileCloudReadInFlight() = exercise { controller ->
        // Replay 09:30:29-09:30:34: trip from Home, walk away crossing -75 dBm, then a 2 dB
        // bounce to -73 while the 265 ms cloud check is in flight.
        controller.onTripFromHome(cfg.vin)
        readStatus = {
            delay(265)
            parkedUnlockedReport(age = 5_623)
        }
        val walk = listOf(-70, -74, -76, -75, -74, -75, -78, -73, -71, -68, -72, -71, -71, -73)
        for (level in walk) {
            signal = level
            advanceTimeBy(200)
        }
        signal = -85
        repeat(15) {
            if (statusReads == 0) advanceTimeBy(200)
        }
        assertEquals(1, statusReads)
        assertTrue(lockWrites.isEmpty())
        // 200 ms later, while the 265 ms cloud read is still running, RSSI bounces 2 dB above -75.
        signal = -73
        advanceTimeBy(200)
        // Cloud check finishes and locks even though the mid-flight sample was -73.
        signal = -75
        advanceTimeBy(200)
        assertEquals(1, statusReads)
        assertEquals(1, lockWrites.size)
    }

    @Test fun walkAwayCheckSurvivesSingleNullRssiPollDuringCloudRead() = exercise { controller ->
        controller.onTripFromHome(cfg.vin)
        readStatus = {
            delay(265)
            parkedUnlockedReport()
        }
        signal = -78
        while (statusReads == 0) advanceTimeBy(200)
        assertEquals(1, statusReads)
        assertTrue(lockWrites.isEmpty())
        signal = null
        advanceTimeBy(200)
        signal = -78
        advanceTimeBy(200)
        assertEquals(1, lockWrites.size)
    }

    @Test fun walkAwayCheckStillCancelsWhenWalkAwayDisabledMidFlight() = exercise { controller ->
        controller.onTripFromHome(cfg.vin)
        readStatus = {
            delay(265)
            parkedUnlockedReport()
        }
        signal = -78
        while (statusReads == 0) advanceTimeBy(200)
        assertEquals(1, statusReads)
        assertTrue(lockWrites.isEmpty())
        settings.value = cfg.copy(autoLockOnWalkAway = false)
        signal = -78
        advanceTimeBy(400)
        assertTrue(lockWrites.isEmpty())
    }

    @Test fun reviewReturnToDoorWhileCheckingDeparture() = exercise { controller ->
        controller.onTripFromHome(cfg.vin)
        reading(locks = 0x55)
        readStatus = { delay(2_400); parkedUnlockedReport() }
        signal = -78
        repeat(60) { if (statusReads == 0) advanceTimeBy(200) }
        assertEquals(1, statusReads)
        signal = -48
        advanceTimeBy(5_000)
        assertEquals(0, lockWrites.size)
    }

    @Test fun reviewManualOverrideWhileCheckingDeparture() = exercise { controller ->
        controller.onTripFromHome(cfg.vin)
        reading(locks = 0x55)
        readStatus = { delay(2_400); parkedUnlockedReport() }
        signal = -78
        repeat(60) { if (statusReads == 0) advanceTimeBy(200) }
        assertEquals(1, statusReads)
        controller.onManualDoorCommand(cfg.vin)
        advanceTimeBy(5_000)
        assertEquals(0, lockWrites.size)
    }

    @Test fun reviewReturnedWithPhoneUnlockDisabledWhileCheckingDeparture() = exercise { controller ->
        controller.onTripFromHome(cfg.vin)
        reading(locks = 0x55)
        readStatus = { delay(2_400); parkedUnlockedReport() }
        signal = -78
        repeat(60) { if (statusReads == 0) advanceTimeBy(200) }
        assertEquals(1, statusReads)
        settings.value = cfg.copy(autoUnlockOnApproach = false)
        signal = -48
        advanceTimeBy(5_000)
        assertEquals(0, lockWrites.size)
    }

    @Test fun reviewBriefBounceBeforeReturn() = exercise { controller ->
        controller.onTripFromHome(cfg.vin)
        reading(locks = 0x55)
        readStatus = { delay(600); parkedUnlockedReport() }
        signal = -78
        repeat(60) { if (statusReads == 0) advanceTimeBy(200) }
        assertEquals(1, statusReads)
        signal = -73
        advanceTimeBy(200)
        signal = -78
        advanceTimeBy(600)
        assertEquals(1, lockWrites.size)
    }

    @Test fun reviewInvalidZeroDuringDeparture() = exercise { controller ->
        controller.onTripFromHome(cfg.vin)
        reading(locks = 0x55)
        readStatus = {
            val r = parkedUnlockedReport()
            val status = requireNotNull(r.status)
            r.copy(status = status.copy(basicVehicleStatus = requireNotNull(status.basicVehicleStatus).copy(speedValidity = "invalid")))
        }
        signal = -78
        advanceTimeBy(5_000)
        assertEquals(1, statusReads)
        assertEquals(0, lockWrites.size)
    }

    @Test fun reviewIncompleteReceiptDoesNotMeanSuccess() {
        val body = DkPayload.wrap(1, 1, byteArrayOf(0x10))
        assertNotEquals(0x1000, RealDkSession.receiptStatusCode(body))
    }

    @Test fun reviewIncompleteHeaderDoesNotMeanSuccess() {
        assertNotEquals(0x1000, RealDkSession.receiptStatusCode(ByteArray(5)))
    }

    @Test fun reviewValidZeroDuringDeparture() = exercise { controller ->
        controller.onTripFromHome(cfg.vin)
        reading(locks = 0x55)
        readStatus = { parkedUnlockedReport() }
        signal = -78
        advanceTimeBy(5_000)
        assertEquals(1, statusReads)
        assertEquals(1, lockWrites.size)
    }

    @Test fun returningToDoorCancelsCheckAndLaterWalkAwayStillLocks() = exercise { controller ->
        controller.onTripFromHome(cfg.vin)
        reading(locks = 0x55)
        readStatus = { delay(2_400); parkedUnlockedReport() }
        signal = -78
        repeat(60) { if (statusReads == 0) advanceTimeBy(200) }
        assertEquals(1, statusReads)
        signal = -48
        advanceTimeBy(1_000)
        assertEquals(0, lockWrites.size)
        // Walk away again — must re-trigger a fresh check and lock.
        readStatus = { parkedUnlockedReport() }
        signal = -78
        advanceTimeBy(5_000)
        assertEquals(2, statusReads)
        assertEquals(1, lockWrites.size)
    }

    @Test fun followupMissingReportTime() = exercise(initialAge = 1_000) {
        val now = System.currentTimeMillis()
        val initial = now - 500 - 1 * 2000L
        dashboard.value = approachReport(cfg.vin, initial, 0, speed = 35, engine = "engine-running")
        advanceTimeBy(4_000)
        for (i in 1..1) {
            val at = initial + i * 2000L
            val incoming = approachReport(cfg.vin, at, 0, speed = null, engine = null)
            val selected = com.openzeekr.app.remote.newestVehicleReport(dashboard.value?.status, requireNotNull(incoming.status).copy(updateTime = null), at)
            dashboard.value = incoming.copy(status = selected)
        }
        signal = -59
        advanceTimeBy(4_000)
        assertEquals(0, writes.size)
    }

    @Test fun followupRepeatedPartial() = exercise(initialAge = 1_000) {
        val now = System.currentTimeMillis()
        val initial = now - 500 - 3 * 40000L
        dashboard.value = approachReport(cfg.vin, initial, 0, speed = 35, engine = "engine-running")
        advanceTimeBy(4_000)
        for (i in 1..3) {
            val at = initial + i * 40000L
            val incoming = approachReport(cfg.vin, at, 0, speed = null, engine = null)
            val selected = com.openzeekr.app.remote.newestVehicleReport(dashboard.value?.status, requireNotNull(incoming.status), at)
            dashboard.value = incoming.copy(status = selected)
        }
        signal = -59
        advanceTimeBy(4_000)
        assertEquals(1, writes.size)
    }

    @Test fun followupSinglePartial() = exercise(initialAge = 1_000) {
        val now = System.currentTimeMillis()
        val initial = now - 500 - 1 * 2000L
        dashboard.value = approachReport(cfg.vin, initial, 0, speed = 35, engine = "engine-running")
        advanceTimeBy(4_000)
        for (i in 1..1) {
            val at = initial + i * 2000L
            val incoming = approachReport(cfg.vin, at, 0, speed = null, engine = null)
            val selected = com.openzeekr.app.remote.newestVehicleReport(dashboard.value?.status, requireNotNull(incoming.status), at)
            dashboard.value = incoming.copy(status = selected)
        }
        signal = -59
        advanceTimeBy(4_000)
        assertEquals(0, writes.size)
    }

    @Test fun followupStationary() = exercise(initialAge = 1_000) {
        val now = System.currentTimeMillis()
        val initial = now - 500 - 1 * 2000L
        dashboard.value = approachReport(cfg.vin, initial, 0, speed = 35, engine = "engine-running")
        advanceTimeBy(4_000)
        for (i in 1..1) {
            val at = initial + i * 2000L
            val incoming = approachReport(cfg.vin, at, 0, speed = null, engine = null)
            val selected = com.openzeekr.app.remote.newestVehicleReport(dashboard.value?.status, requireNotNull(incoming.status).let { it.copy(basicVehicleStatus = requireNotNull(it.basicVehicleStatus).copy(speed = 0)) }, at)
            dashboard.value = incoming.copy(status = selected)
        }
        signal = -59
        advanceTimeBy(4_000)
        assertEquals(1, writes.size)
    }

    @Test fun replay20261225At150953SleepingParked009UnlocksAfterLiveCloudCheck() = exercise(initialAge = 2_131) {
        // Connect at -81 dBm with a fresh BLE locked reading, then simulate sitting connected
        // for ~2 minutes while the 009 sleeps silently so bleReportAgeMs becomes 123 s.
        val staleReceivedAt = System.currentTimeMillis() - 120_919L
        probe = BluetoothEntryProbe().apply { authenticated() }
        probe.receive(DkPayload.wrap(1, ((staleReceivedAt - 2_131L) / 1000).toInt(), ByteArray(16).apply {
            this[0] = 0xaa.toByte()
            this[1] = 0xaa.toByte()
            this[11] = 3
        }), staleReceivedAt)
        readStatus = {
            delay(123)
            approachReport(cfg.vin, System.currentTimeMillis(), age = 208_742, speed = 0, engine = "engine-off") {
                copy(electricParkBrakeStatus = "1")
            }
        }
        walkToDoor(stop = false)
        advanceTimeBy(1_500)
        // Continuously locked BLE session (fresh on receipt, walked in from far) unlocks offline.
        assertEquals(0, statusReads)
        assertEquals(1, writes.size)
    }

    @Test fun replay20261225At151335BriefStridePauseAtDoorStillUnlocks() = exercise(initialAge = 2_000, parked = true) {
        // Replay 15:13:29..15:13:35: walk from FAR (-81) toward door (-67), brief 0.8 s STILL
        // hesitation right before the handle, then resume at -62 dBm.
        signal = -81
        advanceTimeBy(3_000)
        for (level in listOf(-71, -68, -66, -67)) {
            signal = level
            advanceTimeBy(200)
        }
        motion.value = Motion.STILL
        advanceTimeBy(800)
        signal = -62
        resumeWalking()
        advanceTimeBy(1_000)
        assertEquals(1, writes.size)
    }

    @Test fun replay20261225At151435WalkAwayParkedLockedAndLongStillIdleRearmApproach() = exercise(initialAge = 2_000, parked = true) {
        // 1) Force a NO_APPROACH hold by starting inside/near without prior far readings.
        signal = -60
        advanceTimeBy(1_000)
        assertTrue(writes.isEmpty())
        // 2) Walk away to -77 dBm (~2 s outside, matching 15:13:46..15:13:48); cloud check returns
        // PARKED_LOCKED -> clears hold while FAR.
        readStatus = {
            delay(66)
            approachReport(cfg.vin, System.currentTimeMillis(), age = 17_885, speed = 0, engine = "engine-off") {
                copy(electricParkBrakeStatus = "1")
            }
        }
        signal = -77
        advanceTimeBy(4_800)
        assertEquals(1, statusReads)
        // Walk back to the door -> approach unlock succeeds.
        signal = -62
        advanceTimeBy(1_200)
        assertEquals(1, writes.size)
    }

    @Test fun replay20261225At151435LongStillIdleFarFromCarClearsDepartureHoldOnWalkBack() = exercise(initialAge = 2_000, parked = true) {
        // Keep readStatus offline (null) so checkConnectedDeparture cannot clear the hold — verify
        // the long-STILL-at-FAR recovery path itself (15:13:51..15:14:35).
        readStatus = { null }
        signal = -60
        advanceTimeBy(1_000)
        assertTrue(writes.isEmpty())
        // Stop STILL for 38 seconds while away at -86 dBm.
        motion.value = Motion.STILL
        signal = -86
        advanceTimeBy(38_000)
        // Resume walking back from -83 -> -82 -> -73 -> -58 -> -53 dBm.
        signal = -83
        resumeWalking()
        advanceTimeBy(1_500)
        signal = -82
        advanceTimeBy(1_500)
        signal = -73
        advanceTimeBy(400)
        signal = -58
        advanceTimeBy(600)
        signal = -53
        advanceTimeBy(1_000)
        assertEquals(1, writes.size)
    }

    @Test fun replay20261226At110909SigMotionIdleRecheckUnlocksWhenSilentMotionNeverFires() = exercise(initialAge = 2_160, parked = true) { controller ->
        // Exact replay of 11:08:57..11:10:33 on Samsung SIGMOTION where SIGNIFICANT_MOTION stayed silent:
        // authenticate far while STILL, let the 12 s post-auth window expire into still-idle, sit far
        // indoors (-92 dBm) without holding a wakelock or unlocking, then walk in (-78 -> -60 dBm)
        // with motion still stuck STILL.
        idleRecheck = true
        signal = -92
        authenticateWhileStill()
        advanceTimeBy(13_000)
        assertFalse(controller.wakeLockNeeded.value)
        // Sitting indoors at -92 dBm across a 15 s recheck must not unlock or leave wakelock held.
        advanceTimeBy(16_000)
        assertTrue(writes.isEmpty())
        assertFalse(controller.wakeLockNeeded.value)
        // Now walk closer while SIGNIFICANT_MOTION still never fires: 15 s idle probe sees -78 dBm
        // (approaching band), switches into active tracking, observes FAR -> NEAR, and unlocks.
        signal = -78
        advanceTimeBy(16_500)
        assertTrue(controller.wakeLockNeeded.value)
        signal = -76
        advanceTimeBy(1_500)
        signal = -60
        advanceTimeBy(1_000)
        assertEquals(1, writes.size)
    }

    @Test fun screenOnWhileStillIdlingWakesApproachAndUnlocks() = exercise(initialAge = 2_000, parked = true) { controller ->
        signal = -90
        authenticateWhileStill()
        advanceTimeBy(13_000)
        assertFalse(controller.wakeLockNeeded.value)
        // User pulls phone out while approaching (-78 dBm) -> screen-on wakes active tracking.
        signal = -78
        assertTrue(controller.onScreenOn())
        advanceTimeBy(2_000)
        assertTrue(controller.wakeLockNeeded.value)
        signal = -60
        advanceTimeBy(1_000)
        assertEquals(1, writes.size)
    }

    @Test fun screenOnWhileMovingKeepsApproachAliveAcrossImmediateStop() = exercise(initialAge = 2_000, parked = true) { controller ->
        signal = -82
        motion.value = Motion.MOVING
        advanceTimeBy(2_000)
        // User reaches near the door while still MOVING, opens the app / turns on screen, then
        // immediately stops STILL right outside the car — tracking must stay active instead of
        // dropping to still-idle.
        signal = -67
        advanceTimeBy(400)
        assertTrue(controller.onScreenOn())
        motion.value = Motion.STILL
        advanceTimeBy(600)
        assertTrue(controller.wakeLockNeeded.value)
        signal = -61
        advanceTimeBy(600)
        assertEquals(1, writes.size)
    }

    @Test fun presenceReentryWhileConnectedRunsBriefProbeWhenFarAndTracksWhenApproaching() = exercise(initialAge = 2_000, parked = true) { controller ->
        idleRecheck = true
        signal = -96
        authenticateWhileStill()
        advanceTimeBy(13_000)
        assertFalse(controller.wakeLockNeeded.value)
        // Indoor MATCH_LOST -> FIRST_MATCH flap at -96 dBm runs a single brief probe and goes back to sleep.
        assertTrue(controller.onPresenceReenteredWhileConnected(-96))
        advanceTimeBy(1_000)
        assertFalse(controller.wakeLockNeeded.value)
        assertTrue(writes.isEmpty())
        // Re-entry already in approach band (-76 dBm) opens active tracking and unlocks on arrival.
        signal = -76
        assertTrue(controller.onPresenceReenteredWhileConnected(-76))
        advanceTimeBy(2_000)
        assertTrue(controller.wakeLockNeeded.value)
        signal = -60
        advanceTimeBy(1_000)
        assertEquals(1, writes.size)
    }

    @Test fun replay20261226At122314BriefWalkAroundDipDoesNotLockAndBleRelockRetiresFastPath() = exercise(initialAge = 1_000, parked = true) {
        // Approach-unlock cleanly, then receive BLE auto-lock (12:07:35) while driving, then
        // unlock on parking (12:23:01) and experience a brief 0.8 s shadow dip (-80..-82 dBm)
        // walking around the 009 before returning to -58 dBm.
        walkToDoor(stop = false)
        assertEquals(1, writes.size)
        advanceTimeBy(6_000)
        reading(age = 0, locks = 0xaa, doors = 0xaa) // drive-away BLE relock retires armed fast path
        advanceTimeBy(1_000)
        reading(age = 0, locks = 0x55, doors = 0x55) // unlocked on parking
        advanceTimeBy(1_000)
        readStatus = { parkedUnlockedReport(age = 1_000) }
        for (level in listOf(-80, -79, -80, -82)) {
            signal = level
            advanceTimeBy(200)
        }
        assertTrue(lockWrites.isEmpty())
        assertEquals(0, statusReads)
        // User walks back to the other side of the car (-58 dBm) — stays unlocked.
        signal = -58
        advanceTimeBy(1_500)
        assertTrue(lockWrites.isEmpty())
    }

    @Test fun replay20261226At123253RealWalkAwayLocksViaTwoTierSignalConfirmation() = exercise(initialAge = 1_000, parked = true) {
        // Approach-unlock, drive relock, park unlock, then genuine walk-away:
        // starts at -81..-82 (edge-far), drops past -83 (-85..-95 deep-far) -> locks after 1.5 s deep-far.
        walkToDoor(stop = false)
        assertEquals(1, writes.size)
        advanceTimeBy(6_000)
        val relockAt = System.currentTimeMillis() + 5_000L
        probe.receive(DkPayload.wrap(1, (relockAt / 1000).toInt(), ByteArray(16).apply {
            this[0] = 0xaa.toByte(); this[1] = 0xaa.toByte(); this[11] = 3
        }), relockAt)
        advanceTimeBy(1_000)
        val unlockAt = relockAt + 5_000L
        probe.receive(DkPayload.wrap(1, (unlockAt / 1000).toInt(), ByteArray(16).apply {
            this[0] = 0x55.toByte(); this[1] = 0x55.toByte(); this[11] = 1
        }), unlockAt)
        advanceTimeBy(1_000)
        readStatus = { parkedUnlockedReport(age = 1_000) }
        for (level in listOf(-81, -80, -81, -82)) {
            signal = level
            advanceTimeBy(200)
        }
        assertTrue(lockWrites.isEmpty())
        for (level in listOf(-85, -86, -88, -90, -92)) {
            signal = level
            advanceTimeBy(500)
        }
        assertEquals(1, statusReads)
        assertEquals(1, lockWrites.size)
    }

    @Test fun replay20261226At132444DoorPauseOverThreeSecondsThenScreenOnUnlocksSleeping009() = exercise(initialAge = 2_000) { controller ->
        // Exact replay of 13:23:33..13:24:44: sleeping 009 (BLE lock report ages past 60 s),
        // user walks from -92 -> -72 -> hovers -69..-76 -> goes STILL for 3.33 s -> turns screen on
        // at -58 dBm -> 2nd confirming reading -> live cloud check -> unlocks.
        val connectedAt = System.currentTimeMillis() - 72_000L
        probe = BluetoothEntryProbe().apply { authenticated() }
        probe.receive(DkPayload.wrap(1, ((connectedAt - 1_800L) / 1000).toInt(), ByteArray(16).apply {
            this[0] = 0xaa.toByte()
            this[1] = 0xaa.toByte()
            this[11] = 3
        }), connectedAt)
        readStatus = {
            delay(50)
            approachReport(cfg.vin, System.currentTimeMillis(), age = 301_896, speed = 0, engine = "engine-off") {
                copy(electricParkBrakeStatus = "1")
            }
        }
        signal = -92
        advanceTimeBy(3_000)
        for (level in listOf(-72, -69, -73, -75, -76)) {
            signal = level
            advanceTimeBy(200)
        }
        // Pause STILL for 3.33 s (exceeded old BRIEF_PAUSE_MS = 3.0 s).
        motion.value = Motion.STILL
        advanceTimeBy(3_333)
        // Pull phone out of pocket -> screen-on wakes proximity at -58 dBm.
        signal = -58
        assertTrue(controller.onScreenOn())
        advanceTimeBy(1_500)
        assertEquals(0, statusReads)
        assertEquals(1, writes.size)
    }

    @Test fun replay20261227At140423ActivePollWaitDoesNotDiscardLiveDoorReading() = exercise(initialAge = 118_522) {
        // Exact replay of 14:04:20..14:04:24 with a real one-sample buffered radio and stale BLE lock:
        // -76 -> -69 -> -67 -> -64 (starts 215 ms cloud wait) -> live poll at +200 ms (-63)
        // -> cloud replies at +215 ms and immediately re-primes at -65 -> next live poll at +400 ms
        // (-65, ema=-64) MUST unlock immediately before the +600 ms -67 dip.
        bufferedRadio = true
        readStatus = {
            delay(215)
            parkedReport(age = 2_250)
        }
        signal = -76
        advanceTimeBy(3_000)
        for (level in listOf(-69, -69, -67, -64, -64)) {
            signal = level
            advanceTimeBy(200)
        }
        // Cloud wait started at the -64 crossing; +200 ms live poll sees -63, cloud replies at +215 ms.
        signal = -65
        advanceTimeBy(200)
        // Post-report re-primed reading (-65) is consumed on the very next tick before -67 dip.
        signal = -67
        advanceTimeBy(800)
        assertEquals(1, statusReads)
        assertEquals(1, writes.size)
    }

    @Test fun replay20261227At145617BriskApproachWakesTo200msOnRawRssiJump() = exercise(initialAge = 2_000, parked = true) {
        // Replay 14:56:14..14:56:21: walking in from -85 -> raw jump to -76 must immediately enter
        // 200 ms tracking instead of sleeping 3 s while EMA is still -80.
        signal = -85
        advanceTimeBy(6_000)
        val beforeJump = currentTime
        signal = -76
        advanceTimeBy(200)
        signal = -65
        advanceTimeBy(200)
        signal = -64
        advanceTimeBy(600)
        assertEquals(1, writes.size)
        assertTrue("Expected fast unlock (< 1.2 s after -76 jump), got ${writes.single() - beforeJump} ms",
            writes.single() - beforeJump <= 1_200L)
        assertEquals(0, statusReads)
    }

    @Test fun singleIdleProbeSpikeDoesNotUnlockWithoutConfirmingSecondSample() = exercise(initialAge = 2_000, parked = true) { controller ->
        // Qualify an approach while moving far, then settle STILL indoors.
        idleRecheck = true
        signal = -84
        advanceTimeBy(3_000)
        motion.value = Motion.STILL
        // Advance until still-idle drops the wakelock, then arm a single -60 spike right at the
        // 15 s idle probe boundary followed immediately by -84 on the confirming sample.
        advanceTimeBy(1_000)
        assertFalse(controller.wakeLockNeeded.value)
        advanceTimeBy(14_000)
        signal = -60
        advanceTimeBy(300)
        signal = -84
        advanceTimeBy(2_000)
        assertTrue("A single noisy idle-probe RSSI spike must not trigger an unlock", writes.isEmpty())
    }

    @Test fun openTrunkOnWalkAwayStartsRelockWatchWithoutLoopingStatusChecks() = exercise { controller ->
        controller.onTripFromHome(cfg.vin)
        reading(locks = 0x55)
        readStatus = {
            val base = parkedUnlockedReport()
            val status = requireNotNull(base.status)
            val add = requireNotNull(status.additionalVehicleStatus)
            val safety = requireNotNull(add.drivingSafetyStatus)
            base.copy(status = status.copy(
                additionalVehicleStatus = add.copy(drivingSafetyStatus = safety.copy(trunkOpenStatus = "1")),
            ))
        }
        signal = -78
        advanceTimeBy(5_000)
        assertEquals(1, statusReads)
        assertTrue("Must not send BLE lock while boot is open", lockWrites.isEmpty())
        // Staying far while boot remains open must hand off to relockWatch (not loop checkConnectedDeparture every 5 s).
        advanceTimeBy(15_000)
        assertEquals(1, statusReads)
        assertTrue(lockWrites.isEmpty())
    }

    @Test fun preReportBufferedNearRssiIsDiscardedWhenUserStepsAway() = exercise(initialAge = 118_522) {
        // Active polling during a short cloud wait with a real one-sample buffered radio:
        // a -61 reading buffered BEFORE the cloud report completes must be discarded once
        // reprimeRemoteRssi() runs at reportDoneTick. Stepping back to -72 right before the cloud
        // report resolves must NOT unlock on the stale pre-report -61.
        bufferedRadio = true
        readStatus = {
            delay(450)
            parkedReport(age = 2_000)
        }
        signal = -76
        advanceTimeBy(3_000)
        // Cross -65 dBm (starts 450 ms cloud wait); +200 ms poll buffers -61 while cloud wait is in flight.
        for (level in listOf(-69, -67, -64, -61)) {
            signal = level
            advanceTimeBy(200)
            if (statusReads == 1) break
        }
        assertEquals(1, statusReads)
        advanceTimeBy(200) // still in cloud wait; buffers pre-report -61
        // Step back before the 450 ms cloud report resolves so post-report re-prime sees -72.
        signal = -72
        advanceTimeBy(1_500)
        assertTrue("Pre-report buffered -61 must be discarded once user stepped away", writes.isEmpty())
    }

    @Test fun delayedInFlightPreReportRssiCallbackIsRejectedBySequenceAndTick() {
        val unlock = ApproachUnlock()
        kotlinx.coroutines.test.runTest {
            var confirmed: Boolean? = null
            unlock.start(this, "vin") {
                confirmed = unlock.awaitReturnSignal(2_000L, afterReport = true, minTickMs = 5_000L, minSeq = 10L)
            }
            // In-flight callback from pre-report request (seq=9, tick=4999) arrives after reprime: rejected.
            unlock.observeSignal(near = true, far = false, ready = true, sampleTickMs = 4_999L, sampleSeq = 9L)
            runCurrent()
            assertNull("Pre-report in-flight callback must not satisfy post-report confirmation", confirmed)

            // Same-ms pre-report seq (seq=9, tick=5000): still rejected by seq < minSeq.
            unlock.observeSignal(near = true, far = false, ready = true, sampleTickMs = 5_000L, sampleSeq = 9L)
            runCurrent()
            assertNull(confirmed)

            // Genuine post-report reading (seq=10, tick=5000): accepted immediately.
            unlock.observeSignal(near = true, far = false, ready = true, sampleTickMs = 5_000L, sampleSeq = 10L)
            runCurrent()
            assertEquals(true, confirmed)
        }
    }
}
