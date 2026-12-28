package com.openzeekr.app.ble

import android.content.Context
import com.openzeekr.app.config.ConfigStore
import com.openzeekr.app.config.SecretsConfig
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class CalibrationTestControllerTest {

    private fun harness(
        initial: SecretsConfig = SecretsConfig(
            vin = "VIN009",
            userId = "user-1",
            proximityEnabled = true,
            proximitySensitivity = "far",
            lockSensitivity = "far",
        ),
        bleState: MutableStateFlow<DkBleManager.State> = MutableStateFlow(DkBleManager.State.SESSION_READY),
        establishedVin: String? = "VIN009",
        keyTarget: PassiveKeyTarget? = PassiveKeyTarget("user-1", "", "https://example", "VIN009", "dev-1", "dk-1"),
        filesDir: File = File.createTempFile("calib-test", "").apply { delete(); mkdirs(); deleteOnExit() },
    ): Triple<Context, DkBleManager, Pair<ConfigStore, MutableStateFlow<SecretsConfig>>> {
        val ctx = mock(Context::class.java)
        `when`(ctx.filesDir).thenReturn(filesDir)

        val session = mock(DkSession::class.java)
        `when`(session.establishedVin).thenReturn(establishedVin)
        val ble = mock(DkBleManager::class.java)
        `when`(ble.state).thenReturn(bleState)
        `when`(ble.session).thenReturn(session)
        `when`(ble.hasCredential).thenReturn(true)

        val flow = MutableStateFlow(initial)
        `when`(ble.passiveKeyTarget(org.mockito.ArgumentMatchers.any(SecretsConfig::class.java) ?: initial))
            .thenAnswer { inv ->
                val c = inv.getArgument<SecretsConfig>(0)
                keyTarget?.takeIf { it.vin == c.vin && it.userId == c.userId }
            }
        val store = mock(ConfigStore::class.java)
        `when`(store.current()).thenAnswer { flow.value }
        `when`(
            store.setPhoneProximityCalibration(
                anyInt(),
                anyInt(),
                org.mockito.ArgumentMatchers.nullable(String::class.java),
                org.mockito.ArgumentMatchers.nullable(String::class.java),
            ),
        ).thenAnswer { inv ->
            val unlock = inv.getArgument<Int>(0)
            val lock = inv.getArgument<Int>(1)
            val expectedVin = inv.getArgument<String?>(2)
            val expectedUser = inv.getArgument<String?>(3)
            val cur = flow.value
            if ((expectedVin != null && cur.vin != expectedVin) ||
                (expectedUser != null && cur.userId != expectedUser)
            ) {
                false
            } else {
                flow.value = cur.copy(
                    calibNearRssi = unlock,
                    calibFarRssi = lock,
                    calibInsideRssi = 0,
                    calibDirectThresholds = true,
                    proximitySensitivity = "close",
                    lockSensitivity = "close",
                )
                true
            }
        }
        return Triple(ctx, ble, store to flow)
    }

    @Test
    fun phoneCalibrationRecordsTwoSpotsWithCountdownReprimeAndSavesDirectThresholds() = runTest {
        var rssi = -68
        var reprimes = 0
        val (ctx, ble, storePair) = harness()
        val (store, cfgFlow) = storePair
        val controller = CalibrationTestController(
            context = ctx,
            ble = ble,
            scope = this,
            store = store,
            phonePrepSeconds = 2,
            phoneMeasureSeconds = 2,
            phoneSampleIntervalMs = 250L,
            pollRssi = { rssi },
            reprimeRssi = { reprimes++ },
        )

        controller.runPhoneCalibration()
        runCurrent()
        assertTrue(controller.isCalibrating)
        assertEquals(CalibrationTestController.Mode.PHONE, controller.state.value.mode)
        assertEquals(1, controller.state.value.step)
        assertEquals(2, controller.state.value.totalSteps)
        assertEquals(-68, controller.state.value.liveRssi)

        controller.advanceStep()
        runCurrent()
        assertTrue(controller.state.value.preparing)
        advanceTimeBy(2_000L)
        runCurrent()
        assertFalse(controller.state.value.preparing)
        assertTrue(controller.state.value.measuring)
        assertEquals(1, reprimes)

        advanceTimeBy(2_000L)
        runCurrent()
        assertEquals(-68, controller.state.value.measuredUnlockRssi)
        assertEquals(2, controller.state.value.step)

        rssi = -80
        advanceTimeBy(250L)
        runCurrent()
        assertEquals(-80, controller.state.value.liveRssi)

        controller.advanceStep()
        advanceTimeBy(4_000L)
        runCurrent()

        assertEquals(2, reprimes)
        assertFalse(controller.isCalibrating)
        assertEquals(CalibrationTestController.Phase.DONE, controller.state.value.phase)
        assertEquals(-68, controller.state.value.measuredUnlockRssi)
        assertEquals(-80, controller.state.value.measuredLockRssi)
        assertTrue(cfgFlow.value.calibDirectThresholds)
        assertEquals(-68, cfgFlow.value.sensitivityUnlockRssi)
        assertEquals(-80, cfgFlow.value.sensitivityLockRssi)
        assertEquals("close", cfgFlow.value.proximitySensitivity)
        assertEquals("close", cfgFlow.value.lockSensitivity)
    }

    @Test
    fun phoneCalibrationRejectsSentinelZeroAndTooFewSamples() = runTest {
        var rssi = 0 // invalid HCI sentinel
        val (ctx, ble, storePair) = harness()
        val (store, cfgFlow) = storePair
        val controller = CalibrationTestController(
            context = ctx,
            ble = ble,
            scope = this,
            store = store,
            phonePrepSeconds = 0,
            phoneMeasureSeconds = 1,
            phoneSampleIntervalMs = 250L,
            pollRssi = { rssi },
            reprimeRssi = {},
        )

        controller.runPhoneCalibration()
        runCurrent()
        controller.advanceStep()
        advanceTimeBy(1_000L)
        runCurrent()

        assertEquals(CalibrationTestController.Phase.ERROR, controller.state.value.phase)
        assertFalse(cfgFlow.value.isProximityCalibrated)
    }

    @Test
    fun phoneCalibrationAbortsWhenVehicleChangesMidWalk() = runTest {
        var rssi = -68
        val (ctx, ble, storePair) = harness()
        val (store, cfgFlow) = storePair
        val controller = CalibrationTestController(
            context = ctx,
            ble = ble,
            scope = this,
            store = store,
            phonePrepSeconds = 0,
            phoneMeasureSeconds = 1,
            phoneSampleIntervalMs = 250L,
            pollRssi = { rssi },
            reprimeRssi = {},
        )

        controller.runPhoneCalibration()
        runCurrent()
        controller.advanceStep()
        advanceTimeBy(1_000L)
        runCurrent()

        // Switch selected vehicle before step 2 completes.
        cfgFlow.value = cfgFlow.value.copy(vin = "VIN_OTHER")
        rssi = -80
        controller.advanceStep()
        advanceTimeBy(1_000L)
        runCurrent()

        assertEquals(CalibrationTestController.Phase.ERROR, controller.state.value.phase)
        assertFalse(cfgFlow.value.isProximityCalibrated)
    }

    @Test
    fun phoneCalibrationRejectsTooCloseSpotsWithoutOverwritingExistingCalibration() = runTest {
        val existing = SecretsConfig(
            vin = "VIN009",
            userId = "user-1",
            proximityEnabled = true,
            calibNearRssi = -65,
            calibFarRssi = -77,
            calibDirectThresholds = true,
        )
        var rssi = -67
        val (ctx, ble, storePair) = harness(initial = existing)
        val (store, cfgFlow) = storePair
        val controller = CalibrationTestController(
            context = ctx,
            ble = ble,
            scope = this,
            store = store,
            phonePrepSeconds = 0,
            phoneMeasureSeconds = 1,
            phoneSampleIntervalMs = 250L,
            pollRssi = { rssi },
            reprimeRssi = {},
        )

        controller.runPhoneCalibration()
        runCurrent()
        controller.advanceStep()
        advanceTimeBy(1_000L)
        runCurrent()

        rssi = -69 // Only 2 dB weaker (< CALIB_MIN_SPAN_DB = 4)
        controller.advanceStep()
        advanceTimeBy(1_000L)
        runCurrent()

        assertEquals(CalibrationTestController.Phase.ERROR, controller.state.value.phase)
        assertFalse(controller.isCalibrating)
        assertEquals(-65, cfgFlow.value.calibNearRssi)
        assertEquals(-77, cfgFlow.value.calibFarRssi)
    }

    @Test
    fun phoneCalibrationNotesTenDbGapWhenLockSpotIsWithinTenDb() = runTest {
        var rssi = -68
        val (ctx, ble, storePair) = harness()
        val (store, cfgFlow) = storePair
        val controller = CalibrationTestController(
            context = ctx,
            ble = ble,
            scope = this,
            store = store,
            phonePrepSeconds = 0,
            phoneMeasureSeconds = 1,
            phoneSampleIntervalMs = 250L,
            pollRssi = { rssi },
            reprimeRssi = {},
        )

        controller.runPhoneCalibration()
        runCurrent()
        controller.advanceStep()
        advanceTimeBy(1_000L)
        runCurrent()

        rssi = -74 // 6 dB gap: valid (>= 4), effective lock clamps to -78 (10 dB gap)
        controller.advanceStep()
        advanceTimeBy(1_000L)
        runCurrent()

        assertEquals(CalibrationTestController.Phase.DONE, controller.state.value.phase)
        assertEquals(-68, cfgFlow.value.sensitivityUnlockRssi)
        assertEquals(-78, cfgFlow.value.sensitivityLockRssi)
        assertTrue(controller.state.value.message.contains("-78 dBm"))
        assertTrue(controller.state.value.message.contains("10 dB"))
    }

    @Test
    fun savedCarTableRequiresMatchingTargetMetadataAndExactLength() = runTest {
        val dir = File.createTempFile("calib-meta", "").apply { delete(); mkdirs(); deleteOnExit() }
        val targetA = PassiveKeyTarget("user-1", "", "https://example", "VIN_A", "dev-1", "dk-A")
        val targetB = PassiveKeyTarget("user-1", "", "https://example", "VIN_B", "dev-1", "dk-B")

        // Legacy file without metadata is ineligible for replay.
        File(dir, "selfcalib_table.bin").writeBytes(ByteArray(CalibrationTestController.CAR_TABLE_BYTES))
        val (ctxLegacy, bleLegacy, storeLegacy) = harness(
            initial = SecretsConfig(vin = "VIN_A", userId = "user-1"),
            establishedVin = "VIN_A",
            keyTarget = targetA,
            filesDir = dir,
        )
        val legacyCtrl = CalibrationTestController(ctxLegacy, bleLegacy, this, storeLegacy.first)
        assertFalse(legacyCtrl.state.value.hasTableFor(targetA))

        // With valid 200B table + targetA metadata: eligible for targetA ONLY, never targetB.
        File(dir, "selfcalib_meta.txt").writeText(CalibrationTestController.targetKey(targetA))
        val boundCtrl = CalibrationTestController(ctxLegacy, bleLegacy, this, storeLegacy.first)
        assertTrue(boundCtrl.state.value.hasTableFor(targetA))
        assertFalse(boundCtrl.state.value.hasTableFor(targetB))
    }
}
