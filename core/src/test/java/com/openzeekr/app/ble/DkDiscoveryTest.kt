package com.openzeekr.app.ble

import android.app.PendingIntent
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import android.bluetooth.le.ScanRecord
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.Intent
import com.openzeekr.app.ble.DkBleManager.PresenceMode
import com.openzeekr.app.ble.DkBleManager.State
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.*
import java.util.UUID

// Synthetic manufacturer payloads. Fixed OpenSSL vectors follow the scanner's
// CipherEngine input order, including its 16-byte truncation of the second argument.
internal object TestCar {
    const val VIN = "ZTEST123456789063"
    const val OTHER_VIN = "ZTEST123456780063"
    const val PAYLOAD = "0001000036333efaf6270123456789abcdef"
    const val OTHER = "0001000036339d5913370123456789abcdef"
    const val ROTATED = "0001000036338700f4121032547698badcfe"

    fun bytes(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    fun key(vin: String = VIN): DkCredential {
        val key = mock(DkCredential::class.java)
        doReturn(vin).`when`(key).vin
        return key
    }

    fun advert(
        address: String = "02:00:00:00:00:01",
        payload: String = PAYLOAD,
        company: Int = 0x06fe,
        rssi: Int = -65,
    ): ScanResult {
        val device = mock(BluetoothDevice::class.java)
        doReturn(address).`when`(device).address
        val record = mock(ScanRecord::class.java)
        doReturn(bytes(payload)).`when`(record).getManufacturerSpecificData(company)
        val result = mock(ScanResult::class.java)
        doReturn(device).`when`(result).device
        doReturn(record).`when`(result).scanRecord
        doReturn(rssi).`when`(result).rssi
        return result
    }
}

class DkDiscoveryTest {
    private val context = mock(Context::class.java)
    private val scanner = mock(BluetoothLeScanner::class.java)
    private val radio: DkBleManager
    private val car = TestCar.advert()
    private val other = TestCar.advert("02:00:00:00:00:02", TestCar.OTHER, rssi = -35)
    private val foreign = TestCar.advert("02:00:00:00:00:03", company = 0x0bfe, rssi = -25)

    init {
        val manager = mock(BluetoothManager::class.java)
        val adapter = mock(BluetoothAdapter::class.java)
        doReturn(manager).`when`(context).getSystemService(Context.BLUETOOTH_SERVICE)
        doReturn(adapter).`when`(manager).adapter
        doReturn(true).`when`(adapter).isEnabled
        doReturn(scanner).`when`(adapter).bluetoothLeScanner
        radio = DkBleManager(context)
        radio.setCredential(TestCar.key())
    }

    @After fun release() = radio.disconnect()

    @Test fun discoverySummaryIncludesOnlyCountsAndTrigger() {
        val stats = DiscoveryStats("walk")
        val data = TestCar.bytes(TestCar.PAYLOAD)
        val wrongSuffix = data.clone().apply { this[4] = 0 }
        for (packet in listOf(null, data.copyOf(8), wrongSuffix, TestCar.bytes(TestCar.OTHER), data)) {
            DkAdvertisement.match(TestCar.VIN, stats) { packet }
        }
        assertEquals(
            "scan=walk results=5 missing=1 incomplete=1 otherVehicle=1 invalidTag=1 checkFailed=0 matched=1",
            stats.summary(),
        )
    }

    @Test fun rejectReversedInputsFromOldFixtureAndAcceptTheScannerVector() {
        val stats = DiscoveryStats("walk")
        // 0.4.33 and 0.4.34 had the two cipher arguments reversed in both code and fixtures.
        val reversed = TestCar.bytes("000100003633ccb16b850123456789abcdef")
        assertNull(DkAdvertisement.match(TestCar.VIN, stats) { reversed })
        assertArrayEquals(
            TestCar.bytes("0123456789abcdef"),
            DkAdvertisement.match(TestCar.VIN, stats) { TestCar.bytes(TestCar.PAYLOAD) },
        )
        assertEquals(1, stats.invalidTag)
        assertEquals(1, stats.matched)
    }

    @Test fun fullVinAndIntactBroadcastRequiredEvenWhenSuffixMatches() {
        val data = TestCar.bytes(TestCar.PAYLOAD)
        fun match(payload: ByteArray?, vin: String = TestCar.VIN) = DkAdvertisement.match(vin, DiscoveryStats("test")) { payload }
        assertArrayEquals(TestCar.bytes("0123456789abcdef"), match(data))
        assertArrayEquals(TestCar.bytes("1032547698badcfe"), match(TestCar.bytes(TestCar.ROTATED)))
        assertNull(match(data, TestCar.OTHER_VIN))
        assertNull(match(data, ""))
        assertNull(match(null))
        for (size in 0..19) if (size != 18) assertNull(match(data.copyOf(size)))
        for (i in 4..17) {
            val corrupt = data.clone()
            corrupt[i] = (corrupt[i].toInt() xor 1).toByte()
            assertNull(match(corrupt))
        }
        val (prefix, mask) = DkAdvertisement.filter(TestCar.VIN)
        assertArrayEquals(TestCar.bytes("000000003633"), prefix)
        assertArrayEquals(TestCar.bytes("00000000ffff"), mask)
    }

    @Test fun strongerUnrelatedDevicesCannotClaimPresenceOrReplaceTheCache() {
        assertNull(radio.primeFromPresence(listOf(other, foreign)))
        assertFalse(radio.carInRange)
        assertFalse(radio.reconnectLast())
        assertSame(car, radio.primeFromPresence(listOf(foreign, car, other)))
        assertTrue(radio.carInRange)
        assertFalse(radio.onPresenceLost(listOf(foreign, other)))
        assertTrue(radio.carInRange)
        assertNull(radio.primeFromPresence(listOf(foreign)))
        openLink()
        assertArrayEquals(TestCar.bytes("0123456789abcdef"), radio.broadcastRnd())
    }

    @Test fun delayedLostAndEngageEventsDoNotSupersedeANewAddressOrKey() {
        val rotated = TestCar.advert("02:00:00:00:00:04", TestCar.ROTATED)
        radio.primeFromPresence(listOf(car))
        radio.primeFromPresence(listOf(rotated))
        assertFalse(radio.onPresenceLost(listOf(car)))
        radio.engageFromPresence(car.device.address)
        assertEquals(State.IDLE, radio.state.value)
        radio.setCredential(TestCar.key(TestCar.OTHER_VIN))
        assertFalse(radio.carInRange)
        assertFalse(radio.reconnectLast())
        assertNull(radio.primeFromPresence(listOf(car, rotated)))
        assertSame(other, radio.primeFromPresence(listOf(other)))
    }

    private fun connectAnswer(result: ScanResult, gatt: BluetoothGatt?): ArgumentCaptor<BluetoothGattCallback> {
        val callback = ArgumentCaptor.forClass(BluetoothGattCallback::class.java)
        val device = result.device
        doReturn(gatt).`when`(device).connectGatt(
            eq(context), eq(false), callback.capture(), eq(BluetoothDevice.TRANSPORT_LE),
        )
        return callback
    }

    private fun openLink(): Pair<BluetoothGatt, BluetoothGattCallback> {
        val gatt = mock(BluetoothGatt::class.java)
        doReturn(true).`when`(gatt).requestMtu(247)
        val callback = connectAnswer(car, gatt)
        assertTrue(radio.reconnectLast())
        assertEquals(State.CONNECTING, radio.state.value)
        callback.value.onConnectionStateChange(gatt, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
        assertEquals(State.CONNECTED, radio.state.value)
        return gatt to callback.value
    }

    @Test fun failureClosesClientBeforeNextPresenceAndOldCallbacksCannotClearNewLink() {
        radio.primeFromPresence(listOf(car))
        val (old, callback) = openLink()
        callback.onServicesDiscovered(old, BluetoothGatt.GATT_SUCCESS) // No digital key service.
        verify(old).disconnect()
        verify(old).close()
        assertEquals(State.ERROR, radio.state.value)
        assertFalse(radio.reconnectLast())
        radio.primeFromPresence(listOf(car))
        val (current, _) = openLink()
        callback.onConnectionStateChange(old, 19, BluetoothProfile.STATE_DISCONNECTED)
        callback.onServicesDiscovered(old, 133)
        assertEquals(State.CONNECTED, radio.state.value)
        verify(current, never()).close()
    }

    @Test fun duplicateMtuCannotStartDiscoveryTwiceAndTheNextConnectionGetsItsOwnAttempt() {
        repeat(2) {
            radio.primeFromPresence(listOf(car))
            val (gatt, callback) = openLink()
            doReturn(true).`when`(gatt).discoverServices()
            callback.onMtuChanged(gatt, 247, BluetoothGatt.GATT_SUCCESS)
            callback.onMtuChanged(gatt, 517, BluetoothGatt.GATT_SUCCESS)
            verify(gatt, times(1)).discoverServices()
            assertEquals(State.CONNECTED, radio.state.value)
            radio.disconnect()
        }
    }

    @Test fun discoveryRefusedReleasesClientEvenIfDisconnectThrows() {
        radio.primeFromPresence(listOf(car))
        val (gatt, callback) = openLink()
        doThrow(SecurityException("permission revoked")).`when`(gatt).disconnect()
        doReturn(false).`when`(gatt).discoverServices()
        callback.onMtuChanged(gatt, 247, BluetoothGatt.GATT_SUCCESS)
        verify(gatt).close()
        assertEquals(State.ERROR, radio.state.value)
        assertFalse(radio.reconnectLast())
    }

    @Test fun refusedClientDoesNotPublishPhantomConnecting() {
        radio.primeFromPresence(listOf(car))
        connectAnswer(car, null)
        assertFalse(radio.reconnectLast())
        assertEquals(State.ERROR, radio.state.value)
        assertFalse(radio.reconnectLast())
    }

    @Test fun volumeShortcutChecksOnlyOurCarAndNeverStartsAConnection() = runTest {
        mockConstruction(ScanSettings.Builder::class.java) { builder, _ ->
            doReturn(builder).`when`(builder).setScanMode(anyInt())
            doReturn(mock(ScanSettings::class.java)).`when`(builder).build()
        }.use {
            mockConstruction(ScanFilter.Builder::class.java) { builder, _ ->
                doReturn(builder).`when`(builder).setManufacturerData(anyInt(), any(), any())
                doReturn(mock(ScanFilter::class.java)).`when`(builder).build()
            }.use {
                assertFalse(radio.isCarPresent(TestCar.OTHER_VIN))
                verifyNoInteractions(scanner)
                val check = async(start = CoroutineStart.UNDISPATCHED) { radio.isCarPresent(TestCar.VIN) }
                val callback = ArgumentCaptor.forClass(ScanCallback::class.java)
                verify(scanner).startScan(anyList(), any(ScanSettings::class.java), callback.capture())
                callback.value.onScanResult(1, other)
                assertFalse(check.isCompleted)
                callback.value.onScanResult(1, car)
                assertTrue(check.await())
                verify(scanner).stopScan(callback.value)
                assertEquals(State.IDLE, radio.state.value)
                assertFalse(radio.carInRange)
                assertFalse(radio.reconnectLast())
                assertFalse(radio.isCarPresent(TestCar.VIN)) // timeout without a fresh advert
                verify(scanner, times(2)).stopScan(any(ScanCallback::class.java))
            }
        }
    }

    @Test fun foregroundScanSkipsWrongCarAndIgnoresLateScanErrors() {
        val settings = mock(ScanSettings::class.java)
        mockConstruction(ScanSettings.Builder::class.java) { builder, _ ->
            doReturn(builder).`when`(builder).setScanMode(anyInt())
            doReturn(settings).`when`(builder).build()
        }.use {
            radio.connect(null, diagnostic = true)
            val callback = ArgumentCaptor.forClass(ScanCallback::class.java)
            verify(scanner).startScan(isNull(), eq(settings), callback.capture())
            `when`(other.scanRecord!!.deviceName).thenReturn("Zeekr063")
            `when`(foreign.scanRecord!!.deviceName).thenReturn("VOLVO316")
            callback.value.onScanResult(1, foreign)
            callback.value.onScanResult(1, other)
            assertEquals(State.SCANNING, radio.state.value)
            val gatt = mock(BluetoothGatt::class.java)
            connectAnswer(car, gatt)
            callback.value.onScanResult(1, car)
            assertEquals(State.CONNECTING, radio.state.value)
            callback.value.onScanFailed(2)
            assertEquals(State.CONNECTING, radio.state.value)
        }
    }

    @Suppress("DEPRECATION")
    @Test fun failedHandshakeReleasesGattAndAnotherMatchCanConnect() = runBlocking {
        mockConstruction(RealDkSession::class.java).use {
            val session = radio.session as RealDkSession
            doThrow(IllegalStateException("test rejection")).`when`(session).establish()
            radio.primeFromPresence(listOf(car))
            val (old, callback) = openLink()
            val service = mock(BluetoothGattService::class.java)
            val channel = mock(BluetoothGattCharacteristic::class.java)
            val descriptor = mock(BluetoothGattDescriptor::class.java)
            doReturn(service).`when`(old).getService(UUID.fromString(DkProtocol.SERVICE_UUID))
            doReturn(channel).`when`(service).getCharacteristic(any(UUID::class.java))
            doReturn(descriptor).`when`(channel).getDescriptor(any(UUID::class.java))
            doReturn(true).`when`(old).setCharacteristicNotification(channel, true)
            doAnswer {
                callback.onDescriptorWrite(old, descriptor, BluetoothGatt.GATT_SUCCESS)
                true
            }.`when`(old).writeDescriptor(descriptor)
            callback.onServicesDiscovered(old, BluetoothGatt.GATT_SUCCESS)
            withTimeout(5_000) { radio.state.first { it == State.ERROR } }
            assertTrue(radio.lastError.orEmpty().contains("test rejection"))
            verify(old).close()
            assertNull(radio.broadcastRnd())
            assertFalse(radio.reconnectLast())
            val fresh = TestCar.advert("02:00:00:00:00:04", TestCar.ROTATED)
            val nextGatt = mock(BluetoothGatt::class.java)
            val next = connectAnswer(fresh, nextGatt)
            assertSame(fresh, radio.primeFromPresence(listOf(foreign, fresh)))
            radio.engageFromPresence(fresh.device.address)
            assertNotNull(next.value)
            assertEquals(State.CONNECTING, radio.state.value)
            assertArrayEquals(TestCar.bytes("1032547698badcfe"), radio.broadcastRnd())
            callback.onConnectionStateChange(old, 19, BluetoothProfile.STATE_DISCONNECTED)
            assertEquals(State.CONNECTING, radio.state.value)
        }
    }

    private fun withPresenceMocks(block: () -> Unit) {
        val pending = mock(PendingIntent::class.java)
        mockStatic(PendingIntent::class.java).use { pendingStatic ->
            pendingStatic.`when`<PendingIntent> {
                PendingIntent.getBroadcast(any(), anyInt(), any(), anyInt())
            }.thenReturn(pending)
            mockConstruction(Intent::class.java) { intent, _ ->
                doReturn(intent).`when`(intent).setAction(any())
            }.use {
                mockConstruction(ScanSettings.Builder::class.java) { builder, _ ->
                    doReturn(builder).`when`(builder).setScanMode(anyInt())
                    doReturn(builder).`when`(builder).setCallbackType(anyInt())
                    doReturn(builder).`when`(builder).setMatchMode(anyInt())
                    doReturn(builder).`when`(builder).setNumOfMatches(anyInt())
                    doReturn(mock(ScanSettings::class.java)).`when`(builder).build()
                }.use {
                    mockConstruction(ScanFilter.Builder::class.java) { builder, _ ->
                        doReturn(builder).`when`(builder).setManufacturerData(anyInt(), any(), any())
                        doReturn(mock(ScanFilter::class.java)).`when`(builder).build()
                    }.use {
                        doReturn(0).`when`(scanner).startScan(anyList(), any(ScanSettings::class.java), eq(pending))
                        block()
                    }
                }
            }
        }
    }

    @Test fun switchingPresenceModeWhileDisconnectedClearsStalePresence() = withPresenceMocks {
        assertTrue(radio.armPresenceScan(PresenceMode.WALKING))
        assertSame(car, radio.primeFromPresence(listOf(car)))
        assertTrue(radio.carInRange)
        // Re-registering while disconnected stops the old hardware scan (making its MATCH_LOST impossible).
        assertTrue(radio.armPresenceScan(PresenceMode.BACKGROUND))
        assertFalse(radio.carInRange)
    }

    @Test fun disconnectAfterPresenceModeSwitchWithoutFreshMatchClearsStalePresence() = withPresenceMocks {
        assertTrue(radio.armPresenceScan(PresenceMode.WALKING))
        assertSame(car, radio.primeFromPresence(listOf(car)))
        val (gatt, callback) = openLink()
        // Mode switch while connected (e.g. sig-active exiting WALKING -> BACKGROUND as user walks away).
        assertTrue(radio.armPresenceScan(PresenceMode.BACKGROUND))
        assertTrue(radio.carInRange)
        // Link times out (status=8) before the new BACKGROUND scan ever sees the car -> clear stale presence.
        callback.onConnectionStateChange(gatt, 8, BluetoothProfile.STATE_DISCONNECTED)
        assertFalse(radio.carInRange)
    }

    @Test fun disconnectAfterPresenceModeSwitchWithFreshMatchPreservesPresence() = withPresenceMocks {
        assertTrue(radio.armPresenceScan(PresenceMode.WALKING))
        assertSame(car, radio.primeFromPresence(listOf(car)))
        val (gatt, callback) = openLink()
        assertTrue(radio.armPresenceScan(PresenceMode.BACKGROUND))
        // New BACKGROUND registration confirms the car is still nearby.
        assertSame(car, radio.primeFromPresence(listOf(car)))
        callback.onConnectionStateChange(gatt, 8, BluetoothProfile.STATE_DISCONNECTED)
        assertTrue(radio.carInRange)
    }

    @Test fun retainRangeHintPreservesHomeAndWatchPresenceWhileSetupFailureAndScanFailuresClearStalePresence() = withPresenceMocks {
        assertTrue(radio.armPresenceScan(PresenceMode.WALKING))
        assertSame(car, radio.primeFromPresence(listOf(car)))
        assertTrue(radio.carInRange)

        // Home exclusion / watch loan disconnects and switches to BACKGROUND with retainRangeHint=true.
        radio.disconnect(preserveRangeHint = true)
        assertTrue(radio.armPresenceScan(PresenceMode.BACKGROUND, retainRangeHint = true))
        assertTrue(radio.carInRange)

        // Ordinary disconnect after an unconfirmed mode switch clears stale presence.
        radio.disconnect()
        assertFalse(radio.carInRange)

        // Setup failure (e.g. missing DK service) after an unconfirmed mode switch also clears presence.
        assertSame(car, radio.primeFromPresence(listOf(car)))
        val (gatt, callback) = openLink()
        assertTrue(radio.armPresenceScan(PresenceMode.WALKING))
        callback.onServicesDiscovered(gatt, BluetoothGatt.GATT_SUCCESS)
        assertEquals(State.ERROR, radio.state.value)
        assertFalse(radio.carInRange)

        // Repeated scan failures (3x) drop stale presence while a single error preserves it.
        assertSame(car, radio.primeFromPresence(listOf(car)))
        assertTrue(radio.carInRange)
        val scanCb = ArgumentCaptor.forClass(ScanCallback::class.java)
        repeat(2) {
            radio.connect(null, background = true)
            verify(scanner, times(it + 1)).startScan(anyList(), any(ScanSettings::class.java), scanCb.capture())
            scanCb.value.onScanFailed(ScanCallback.SCAN_FAILED_INTERNAL_ERROR)
            assertTrue("Single/second scan error must not clear confirmed presence", radio.carInRange)
        }
        radio.connect(null, background = true)
        verify(scanner, times(3)).startScan(anyList(), any(ScanSettings::class.java), scanCb.capture())
        scanCb.value.onScanFailed(ScanCallback.SCAN_FAILED_INTERNAL_ERROR)
        assertFalse("Three consecutive scan failures must clear stale presence", radio.carInRange)
    }

    @Test fun refreshAdapterStateWhenBluetoothUnavailableDisarmsPresenceScan() = withPresenceMocks {
        assertTrue(radio.armPresenceScan(PresenceMode.BACKGROUND))
        assertTrue(radio.presenceArmed)
        val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        doReturn(false).`when`(adapter).isEnabled
        radio.refreshAdapterState()
        assertFalse(radio.adapterEnabled.value)
        assertFalse(radio.presenceArmed)
    }

    @Test fun stalePresenceRegistrationCannotMutateRangeOrDropReplacement() = withPresenceMocks {
        // Before any v0.4.81 registration is armed, a legacy untagged (-1L) callback is accepted.
        assertTrue(radio.matchesPresenceRegistration(-1L))

        assertTrue(radio.armPresenceScan(PresenceMode.WALKING))
        val reg1 = radio.currentPresenceRegistrationId
        assertTrue(reg1 > 0L)
        assertFalse("Legacy untagged callbacks must be rejected after arming a tagged scan",
            radio.matchesPresenceRegistration(-1L))
        assertNotNull(radio.primeFromPresenceDetailed(listOf(car), reg1))
        assertTrue(radio.carInRange)

        // Replace registration with BACKGROUND mode.
        assertTrue(radio.armPresenceScan(PresenceMode.BACKGROUND))
        val reg2 = radio.currentPresenceRegistrationId
        assertTrue(reg2 > reg1)
        assertFalse(radio.carInRange)

        // Late FIRST_MATCH / MATCH_LOST / error from retired reg1 must not touch reg2.
        assertNull(radio.primeFromPresenceDetailed(listOf(car), reg1))
        assertFalse(radio.carInRange)
        assertFalse(radio.onPresenceScanDropped(reg1))
        assertTrue(radio.presenceArmed)
        assertEquals(reg2, radio.currentPresenceRegistrationId)

        // Active reg2 matches normally, and a late MATCH_LOST from reg1 cannot clear it.
        assertNotNull(radio.primeFromPresenceDetailed(listOf(car), reg2))
        assertTrue(radio.carInRange)
        assertFalse(radio.onPresenceLost(listOf(car), reg1))
        assertTrue(radio.carInRange)

        // Active reg2 drop disarms cleanly; delayed reg2 callbacks afterwards are rejected.
        assertTrue(radio.onPresenceScanDropped(reg2))
        assertFalse(radio.presenceArmed)
        assertEquals(0L, radio.currentPresenceRegistrationId)
        assertNull(radio.primeFromPresenceDetailed(listOf(car), reg2))
        assertFalse(radio.carInRange)
    }

    @Test fun bufferedRssiSampleCarriesCaptureTimestampAndSequence() {
        assertSame(car, radio.primeFromPresence(listOf(car)))
        val (gatt, callback) = openLink()
        doReturn(true).`when`(gatt).readRemoteRssi()
        mockStatic(android.os.SystemClock::class.java).use { clock ->
            clock.`when`<Long> { android.os.SystemClock.elapsedRealtime() }.thenReturn(12_345L)
            // Cold poll initiates request seq=1 and returns null.
            assertNull(radio.pollRemoteRssiSample())
            callback.onReadRemoteRssi(gatt, -62, BluetoothGatt.GATT_SUCCESS)
            val reading = radio.pollRemoteRssiSample()
            assertNotNull(reading)
            assertEquals(-62, reading!!.rssi)
            assertEquals(12_345L, reading.atTickMs)
            assertEquals(1L, reading.seq)
            // Re-prime clears any buffered sample and advances the minimum sequence.
            callback.onReadRemoteRssi(gatt, -60, BluetoothGatt.GATT_SUCCESS)
            val minSeq = radio.reprimeRemoteRssi()
            assertTrue(minSeq > reading.seq)
            assertNull("reprimeRemoteRssi must drain any pre-report buffered sample", radio.pollRemoteRssiSample())
            callback.onReadRemoteRssi(gatt, -64, BluetoothGatt.GATT_SUCCESS)
            val post = radio.pollRemoteRssiSample()
            assertNotNull(post)
            assertTrue(post!!.seq >= minSeq)
        }
    }

    @Test fun legacyPresenceDropReturnsTrueAndRetiresLegacyEligibility() = withPresenceMocks {
        assertTrue(radio.matchesPresenceRegistration(-1L))
        assertTrue(radio.hasPresenceRegistration)
        assertTrue("Valid legacy controller drop must return true so receiver restarts service",
            radio.onPresenceScanDropped(-1L))
        assertFalse("Legacy eligibility must be permanently retired after disarm/drop",
            radio.matchesPresenceRegistration(-1L))
        assertFalse(radio.hasPresenceRegistration)
        assertFalse("Second legacy drop after retirement must be ignored", radio.onPresenceScanDropped(-1L))
    }

    @Test fun persistedPresenceRegistrationSurvivesRestartAndUsesUniqueUriIdentity() {
        val prefsMap = mutableMapOf<String, Any>()
        val editor = mock(android.content.SharedPreferences.Editor::class.java)
        doAnswer { prefsMap[it.getArgument(0)] = it.getArgument<Long>(1); editor }.`when`(editor).putLong(anyString(), anyLong())
        doAnswer { prefsMap[it.getArgument(0)] = it.getArgument<Boolean>(1); editor }.`when`(editor).putBoolean(anyString(), anyBoolean())
        doReturn(true).`when`(editor).commit()
        val prefs = mock(android.content.SharedPreferences::class.java)
        doReturn(editor).`when`(prefs).edit()
        doAnswer { prefsMap[it.getArgument(0)] as? Long ?: it.getArgument<Long>(1) }.`when`(prefs).getLong(anyString(), anyLong())
        doAnswer { prefsMap[it.getArgument(0)] as? Boolean ?: it.getArgument<Boolean>(1) }.`when`(prefs).getBoolean(anyString(), anyBoolean())
        doReturn(prefs).`when`(context).getSharedPreferences(eq("dk_presence_reg"), anyInt())

        val uris = mutableListOf<String>()
        val reqCodes = mutableListOf<Int>()
        val createdPis = mutableMapOf<Pair<Int, String?>, PendingIntent>()
        mockStatic(android.net.Uri::class.java).use { uriStatic ->
            uriStatic.`when`<android.net.Uri> { android.net.Uri.parse(anyString()) }.thenAnswer { inv ->
                val s = inv.getArgument<String>(0)
                uris += s
                mock(android.net.Uri::class.java).also { doReturn(s).`when`(it).toString() }
            }
            val intentData = java.util.IdentityHashMap<Intent, String?>()
            mockConstruction(Intent::class.java) { intent, _ ->
                doReturn(intent).`when`(intent).setAction(any())
                doAnswer { inv ->
                    intentData[intent] = inv.getArgument<android.net.Uri?>(0)?.toString()
                    intent
                }.`when`(intent).setData(any())
            }.use {
                mockStatic(PendingIntent::class.java).use { piStatic ->
                    piStatic.`when`<PendingIntent> {
                        PendingIntent.getBroadcast(any(), anyInt(), any(), anyInt())
                    }.thenAnswer { inv ->
                        val rc = inv.getArgument<Int>(1)
                        val intent = inv.getArgument<Intent>(2)
                        val flags = inv.getArgument<Int>(3)
                        reqCodes += rc
                        val key = rc to intentData[intent]
                        if (flags and PendingIntent.FLAG_NO_CREATE != 0) createdPis[key]
                        else createdPis.getOrPut(key) { mock(PendingIntent::class.java) }
                    }
                    mockConstruction(ScanSettings.Builder::class.java) { builder, _ ->
                        doReturn(builder).`when`(builder).setScanMode(anyInt())
                        doReturn(builder).`when`(builder).setCallbackType(anyInt())
                        doReturn(builder).`when`(builder).setMatchMode(anyInt())
                        doReturn(builder).`when`(builder).setNumOfMatches(anyInt())
                        doReturn(mock(ScanSettings::class.java)).`when`(builder).build()
                    }.use {
                        mockConstruction(ScanFilter.Builder::class.java) { builder, _ ->
                            doReturn(builder).`when`(builder).setManufacturerData(anyInt(), any(), any())
                            doReturn(mock(ScanFilter::class.java)).`when`(builder).build()
                        }.use {
                            doReturn(0).`when`(scanner).startScan(anyList(), any(ScanSettings::class.java), any(PendingIntent::class.java))
                            val cred = TestCar.key()
                            val firstManager = DkBleManager(context, kotlinx.coroutines.Dispatchers.Unconfined).apply {
                                setCredential(cred)
                            }
                            assertTrue(firstManager.armPresenceScan(PresenceMode.WALKING))
                            val reg1 = firstManager.currentPresenceRegistrationId
                            assertTrue(firstManager.armPresenceScan(PresenceMode.BACKGROUND))
                            val reg2 = firstManager.currentPresenceRegistrationId
                            assertEquals(reg1 + 1L, reg2)
                            assertTrue(uris.contains("zeekrmate://presence/$reg1"))
                            assertTrue(uris.contains("zeekrmate://presence/$reg2"))
                            assertTrue("Tagged registrations must not reuse legacy 0x2ee5 request code",
                                reqCodes.filter { it == 0x2ee6 }.size >= 2)

                            // Simulate fresh process restart: presenceArmed is false, but persisted reg2 is active.
                            val restarted = DkBleManager(context, kotlinx.coroutines.Dispatchers.Unconfined).apply {
                                setCredential(cred)
                            }
                            assertFalse(restarted.presenceArmed)
                            assertTrue(restarted.hasPresenceRegistration)
                            assertTrue(restarted.matchesPresenceRegistration(reg2))
                            assertFalse(restarted.matchesPresenceRegistration(reg1))

                            // Disarming after restart stops the exact persisted reg2 PendingIntent.
                            val reg2Pi = createdPis[0x2ee6 to "zeekrmate://presence/$reg2"]!!
                            restarted.disarmPresenceScan()
                            verify(scanner).stopScan(reg2Pi)
                            assertFalse(restarted.hasPresenceRegistration)
                            assertFalse(restarted.matchesPresenceRegistration(reg2))
                        }
                    }
                }
            }
        }
    }
}
