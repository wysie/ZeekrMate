package com.openzeekr.app.widget

import androidx.test.platform.app.InstrumentationRegistry
import com.openzeekr.app.net.model.BasicVehicleStatusVo
import com.openzeekr.app.net.model.PositionVo
import com.openzeekr.app.net.model.VehicleLocationIssue
import com.openzeekr.app.net.model.VehicleStatusBean
import com.openzeekr.app.remote.CallResult
import com.openzeekr.app.remote.VehicleSnapshot
import kotlinx.coroutines.async
import com.openzeekr.app.ui.carAddressKey
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class WidgetLocationRefreshTest {
    private val context = InstrumentationRegistry.getInstrumentation().context
    private val selection = WidgetSelection(UUID.randomUUID().toString(), "test-car")
    private val coordinates = 1.3 to 103.8
    private val addressKey = carAddressKey(coordinates, Locale.getDefault())
    private val snapshot = VehicleSnapshot(selection.vin, VehicleStatusBean(basicVehicleStatus =
        BasicVehicleStatusVo(position = PositionVo(coordinates.first, coordinates.second))), checkedAt = 100L)

    @After fun clearTestCache() { context.deleteSharedPreferences("zeekrmate_widget_vehicle") }

    private fun setSharing(on: Boolean) =
        WidgetVehicle.rememberControlState(context, selection, mapOf("privacyMode" to if (on) "1" else "0"))

    private fun verifyOrder(sharing: Boolean, reportFirst: Boolean) = runBlocking {
        setSharing(!sharing)
        WidgetVehicle.record(context, selection, snapshot)
        WidgetVehicle.rememberAddress(context, selection, addressKey, "Previous address")
        val gate = CompletableDeferred<Unit>()
        val settings = async(start = CoroutineStart.UNDISPATCHED) {
            gate.await()
            setSharing(sharing)
            CallResult.Ok(Unit)
        }
        if (!reportFirst) {
            gate.complete(Unit)
            settings.join()
        }
        val write = launch(start = CoroutineStart.UNDISPATCHED) {
            WidgetVehicle.recordRefresh(context, selection, snapshot, CallResult.Ok(Unit), settings) { selection }
        }
        if (reportFirst) {
            assertFalse(write.isCompleted)
            gate.complete(Unit)
        }
        write.join()
        // This is also the write path used when a geocoder result arrives late.
        WidgetVehicle.rememberAddress(context, selection, addressKey, "Current address")
        val result = requireNotNull(WidgetVehicle.report(context, selection))
        if (sharing) {
            assertEquals(coordinates, result.position?.coordinates)
            assertEquals("Current address", result.address)
            assertNull(result.locationIssue)
        } else {
            assertNull(result.position)
            assertNull(result.address)
            assertNull(result.addressKey)
            assertEquals(VehicleLocationIssue.PRIVACY, result.locationIssue)
        }
    }

    @Test fun restoreWhenReportArrivesFirst() = verifyOrder(sharing = true, reportFirst = true)
    @Test fun restoreWhenSettingsArriveFirst() = verifyOrder(sharing = true, reportFirst = false)
    @Test fun hideWhenReportArrivesFirst() = verifyOrder(sharing = false, reportFirst = true)
    @Test fun hideWhenSettingsArriveFirst() = verifyOrder(sharing = false, reportFirst = false)

    @Test fun failedSettingsKeepTheReportAndRestrictionUntilRetrySucceeds() = runBlocking {
        setSharing(false)
        val report = snapshot.copy(status = VehicleStatusBean(basicVehicleStatus = BasicVehicleStatusVo(
            position = PositionVo(coordinates.first, coordinates.second), distanceToEmpty = "340")))
        val failed = CompletableDeferred<CallResult<Unit>>(CallResult.Err("Timeout", transient = true))
        assertEquals(WidgetRefreshResult.LOCATION_PENDING,
            WidgetVehicle.recordRefresh(context, selection, report, CallResult.Ok(Unit), failed) { selection })
        val pending = requireNotNull(WidgetVehicle.report(context, selection))
        assertEquals(340.0, requireNotNull(pending.rangeKm), 0.0)
        assertEquals(VehicleLocationIssue.PRIVACY, pending.locationIssue)
        assertNull(pending.position)
        assertNull(pending.address)
        setSharing(true)
        assertEquals(WidgetRefreshResult.UPDATED, WidgetVehicle.recordRefresh(context, selection, report,
            CallResult.Ok(Unit), CompletableDeferred(CallResult.Ok(Unit))) { selection })
        assertEquals(coordinates, WidgetVehicle.report(context, selection)?.position?.coordinates)
    }

    @Test fun changingAccountsWhileSettingsArePendingDiscardsReport() = runBlocking {
        var current = selection
        val settings = CompletableDeferred<CallResult<Unit>>()
        val report = launch(start = CoroutineStart.UNDISPATCHED) {
            WidgetVehicle.recordRefresh(context, selection, snapshot, CallResult.Ok(Unit), settings) { current }
        }
        current = WidgetSelection("another-account", selection.vin)
        settings.complete(CallResult.Ok(Unit))
        report.join()
        assertNull(WidgetVehicle.report(context, selection))
        assertNull(WidgetVehicle.report(context, current))
    }
}
