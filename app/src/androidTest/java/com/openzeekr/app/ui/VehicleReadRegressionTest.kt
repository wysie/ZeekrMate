package com.openzeekr.app.ui

import android.content.Context
import android.content.SharedPreferences
import androidx.test.platform.app.InstrumentationRegistry
import com.openzeekr.app.config.ConfigStore
import com.openzeekr.app.net.ApiClient
import com.openzeekr.app.net.TspApi
import com.openzeekr.app.net.model.*
import com.openzeekr.app.remote.*
import com.openzeekr.app.util.Logx
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.After
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class VehicleReadRegressionTest {
    @Test fun portClosureRechecksTheCableAndRejectsStaleOrSupersededReadings() {
        val now = 1_800_000_000_000L
        val disconnected = ElectricStatusVo(chargeLidAcStatus = "1", statusOfChargerConnection = "0")
        fun reading(ev: ElectricStatusVo, at: Long? = now) =
            VehicleStatusBean(updateTime = at, additionalVehicleStatus = AdditionalStatusVo(electricVehicleStatus = ev))
        val close = ChargeAction.CLOSE_PORT
        assertTrue(reading(disconnected).allowsChargingAction(close, now, now))
        assertFalse(reading(disconnected.copy(dcDcConnectStatus = "1")).allowsChargingAction(close, now, now))
        assertFalse(reading(disconnected.copy(statusOfChargerConnection = null)).allowsChargingAction(close, now, now))
        assertFalse(reading(disconnected, null).allowsChargingAction(close, null, now))
        assertFalse(reading(disconnected).allowsChargingAction(close, now, now + 60_001))
        assertFalse(reading(disconnected).allowsChargingAction(close, now + 1, now))
    }

    @Test fun journeyPagesDistinguishAnEmptyHistoryFromIncompleteData() {
        fun page(text: String) = Journey.parseTripsPage(Json.parseToJsonElement(text))
        assertTrue(page("[]").trips.isEmpty())
        assertTrue(page("""{"records":[],"total":0,"pages":0}""").trips.isEmpty())
        for (data in listOf("""{"total":3}""", """{"warnings":[]}""", """{"records":[],"total":3}""",
            """{"records":[42]}""")) {
            assertTrue(data, runCatching { page(data) }.isFailure)
        }
        assertEquals(7, page("""{"trips":[{"tripId":7}]}""").trips.single().tripId)
        assertEquals(7, page("""{"data":[{"tripId":7}]}""").trips.single().tripId)
    }

    @Test fun sentryHistoryDistinguishesMissingAndEmptyLists() = runBlocking {
        var reply = SentryVideoResp()
        val repo = SentryRepository(store, client { BaseResponse(success = true, data = reply) })
        assertTrue(repo.events(0, 10) is CallResult.Err)
        reply = SentryVideoResp(items = emptyList())
        assertEquals(CallResult.Ok(emptyList<SentryVideoDetail>()), repo.events(0, 10))
    }

    @Test fun rejectedEventReadNeverRequestsAnUpload() = runBlocking {
        val calls = mutableListOf<String>()
        val repo = SentryRepository(store, client { method ->
            calls.add(method)
            BaseResponse(code = "500", msg = "Events unavailable", data = SentryVideoResp())
        })
        assertTrue(repo.prepareDownload(7, 0, 10) is CallResult.Err)
        assertEquals(listOf("sentryEvents"), calls)
    }

    private val context = InstrumentationRegistry.getInstrumentation().context
    private val prefsName = "vehicle-read-" + UUID.randomUUID()
    private val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    @After fun clearPreferences() { context.deleteSharedPreferences(prefsName) }

    private val store = ConfigStore::class.java.getDeclaredConstructor(SharedPreferences::class.java).apply { isAccessible = true }.newInstance(prefs).apply {
        update { it.copy(userId = "fixture", accountUuid = "fixture", accessToken = "fixture", vin = "CAR-A", baseUrl = "http://127.0.0.1:1/") }
    }
    // Exercise the production repositories against a local stand-in for the vehicle service.
    private fun client(handler: (String) -> Any): ApiClient {
        val client = ApiClient::class.java.getDeclaredConstructor(ConfigStore::class.java).apply { isAccessible = true }.newInstance(store)
        val api = Proxy.newProxyInstance(TspApi::class.java.classLoader, arrayOf(TspApi::class.java)) { _, method, _ -> handler(method.name) }
        ApiClient::class.java.getDeclaredField("api").apply { isAccessible = true }.set(client, api)
        return client
    }

    @Test fun omittedDepartureListIsAnErrorAndExplicitEmptyIsValid() = runBlocking {
        var list: List<BookingTravelSetting>? = listOf(BookingTravelSetting(1, "Morning", 1, 1, 1, "07:30", emptyList(), 0))
        val repo = ScheduleRepository(store, client { BaseResponse(success = true, data = list) })
        assertEquals(1, (repo.departures("CAR-A", refreshSession = false) as CallResult.Ok).value.size)
        list = null
        assertTrue(repo.departures("CAR-A", refreshSession = false) is CallResult.Err)
        list = emptyList()
        assertEquals(CallResult.Ok(emptyList<BookingTravelSetting>()), repo.departures("CAR-A", refreshSession = false))
    }

    @Test fun rejectedMatchingReadRetriesWithoutResending() = runBlocking {
        val plan = ChargingPlanV1(command = "start", startTime = "22:00", endTime = "06:00", target = "2", timerId = "2")
        var writes = 0
        var reads = 0
        val repo = ScheduleRepository(store, client {
            when (it) {
                "setChargingPlan" -> { writes++; BaseResponse<Unit>(success = true) }
                "getChargingPlan" -> BaseResponse(success = ++reads == 2, data = plan)
                else -> error(it)
            }
        })
        val result = repo.setChargePlan("CAR-A", true, "22:00", "06:00", false, plan)
        assertEquals(plan, (result as CallResult.Ok).value.confirmedPlan)
        assertEquals(2, reads)
        assertEquals(1, writes)
    }

    @Test fun coldWidgetWaitsForOneCapabilityReadAndUsesTheRightVehicle() = runBlocking {
        val calls = AtomicInteger()
        val gate = java.util.concurrent.CountDownLatch(1)
        val repo = RemoteControlRepository(store, client {
            check(it == "vehicleCapability")
            calls.incrementAndGet()
            check(gate.await(3, java.util.concurrent.TimeUnit.SECONDS))
            BaseResponse(success = true, data = Json.parseToJsonElement(
                """[{"functionCode":"ZK_remote_fridge_control_Advancer","paramCode":"refrigerator"}]"""))
        })
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val caps = CapabilityHolder(repo, scope) { "CAR-A" }
            val pending = checkNotNull(caps.ensureLoaded())
            assertSame(pending, caps.ensureLoaded())
            assertNull(caps.state.value.forVehicle("CAR-A").fridgeProtocol)
            gate.countDown()
            pending.join()
            assertEquals(FridgeProtocol.ZAJ, caps.state.value.forVehicle("CAR-A").fridgeProtocol)
            assertNull(caps.state.value.forVehicle("CAR-B").fridgeProtocol)
            assertNull(caps.ensureLoaded())
            assertEquals(1, calls.get())
        } finally { gate.countDown(); scope.cancel() }
    }

    @Test fun campDiagnosticsFollowExistingReadsAndIgnoreRejectedPayloads() = runBlocking {
        val previous = Logx.isBleEnabled
        val reads = AtomicInteger()
        val repo = RemoteControlRepository(store, client { method ->
            check(method == "vehicleStatus")
            val count = reads.incrementAndGet()
            BaseResponse(success = count != 3, data = buildJsonObject {
                put("vin", "CAR-A")
                putJsonObject("basicVehicleStatus") {
                    put("campVstdModeStatus", count)
                    putJsonObject("position") { put("latitude", 1.234567) }
                }
            })
        })
        try {
            store.update { it.copy(logBle = true, logHttp = false) }
            Logx.setBle(false)
            Logx.clear()
            assertTrue(repo.status() is CallResult.Ok)
            Logx.setBle(true)
            assertTrue(repo.status() is CallResult.Ok)
            assertTrue(repo.status() is CallResult.Err)
            assertEquals(3, reads.get())
            val lines = Logx.dump().lines().filter { "event=VEHICLE_READING" in it }
            assertEquals(2, lines.size)
            assertTrue(lines.first().contains("campVstdModeStatus=2 "))
            assertTrue(lines.last().endsWith("read=STATUS report=unavailable"))
            assertTrue(lines.none { "CAR-A" in it || "1.234567" in it })
        } finally {
            Logx.setBle(previous)
            Logx.clear()
        }
    }

    @Test fun overlappingManualRetriesGetOneNewReading() = runBlocking {
        val reads = AtomicInteger()
        val limits = AtomicInteger()
        val repo = RemoteControlRepository(store, client {
            if (it == "chargeLimit") {
                val limit = if (limits.incrementAndGet() == 1) 800 else 900
                return@client BaseResponse(success = true, data = buildJsonObject { put("soc", limit) })
            }
            check(it == "vehicleStatus")
            reads.incrementAndGet()
            BaseResponse(success = true, data = buildJsonObject { put("updateTime", System.currentTimeMillis()) })
        })
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val holder = VehicleStatusHolder(repo, scope, store)
            holder.refreshForWatch("CAR-A")
            holder.refreshForWatch("CAR-A")
            assertEquals(1, limits.get())
            assertEquals(800, holder.chargeLimit.value?.tenths)
            coroutineScope {
                launch { holder.refreshForWatch("CAR-A", refreshCharging = true) }
                launch { holder.refreshForWatch("CAR-A", refreshClimate = true) }
                launch { holder.refreshForWatch("CAR-A", refreshCharging = true) }
            }
            assertEquals(2, reads.get())
            assertEquals(2, limits.get())
            assertEquals(900, holder.chargeLimit.value?.tenths)
        } finally { scope.cancel() }
    }

    @Test fun lateOwnerVehicleDetailsCannotOverwriteTheSelectedSharedCar() = runBlocking {
        val garage = buildJsonArray {
            add(buildJsonObject { put("vin", "CAR-A"); put("isOwner", true) })
            add(buildJsonObject { put("vin", "CAR-B"); put("isOwner", false) })
        }
        var switched = false
        val repo = RemoteControlRepository(store, client { method ->
            when (method) {
                "vehicleList" -> BaseResponse(success = true, data = garage)
                "vehicleConfig" -> {
                    assertTrue(store.current().isOwner)
                    store.setActiveVehicle("CAR-B")
                    switched = true
                    BaseResponse(success = true, data = buildJsonObject { put("seriesName", "Vehicle A") })
                }
                else -> error(method)
            }
        })
        assertEquals(CallResult.Ok(null), repo.vehicleInfo())
        assertTrue(switched)
        assertEquals("CAR-B", store.current().vin)
        assertFalse(store.current().isOwner)
    }

    @Test fun rejectedLimitWithDataIsUnavailable() = runBlocking {
        val repo = RemoteControlRepository(store, client {
            check(it == "chargeLimit")
            BaseResponse(success = false, message = "Unavailable", data = buildJsonObject { put("soc", 800) })
        })
        assertTrue(repo.chargeLimit("CAR-A") is CallResult.Err)
    }


    @Test fun rejectedUnlockedReadingDoesNotBlockSentry() = runBlocking {
        var accepted = false
        var writes = 0
        val repo = RemoteControlRepository(store, client { method ->
            when (method) {
                "vehicleCapability" -> BaseResponse(success = true, data = Json.parseToJsonElement(
                    """[{"functionCode":"ZK_sentry_mode","paramValueUse":"Y"}]"""))
                "vehicleStatus" -> BaseResponse(success = accepted, data = Json.parseToJsonElement(
                    """{"additionalVehicleStatus":{"drivingSafetyStatus":{"centralLockingStatus":"0"}}}"""))
                "sendControl" -> { writes++; BaseResponse(success = true, data = RemoteControlResponse()) }
                else -> error(method)
            }
        })
        assertTrue(repo.send(Command.SENTINEL_ON) is CallResult.Ok)
        accepted = true
        assertTrue(repo.send(Command.SENTINEL_ON) is CallResult.Err)
        assertEquals(1, writes)
    }

    @Test fun onlyAdvertisedChargingCurrentsReachTheVehicle() = runBlocking {
        store.update { it.copy(devMode = true) }
        var range = "0"
        var writes = 0
        val repo = RemoteControlRepository(store, client { method ->
            when (method) {
                "vehicleCapability" -> BaseResponse(success = true, data = buildJsonArray {
                    add(buildJsonObject { put("functionCode", "C_RCS_7"); put("paramValueUse", range) })
                })
                "sendChargeControl" -> { writes++; BaseResponse(success = true, data = RemoteControlResponse()) }
                else -> error(method)
            }
        })
        suspend fun set(amps: Int) = repo.send(Command.SET_CHARGE_CURRENT, listOf(ServiceParameter("rcs.ac.current", amps.toString())))
        assertTrue(set(16) is CallResult.Err)
        range = "2"
        assertTrue(set(46) is CallResult.Err)
        assertTrue(set(4) is CallResult.Err)
        assertTrue(set(45) is CallResult.Ok)
        store.update { it.copy(devMode = false) }
        assertTrue(set(45) is CallResult.Err)
        assertEquals(1, writes)
    }

    @Test fun secondExportLeavesTheFirstSharedUriIntact() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val first = writeJourneyExport(target, "First trip")
        val second = writeJourneyExport(target, "Second trip")
        try {
            assertNotEquals(first, second)
            fun read(uri: android.net.Uri) = target.contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() }
            assertEquals("First trip", read(first))
            assertEquals("Second trip", read(second))
        } finally {
            target.contentResolver.delete(first, null, null)
            target.contentResolver.delete(second, null, null)
        }
    }
}
