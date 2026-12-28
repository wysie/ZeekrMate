package com.openzeekr.app.ble

import android.content.Context
import kotlinx.coroutines.flow.first
import com.openzeekr.app.wear.WearLinkArbiter
import android.os.SystemClock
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
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito.*

@OptIn(ExperimentalCoroutinesApi::class)
class WalkAwayControllerTest {
    private val cfg = SecretsConfig(vin = "009", userId = "driver", accessToken = "fixture", proximityEnabled = true)
    private val link = MutableStateFlow(DkBleManager.State.SESSION_READY)
    private val readings = WalkAwayReadings()
    private var rssi: Int? = -94
    private val movement = MutableStateFlow(MotionMonitor.Motion.MOVING)
    private var passive = false
    private var reconnects = 0
    private var restore = false
    private var reject = false
    private var checks = 0
    private var cloudReads = 0
    private var cloudLocks = 0
    private var bluetoothLocks = 0
    private var cloud: ProximityController.LockState? = null
    private var openTrunk = false
    private var omitTrunk = false
    private var checkDelayMs = 0L
    private val inVehicle = MutableStateFlow(false)
    private var excluded = false
    private val home = MutableStateFlow(false)
    private var stopId: String? = null
    private var alert = ""

    private val key = PassiveKeyTarget(cfg.userId, cfg.accountUuid, cfg.baseUrl, cfg.vin, "phone", "key")
    private fun exercise(block: suspend TestScope.(ProximityController) -> Unit) = runTest {
        val radio = mock(DkBleManager::class.java)
        val session = mock(RealDkSession::class.java)
        val motion = mock(MotionMonitor::class.java)
        val store = mock(ConfigStore::class.java)
        doReturn(cfg).`when`(store).current()
        doReturn(MutableStateFlow(cfg)).`when`(store).config
        doReturn(MutableStateFlow(false)).`when`(radio).presence
        doReturn(session).`when`(radio).session
        doReturn(link).`when`(radio).state
        doReturn(MutableStateFlow(true)).`when`(radio).adapterEnabled
        doReturn(key).`when`(radio).passiveKeyTarget(cfg)
        doAnswer { rssi }.`when`(radio).pollRemoteRssi()
        doAnswer { rssi?.let { DkBleManager.RssiReading(it, currentTime + 10_000L, 1L) } }.`when`(radio).pollRemoteRssiSample()
        doReturn(cfg.vin).`when`(session).establishedVin
        doReturn(readings).`when`(session).walkAwayReadingsFor(key)
        doAnswer { bluetoothLocks++; if (reject) ControlResult.WRITE_FAILED else ControlResult.CONFIRMED }.`when`(session)
            .control(DkProtocol.CTRL_LOCK, 1_500L, cfg.vin)
        doReturn(true).`when`(motion).hasSource
        doReturn(movement).`when`(motion).state
        doAnswer { passive }.`when`(motion).requiresMotionFallback
        doAnswer { if (rssi == null) link.value = DkBleManager.State.IDLE; Unit }.`when`(radio).disconnect()
        doAnswer {
            reconnects++
            if (restore) link.value = DkBleManager.State.SESSION_READY
            true
        }.`when`(radio).reconnectLast(anyBoolean())
        doReturn(inVehicle).`when`(motion).inVehicle
        fun parkedSnapshot() = VehicleSnapshot(cfg.vin, VehicleStatusBean(updateTime = System.currentTimeMillis(),
            basicVehicleStatus = BasicVehicleStatusVo(speed = 0, engineStatus = "engine-off"),
            additionalVehicleStatus = AdditionalStatusVo(drivingSafetyStatus = DrivingSafetyStatusVo(
                centralLockingStatus = "0",
                trunkOpenStatus = when {
                    omitTrunk -> null
                    openTrunk -> "1"
                    else -> "0"
                },
            ))))
        val snapshot = MutableStateFlow<VehicleSnapshot?>(null)
        val controller = ProximityController(mock(Context::class.java), store, mock(DkLockController::class.java),
            radio, motion, this, cloudLock = {
                cloudLocks++
                if (!reject) cloud = ProximityController.LockState(true, emptyList())
                !reject
            },
            cloudLockState = { _, _ -> cloudReads++; cloud },
            notifyLockAlert = { title, _, id -> alert = title; stopId = id },
            clearLockAlert = { alert = ""; stopId = null },
            parkedInside = home, parkedZone = { excluded }, proximitySnapshot = snapshot,
            refreshForKeyAction = { checks++; delay(checkDelayMs); val p = parkedSnapshot(); snapshot.value = p; p })
        mockStatic(SystemClock::class.java).use { clock ->
            clock.`when`<Long> { SystemClock.elapsedRealtime() }.thenAnswer { currentTime + 10_000L }
            controller.start()
            try { block(controller) } finally { controller.stop() }
        }
    }

    @Test fun watchHandoverDoesNotLockButNextRealDepartureDoes() = exercise { controller ->
        rssi = -55
        cloud = ProximityController.LockState(false, emptyList())
        runCurrent()
        WearLinkArbiter.suspendForWatch()
        try {
            link.value = DkBleManager.State.IDLE
            advanceTimeBy(8_000)
            assertEquals(0, cloudLocks)
            assertEquals(0, bluetoothLocks)
        } finally { WearLinkArbiter.resume() }
        link.value = DkBleManager.State.SESSION_READY
        advanceTimeBy(2_000)
        link.value = DkBleManager.State.IDLE
        advanceTimeBy(8_000)
        assertEquals(1, cloudLocks)
        assertEquals(AutomaticKeyEvent.Outcome.LOCK_VERIFIED, controller.history.forKey(key).first().single().outcome)
    }

    @Test fun rejectedConnectedLockAndFallbackWarnTheOwner() = exercise {
        reject = true
        rssi = -56
        advanceTimeBy(1_500)
        rssi = -89
        advanceTimeBy(50_000)
        assertEquals(5, bluetoothLocks)
        assertEquals(1, cloudLocks)
        assertEquals("Lock unconfirmed", alert)
    }

    @Test fun rejectedLinkLossLockWarnsTheOwner() = exercise { controller ->
        reject = true
        rssi = -55
        runCurrent()
        link.value = DkBleManager.State.IDLE
        advanceTimeBy(8_000)
        assertEquals(1, cloudLocks)
        assertEquals("Lock unconfirmed", alert)
        val event = controller.history.forKey(key).first().single()
        assertEquals(AutomaticKeyEvent.Trigger.LINK_LOSS, event.trigger)
        assertEquals(AutomaticKeyEvent.Outcome.LOCK_UNCONFIRMED, event.outcome)
    }

    private fun TestScope.walkAwayWithOpenDoor(controller: ProximityController): String {
        val now = System.currentTimeMillis()
        controller.onVehicleLocked(cfg.vin, now - 90_000, manual = true)
        readings.record(BluetoothLockReading(false, now - 4_000))
        cloud = ProximityController.LockState(false, listOf("rear door"))
        rssi = -56
        runCurrent()
        rssi = -81
        advanceTimeBy(5_000)
        assertEquals("Car not locked", alert)
        return requireNotNull(stopId)
    }

    @Test fun stoppingDoorRetryAlsoSurvivesTheLinkDropping() = exercise { controller ->
        val id = walkAwayWithOpenDoor(controller)
        assertTrue(controller.stopRelockWatch(id))
        assertFalse(controller.stopRelockWatch(id))
        assertEquals("Auto-lock stopped", alert)
        assertNull(stopId)
        cloud = ProximityController.LockState(false, emptyList())
        link.value = DkBleManager.State.IDLE
        advanceTimeBy(60_000)
        assertEquals(1, bluetoothLocks)
        assertEquals(0, cloudLocks)
        assertEquals(1, cloudReads)
    }

    @Test fun staleStopCannotCancelTheNextRetry() = exercise { controller ->
        val id = walkAwayWithOpenDoor(controller)
        controller.stop()
        assertNull(stopId)
        advanceTimeBy(6_000) // A new walk, beyond the existing five-second action cooldown.
        controller.start()
        val next = walkAwayWithOpenDoor(controller)
        assertNotEquals(id, next)
        assertFalse(controller.stopRelockWatch(id))
        assertEquals(next, stopId)
        cloud = ProximityController.LockState(false, emptyList())
        advanceTimeBy(26_000)
        assertEquals(3, bluetoothLocks)
        cloud = ProximityController.LockState(true, emptyList())
        advanceTimeBy(26_000)
        assertEquals("Car locked", alert)
        assertNull(stopId)
        assertFalse(controller.stopRelockWatch(next))
    }

    @Test fun laterUnlockRestoresTheConnectedCheckAndLocksOnce() = exercise { controller ->
        val now = System.currentTimeMillis()
        controller.onVehicleLocked(cfg.vin, now - 90_000, manual = true)
        readings.record(BluetoothLockReading(false, now - 4_000))
        cloud = ProximityController.LockState(true, emptyList())
        rssi = -56
        runCurrent()
        rssi = -81
        advanceTimeBy(5_000)
        assertEquals(1, checks)
        assertEquals(1, bluetoothLocks)
        assertEquals(0, cloudLocks)
    }

    @Test fun distantLockedReconnectWithInconclusiveCloudDoesNotLockAgain() = exercise {
        readings.record(BluetoothLockReading(true, System.currentTimeMillis() - 17_000))
        advanceTimeBy(15_500)
        link.value = DkBleManager.State.IDLE
        advanceTimeBy(10_000)
        assertEquals(1, cloudReads)
        assertEquals(0, bluetoothLocks)
        assertEquals(0, cloudLocks)
    }

    @Test fun longDistantSessionWithNoNetworkDoesNotSendOrWarn() = exercise { controller ->
        // The 009 sent one fresh lock at 11:23, then only far signals until 11:37.
        val at = System.currentTimeMillis() - 846_753
        readings.record(BluetoothLockReading(true, at), at + 1_420)
        reject = true
        advanceTimeBy(15_500)
        link.value = DkBleManager.State.IDLE
        advanceTimeBy(10_000)
        assertEquals(1, cloudReads)
        assertEquals(0, cloudLocks + bluetoothLocks)
        assertEquals("", alert)
        assertTrue(controller.history.forKey(key).first().isEmpty())
    }

    private fun ProximityController.unlockThenPartialStatus(at: Long) {
        onVehicleReport(VehicleSnapshot(cfg.vin, VehicleStatusBean(
            updateTime = at, additionalVehicleStatus = AdditionalStatusVo(
                drivingSafetyStatus = DrivingSafetyStatusVo(centralLockingStatus = "0")))))
        onVehicleReport(VehicleSnapshot(cfg.vin, VehicleStatusBean(updateTime = at + 1_000)))
    }

    @Test fun interveningCloudUnlockKeepsBackupEvenAfterAnIncompleteReport() = exercise { controller ->
        val at = System.currentTimeMillis() - 900_000
        readings.record(BluetoothLockReading(true, at), at + 1_000)
        advanceTimeBy(5_000)
        controller.unlockThenPartialStatus(at + 100_000)
        advanceTimeBy(5_000)
        link.value = DkBleManager.State.IDLE
        advanceTimeBy(10_000)
        assertEquals(1, cloudLocks)
    }

    @Test fun noSignalSamplesAndNoCloudReadingKeepTheFallback() = exercise {
        movement.value = MotionMonitor.Motion.STILL
        readings.record(BluetoothLockReading(true, System.currentTimeMillis() - 33_000))
        runCurrent()
        link.value = DkBleManager.State.IDLE
        advanceTimeBy(10_000)
        assertEquals(1, cloudLocks)
    }

    @Test fun unlockDuringReconnectWaitCannotBeErasedByAPartialReport() = exercise { controller ->
        val at = System.currentTimeMillis() - 900_000
        readings.record(BluetoothLockReading(true, at), at + 1_000)
        advanceTimeBy(15_500)
        link.value = DkBleManager.State.IDLE
        advanceTimeBy(3_000)
        assertEquals(0, cloudReads)
        controller.unlockThenPartialStatus(at + 901_000)
        advanceTimeBy(10_000)
        assertEquals(1, cloudLocks)
    }

    @Test fun lossDuringParkedCheckKeepsTheCloudFallback() = exercise { controller ->
        controller.onVehicleLocked(cfg.vin, System.currentTimeMillis() - 90_000, manual = true)
        readings.record(BluetoothLockReading(false, System.currentTimeMillis() - 4_000))
        checkDelayMs = 3_000
        rssi = -56
        runCurrent()
        rssi = -88
        advanceTimeBy(3_000)
        assertEquals(1, checks)
        link.value = DkBleManager.State.IDLE
        advanceTimeBy(4_999)
        assertEquals(0, cloudLocks)
        advanceTimeBy(3_000)
        assertEquals(0, bluetoothLocks)
        assertEquals(1, cloudLocks)
    }

    @Test fun lastMomentUnlockBeforeDisconnectDoesNotLeaveTheCarMarkedLocked() = exercise { controller ->
        val now = System.currentTimeMillis()
        controller.onVehicleLocked(cfg.vin, now - 90_000, manual = true)
        readings.record(BluetoothLockReading(true, now - 60_000))
        rssi = -56
        runCurrent()
        readings.record(BluetoothLockReading(false, now - 1_000))
        link.value = DkBleManager.State.IDLE
        advanceTimeBy(8_000)
        assertEquals(1, cloudLocks)
    }

    @Test fun exclusionStillBlocksBothRoutesAfterASeparateUnlock() = exercise { controller ->
        controller.onVehicleLocked(cfg.vin, System.currentTimeMillis() - 90_000, manual = true)
        readings.record(BluetoothLockReading(false, System.currentTimeMillis() - 4_000))
        excluded = true
        rssi = -56
        runCurrent()
        rssi = -81
        advanceTimeBy(4_000)
        link.value = DkBleManager.State.IDLE
        advanceTimeBy(10_000)
        assertEquals(0, bluetoothLocks)
        assertEquals(0, cloudLocks)
        assertEquals(AutomaticKeyEvent.Outcome.EXCLUDED, controller.history.forKey(key).first().single().outcome)
    }

    @Test fun freshCloudUnlockWinsOverEarlierBluetoothLock() = exercise {
        readings.record(BluetoothLockReading(true, System.currentTimeMillis() - 17_000))
        advanceTimeBy(15_500)
        link.value = DkBleManager.State.IDLE
        cloud = ProximityController.LockState(false, emptyList())
        advanceTimeBy(7_600)
        assertEquals(1, cloudLocks)
    }

    @Test fun wedgedLinkFallsBackOnceAfterFailedReconnect() = exercise {
        wedgeLink()
        assertEquals(0, cloudLocks)
        advanceTimeBy(25_000)
        assertEquals(1, cloudLocks)
    }

    @Test fun restoredWedgeDoesNotLock() = exercise {
        rssi = -55
        restore = true
        advanceTimeBy(1_500)
        rssi = null
        advanceTimeBy(2_000)
        assertTrue(reconnects > 0)
        rssi = -55
        advanceTimeBy(26_000)
        assertEquals(0, cloudLocks + bluetoothLocks)
    }

    @Test fun passiveSensorCanConfirmDepartureWhileStill() = exercise {
        passive = true
        rssi = -55
        advanceTimeBy(2_000)
        movement.value = MotionMonitor.Motion.STILL
        advanceTimeBy(500)
        rssi = -94
        // At +16.0 s (1.3 s after the 15 s idle probe + 200 ms prime), the 1 s idle shortcut must NOT lock.
        advanceTimeBy(16_000)
        assertEquals(0, bluetoothLocks)
        // Once the full 1.5 s deep-far dwell completes, walk-away confirms and locks.
        advanceTimeBy(1_000)
        assertEquals(1, bluetoothLocks)
        assertEquals(1, checks)
    }

    @Test fun lateCloudConfirmationCorrectsHistoryAfterTimeout() = exercise { controller ->
        rssi = -55
        advanceTimeBy(2_000)
        rssi = -94
        advanceTimeBy(13_000)
        assertEquals(AutomaticKeyEvent.Outcome.LOCK_UNCONFIRMED, controller.history.forKey(key).first().single().outcome)
        cloud = ProximityController.LockState(true, emptyList())
        link.value = DkBleManager.State.IDLE
        advanceTimeBy(10_000)
        assertEquals(AutomaticKeyEvent.Outcome.LOCK_VERIFIED, controller.history.forKey(key).first().single().outcome)
    }

    private fun TestScope.wedgeLink() {
        rssi = -55
        cloud = ProximityController.LockState(false, emptyList())
        advanceTimeBy(1_500)
        rssi = null
        advanceTimeBy(8_000)
        assertEquals(1, reconnects)
    }

    @Test fun watchTakingOverDuringReconnectCancelsTheFallback() = exercise {
        wedgeLink()
        WearLinkArbiter.suspendForWatch()
        try {
            advanceTimeBy(30_000)
            assertEquals(0, bluetoothLocks + cloudLocks)
        } finally { WearLinkArbiter.resume() }
    }

    @Test fun parkingAtHomeDuringReconnectCancelsTheFallback() = exercise {
        wedgeLink()
        home.value = true
        advanceTimeBy(30_000)
        assertEquals(0, bluetoothLocks + cloudLocks)
    }

    @Test fun openBootRelockWatchWaitsThroughMissingFieldAndLocksOnlyOnceExplicitlyClosed() = exercise {
        openTrunk = true
        rssi = -55
        advanceTimeBy(2_000)
        rssi = -94
        advanceTimeBy(2_500)
        assertEquals(1, checks)
        assertEquals(0, bluetoothLocks + cloudLocks)
        assertEquals("Car not locked", alert)

        // Poll #1 (25 s): incomplete report with missing trunkOpenStatus -> must NOT lock!
        cloud = ProximityController.LockState(locked = false, openParts = emptyList(), unknownParts = setOf("boot"))
        advanceTimeBy(26_000)
        assertEquals(0, bluetoothLocks + cloudLocks)

        // Poll #2 (50 s): boot still open -> must NOT lock!
        cloud = ProximityController.LockState(locked = false, openParts = listOf("boot"))
        advanceTimeBy(26_000)
        assertEquals(0, bluetoothLocks + cloudLocks)

        // Poll #3 (75 s): boot explicitly closed -> next iteration locks cleanly!
        cloud = ProximityController.LockState(locked = false, openParts = emptyList(), unknownParts = emptySet())
        advanceTimeBy(26_000)
        assertEquals(1, bluetoothLocks)
        assertEquals(0, cloudLocks)
    }

    @Test fun openBootRelockWatchCancelsWhenReturningToDoorAndAbortsOnInUse() = exercise {
        openTrunk = true
        rssi = -55
        advanceTimeBy(2_000)
        rssi = -94
        advanceTimeBy(2_500)
        assertEquals("Car not locked", alert)

        // Return to the car while boot is still open -> relock watch cancels cleanly after 2 close samples.
        rssi = -55
        advanceTimeBy(1_500)
        assertEquals("", alert)
        cloud = ProximityController.LockState(locked = false, openParts = emptyList())
        advanceTimeBy(30_000)
        assertEquals(0, bluetoothLocks + cloudLocks)

        // Walk away again with boot open -> relock watch starts; then vehicle enters IN_USE -> aborts without locking.
        rssi = -94
        advanceTimeBy(2_500)
        assertEquals("Car not locked", alert)
        cloud = ProximityController.LockState(locked = false, openParts = emptyList(), inUse = true)
        advanceTimeBy(26_000)
        assertEquals("", alert)
        assertEquals(0, bluetoothLocks + cloudLocks)
    }

    @Test fun openBootRelockWatchBlocksDuplicateCloudLockAcrossRepeatedLinkDrops() = exercise {
        openTrunk = true
        rssi = -55
        advanceTimeBy(2_000)
        rssi = -94
        advanceTimeBy(2_500)
        assertEquals("Car not locked", alert)

        // Link drop #1 + fringe reconnect + link drop #2 while boot is still open must NOT fire cloudLock.
        cloud = ProximityController.LockState(locked = false, openParts = listOf("boot"))
        link.value = DkBleManager.State.IDLE
        advanceTimeBy(7_000)
        link.value = DkBleManager.State.SESSION_READY
        advanceTimeBy(1_000)
        link.value = DkBleManager.State.IDLE
        advanceTimeBy(7_000)
        assertEquals(0, cloudLocks)
        assertEquals(0, bluetoothLocks)
        assertEquals("Car not locked", alert)
    }

    @Test fun initialInUseDuringVerifyDoesNotRelockAndLinkLossInUseSkipsCloudLock() = exercise {
        // After walk-away BLE lock, verify returns unlocked with inUse=true -> must NOT call relock() on Iteration 1.
        rssi = -55
        advanceTimeBy(2_000)
        cloud = ProximityController.LockState(locked = false, openParts = emptyList(), inUse = true)
        rssi = -94
        advanceTimeBy(4_000)
        assertEquals(1, bluetoothLocks) // initial lock only
        advanceTimeBy(30_000)
        assertEquals(1, bluetoothLocks) // zero relock attempts
        assertEquals(0, cloudLocks)
        assertEquals("", alert)

        // Link loss while car is inUse -> must NOT send cloudLock.
        rssi = -55
        advanceTimeBy(2_000)
        link.value = DkBleManager.State.IDLE
        advanceTimeBy(8_000)
        assertEquals(0, cloudLocks)
    }

    @Test fun unresolvedOpenBootPersistsAcrossReturnAndBlocksLockWhenOmitted() = exercise {
        openTrunk = true
        rssi = -55
        advanceTimeBy(2_000)
        rssi = -94
        advanceTimeBy(2_500)
        assertEquals("Car not locked", alert)
        assertEquals(0, bluetoothLocks)

        // Return to door cancels relockWatch, but boot was never confirmed closed.
        rssi = -55
        advanceTimeBy(1_500)
        assertEquals("", alert)

        // Walk away again while cloud omits trunkOpenStatus (null) -> must stay in watch, NOT send BLE LOCK!
        openTrunk = false
        omitTrunk = true
        rssi = -94
        advanceTimeBy(2_500)
        assertEquals(0, bluetoothLocks + cloudLocks)
        assertEquals("Car not locked", alert)
    }

    @Test fun inVehicleCancelsRelockWatchEvenWhenDisconnected() = exercise {
        openTrunk = true
        rssi = -55
        advanceTimeBy(2_000)
        rssi = -94
        advanceTimeBy(2_500)
        assertEquals("Car not locked", alert)

        // BLE link drops, then phone detects inVehicle=true -> relockWatch cancels even offline!
        link.value = DkBleManager.State.IDLE
        advanceTimeBy(1_000)
        inVehicle.value = true
        advanceTimeBy(1_000)
        assertEquals("", alert)

        // Even if cloud later reports closed & unlocked, zero cloud relocks fire.
        cloud = ProximityController.LockState(locked = false, openParts = emptyList())
        advanceTimeBy(30_000)
        assertEquals(0, bluetoothLocks + cloudLocks)
    }

    @Test fun watchingDoorsClearedAfterRelockWatchFinishesSoNextLinkLossStillLocks() = exercise {
        openTrunk = true
        rssi = -55
        advanceTimeBy(2_000)
        rssi = -94
        advanceTimeBy(2_500)
        assertEquals("Car not locked", alert)

        // Watch finishes via st.locked while BLE stayed connected.
        cloud = ProximityController.LockState(locked = true, openParts = emptyList())
        advanceTimeBy(26_000)
        assertEquals("Car locked", alert)

        // Later trip: returning to the door clears stale connected-lock follow-up, so the next
        // unlocked link-loss walk-away locks cleanly via cloudLock without a false "Car not locked" alert.
        openTrunk = false
        cloud = ProximityController.LockState(locked = false, openParts = emptyList())
        rssi = -55
        advanceTimeBy(2_000)
        link.value = DkBleManager.State.IDLE
        advanceTimeBy(8_000)
        assertEquals(1, cloudLocks)
        assertNotEquals("Car not locked", alert)
    }

    @Test fun unresolvedOpenBootWithInconclusiveCloudOnLinkLossEntersWatchInsteadOfCloudLock() = exercise {
        openTrunk = true
        rssi = -55
        advanceTimeBy(2_000)
        rssi = -94
        advanceTimeBy(2_500)
        assertEquals("Car not locked", alert)

        // Return to door cancels watch while boot remains unresolved.
        rssi = -55
        advanceTimeBy(1_500)
        assertEquals("", alert)

        // Subsequent link loss with inconclusive cloud read (null) must NOT fire cloudLock — starts watch.
        cloud = null
        link.value = DkBleManager.State.IDLE
        advanceTimeBy(8_000)
        assertEquals(0, cloudLocks)
        assertEquals("Car not locked", alert)
    }

    @Test fun returningToDoorDuringVerifyCancelsFollowUpAndPreventsRelockAtDoor() = exercise {
        // Walk away -> BLE lock confirmed -> verifyLockThenArm awaits cloud (returns null for 3 s).
        rssi = -55
        advanceTimeBy(2_000)
        cloud = null
        rssi = -94
        advanceTimeBy(2_500)
        assertEquals(1, bluetoothLocks)

        // Driver returns to the door while verifyLockThenArm is still waiting; cloud then reports unlocked.
        rssi = -55
        advanceTimeBy(1_500)
        cloud = ProximityController.LockState(locked = false, openParts = emptyList())
        advanceTimeBy(12_000)
        // Must NOT start relockWatch or send a second lock while driver is at the door!
        assertEquals(1, bluetoothLocks)
        assertEquals(0, cloudLocks)
        assertEquals("", alert)
    }

    @Test fun externalVehicleLockClearsUnresolvedOpenBoot() = exercise { controller ->
        openTrunk = true
        rssi = -55
        advanceTimeBy(2_000)
        rssi = -94
        advanceTimeBy(2_500)
        assertEquals("Car not locked", alert)

        // Return to door, then car reports an external lock (keyfob / door button).
        rssi = -55
        advanceTimeBy(1_500)
        controller.onVehicleLocked(cfg.vin, System.currentTimeMillis() + 5_000L, manual = false)

        // Later trip with omitted trunkOpenStatus -> must NOT be blocked by stale "boot".
        openTrunk = false
        omitTrunk = true
        cloud = ProximityController.LockState(locked = false, openParts = emptyList(), unknownParts = setOf("boot"))
        link.value = DkBleManager.State.IDLE
        advanceTimeBy(8_000)
        assertEquals(1, cloudLocks)
    }
}
