package com.openzeekr.app.ble

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanSettings
import android.content.Context
import com.openzeekr.app.Deps
import com.openzeekr.app.ble.DkBleManager.PresenceMode
import com.openzeekr.app.ble.DkBleManager.State
import com.openzeekr.app.ble.MotionMonitor.Motion
import com.openzeekr.app.ble.MotionMonitor.Source
import com.openzeekr.app.config.ConfigStore
import com.openzeekr.app.config.SecretsConfig
import com.openzeekr.app.wear.WearLinkArbiter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito.*

/** Drive the service and its real callback scanner with virtual time and synthetic advertisements.
 * The Android offloaded scanner remains registered but delivers no presence events. */
@OptIn(ExperimentalCoroutinesApi::class)
class WalkDiscoveryTest {
    private val context = mock(Context::class.java)
    private val scanner = mock(BluetoothLeScanner::class.java)
    private val settings = MutableStateFlow(SecretsConfig(vin = TestCar.VIN, proximityEnabled = true))
    private val home = MutableStateFlow(false)
    private val movement = MutableStateFlow(Motion.STILL)
    private val callbacks = mutableListOf<ScanCallback>()
    private val filterCounts = mutableListOf<Int>()
    private lateinit var radio: DkBleManager
    private lateinit var registered: MutableStateFlow<PresenceMode?>

    private fun simulate(test: suspend TestScope.() -> Unit) = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val adapter = mock(BluetoothAdapter::class.java)
        val manager = mock(BluetoothManager::class.java)
        doReturn(manager).`when`(context).getSystemService(Context.BLUETOOTH_SERVICE)
        doReturn(adapter).`when`(manager).adapter
        doReturn(true).`when`(adapter).isEnabled
        doReturn(scanner).`when`(adapter).bluetoothLeScanner
        doAnswer {
            callbacks += it.getArgument<ScanCallback>(2)
            filterCounts += it.getArgument<List<ScanFilter>?>(0)?.size ?: 0
            Unit
        }.`when`(scanner).startScan(anyList(), any(ScanSettings::class.java), any(ScanCallback::class.java))
        radio = spy(DkBleManager(context, dispatcher))
        radio.setCredential(TestCar.key())
        registered = MutableStateFlow(PresenceMode.BACKGROUND)
        doReturn(registered).`when`(radio).registeredScan
        doAnswer { registered.value }.`when`(radio).presenceMode
        for (mode in PresenceMode.values()) {
            for (retain in listOf(false, true)) {
                doAnswer {
                    registered.value = mode
                    true
                }.`when`(radio).armPresenceScan(mode, retain)
            }
        }
        val deps = mock(Deps::class.java)
        val store = mock(ConfigStore::class.java)
        val motion = mock(MotionMonitor::class.java)
        doReturn(settings).`when`(store).config
        doAnswer { settings.value }.`when`(store).current()
        doReturn(store).`when`(deps).config
        doReturn(radio).`when`(deps).ble
        doReturn(motion).`when`(deps).motion
        doReturn(home).`when`(deps).parkedInKeyExclusion
        doReturn(movement).`when`(motion).state
        doReturn(MutableStateFlow(Source.SIGMOTION)).`when`(motion).sources
        doReturn(Source.SIGMOTION).`when`(motion).source
        val scanSettings = mock(ScanSettings::class.java)
        val filter = mock(ScanFilter::class.java)
        Dispatchers.setMain(dispatcher)
        try {
            val service = ProximityService()
            mockConstruction(ScanSettings.Builder::class.java) { builder, _ ->
                doReturn(builder).`when`(builder).setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                doReturn(scanSettings).`when`(builder).build()
            }.use {
                mockConstruction(ScanFilter.Builder::class.java) { builder, _ ->
                    doReturn(builder).`when`(builder).setManufacturerData(anyInt(), any(), any())
                    doReturn(builder).`when`(builder).setManufacturerData(anyInt(), any())
                    doReturn(builder).`when`(builder).setServiceUuid(any())
                    doReturn(filter).`when`(builder).build()
                }.use {
                    backgroundScope.launch { service.presenceByWalking(deps) { currentTime } }
                    backgroundScope.launch { service.keepConnected(deps) }
                    runCurrent()
                    assertEquals(listOf(1), filterCounts) // initial probe, narrow
                    at(20_001)
                    assertEquals(State.IDLE, radio.state.value)
                    test()
                }
            }
        } finally {
            radio.disconnect()
            WearLinkArbiter.resume()
            Dispatchers.resetMain()
        }
    }

    private fun TestScope.at(ms: Long, next: Motion? = null) {
        advanceTimeBy(ms - currentTime)
        if (next != null) movement.value = next
        runCurrent()
    }

    @Test fun bothRecordedWalksSearchAndOnlyOurCarCanConnect() = simulate {
        // Relative to 09:09:03.460 on Dec 16. The startup scan and the first walk both miss.
        at(181_390, Motion.MOVING)
        assertEquals(State.SCANNING, radio.state.value)
        at(191_605, Motion.STILL)
        at(196_391)
        assertEquals(State.IDLE, radio.state.value)
        at(206_725, Motion.MOVING)
        assertEquals(listOf(1, 2, 2), filterCounts)
        val car = TestCar.advert()
        val foreign = TestCar.advert(company = 0x0bfe, rssi = -20)
        val other = TestCar.advert(payload = TestCar.OTHER, rssi = -30)
        val gatt = mock(BluetoothGatt::class.java)
        val device = car.device
        doReturn(gatt).`when`(device).connectGatt(eq(context), eq(false), any(), eq(BluetoothDevice.TRANSPORT_LE))
        callbacks[1].onScanResult(1, car) // expired callback
        callbacks[2].onBatchScanResults(mutableListOf(foreign, other))
        assertEquals(State.SCANNING, radio.state.value)
        verifyNoInteractions(other.device, foreign.device)
        callbacks[2].onScanResult(1, car)
        callbacks[2].onScanResult(1, car)
        verify(device, times(1)).connectGatt(eq(context), eq(false), any(), eq(BluetoothDevice.TRANSPORT_LE))
        verify(scanner).stopScan(callbacks[2])
        assertEquals(State.CONNECTING, radio.state.value)
        assertFalse(radio.carInRange)
    }

    @Test fun aTimeoutDoesNotRetryOnItsOwnAndBriefStopsCoalesce() = simulate {
        at(50_000, Motion.MOVING)
        at(56_000, Motion.STILL)
        at(56_100, Motion.MOVING)
        at(65_001, Motion.STILL)
        at(66_000, Motion.MOVING)
        assertEquals(2, callbacks.size)
        assertEquals(State.IDLE, radio.state.value)
        at(120_000, Motion.STILL)
        at(3_720_000)
        assertEquals(2, callbacks.size)
        verify(scanner).stopScan(callbacks.last())
    }

    @Test fun homeStopsSearchAndBlocksQueuedResults() = simulate {
        at(50_000, Motion.MOVING)
        home.value = true
        runCurrent()
        verify(scanner).stopScan(callbacks.last())
        callbacks.last().onScanResult(1, TestCar.advert())
        at(60_000, Motion.STILL)
        at(82_000, Motion.MOVING)
        assertEquals(2, callbacks.size)
        assertEquals(State.IDLE, radio.state.value)
    }

    @Test fun watchHandoverAndManualModeCannotStartANewScan() = simulate {
        at(50_000, Motion.MOVING)
        WearLinkArbiter.suspendForWatch()
        callbacks.last().onScanResult(1, TestCar.advert()) // arrives before the collector runs
        assertEquals(State.IDLE, radio.state.value)
        runCurrent()
        at(55_000, Motion.STILL)
        at(72_000, Motion.MOVING)
        assertEquals(2, callbacks.size)
        settings.value = settings.value.withPhoneControl(false)
        WearLinkArbiter.resume()
        at(75_000, Motion.STILL)
        at(100_000, Motion.MOVING)
        assertEquals(2, callbacks.size)
    }

    @Test fun switchingCarsBeforeDeliveryCancelsTheOldMatch() = simulate {
        at(50_000, Motion.MOVING)
        settings.value = settings.value.copy(vin = TestCar.OTHER_VIN)
        callbacks.last().onScanResult(1, TestCar.advert())
        assertEquals(State.IDLE, radio.state.value)
        assertFalse(radio.reconnectLast())
    }

    @Test fun backgroundMatchTakesOverAndLaterStepsLeaveTheLinkAlone() = simulate {
        at(50_000, Motion.MOVING)
        val walk = callbacks.last()
        val car = TestCar.advert()
        val device = car.device
        val gatt = mock(BluetoothGatt::class.java)
        doReturn(gatt).`when`(device).connectGatt(eq(context), eq(false), any(), eq(BluetoothDevice.TRANSPORT_LE))
        assertSame(car, radio.primeFromPresence(listOf(car)))
        radio.engageFromPresence(device.address)
        verify(scanner).stopScan(walk)
        walk.onScanResult(1, car)
        at(52_000, Motion.STILL)
        at(53_000, Motion.MOVING)
        assertEquals(State.CONNECTING, radio.state.value)
        assertEquals(2, callbacks.size)
        verify(device, times(1)).connectGatt(eq(context), eq(false), any(), eq(BluetoothDevice.TRANSPORT_LE))
    }

    @Test fun scannerFailureWaitsForAnotherWalk() = simulate {
        at(50_000, Motion.MOVING)
        callbacks.last().onScanFailed(ScanCallback.SCAN_FAILED_INTERNAL_ERROR)
        assertEquals(State.IDLE, radio.state.value)
        at(80_000, Motion.STILL)
        assertEquals(2, callbacks.size)
        at(85_000, Motion.MOVING)
        assertEquals(3, callbacks.size)
        assertEquals(State.SCANNING, radio.state.value)
    }

    @Test fun lateFailureCannotCancelAReplacementScan() = simulate {
        at(50_000, Motion.MOVING)
        val old = callbacks.last()
        radio.connect(null)
        assertEquals(listOf(1, 2, 1), filterCounts)
        old.onScanFailed(3)
        radio.cancelWalkDiscovery()
        assertEquals(State.SCANNING, radio.state.value)
    }

    @Test fun stalePresenceConnectScanTimeoutClearsCarInRangeAndStopsLoop() = simulate {
        // Simulate a missed hardware MATCH_LOST: carInRange stays true while user walks far away.
        assertNotNull(radio.primeFromPresence(listOf(TestCar.advert())))
        assertTrue(radio.carInRange)
        at(50_000, Motion.MOVING)
        // keepConnected starts one 20 s connect scan because carInRange=true and motion=MOVING.
        assertEquals(2, callbacks.size)
        assertEquals(State.SCANNING, radio.state.value)
        // After 20 s with zero car advertisements, timeout clears stale carInRange quietly (IDLE)
        // and stops looping.
        at(70_001)
        assertEquals(State.IDLE, radio.state.value)
        assertFalse(radio.carInRange)
        // Staying MOVING for 10 more minutes must NOT loop connect scans every 20 s.
        at(670_000)
        assertEquals(2, callbacks.size)
    }

    @Test fun backgroundScanTimeoutDoesNotEmitDemandScanMissAndRespectsPostTimeoutBackoff() = simulate {
        radio.passiveListening = true
        var misses = 0
        val collector = backgroundScope.launch { radio.demandScanMiss.collect { misses++ } }
        runCurrent()
        // Legacy mode (offload off) forces repeated keep-alive connect scans to verify backoff timing.
        settings.value = settings.value.copy(presenceOffloadEnabled = false)
        runCurrent()
        assertEquals(2, callbacks.size) // scan started at t=20_001
        // Timeout at t=40_001 -> must NOT emit demandScanMiss and must wait full 8 s (t=48_001) before retrying!
        at(40_002)
        assertEquals(0, misses)
        assertEquals(State.IDLE, radio.state.value)
        assertEquals(2, callbacks.size)
        at(48_000)
        assertEquals(2, callbacks.size)
        at(48_002)
        assertEquals(3, callbacks.size)
        collector.cancel()
    }

    @Test fun droppedPresenceScanDuringConnectRearmsInPlaceWithoutLosingBackoff() = simulate {
        assertNotNull(radio.primeFromPresence(listOf(TestCar.advert())))
        at(50_000, Motion.MOVING)
        assertEquals(2, callbacks.size)
        assertEquals(State.SCANNING, radio.state.value)
        // Controller drops the offloaded scan mid-connect -> keepConnected re-arms immediately...
        registered.value = null
        at(55_000)
        assertEquals(PresenceMode.BACKGROUND, registered.value)
        assertEquals(State.SCANNING, radio.state.value)
        // ...and if the in-flight scan fails at t=55_000, full 8 s backoff (until 63_000) is preserved!
        callbacks.last().onScanFailed(ScanCallback.SCAN_FAILED_INTERNAL_ERROR)
        at(55_001)
        assertEquals(State.ERROR, radio.state.value)
        assertEquals(2, callbacks.size)
        at(62_999)
        assertEquals(2, callbacks.size)
        at(63_001)
        assertEquals(3, callbacks.size)
    }
}
