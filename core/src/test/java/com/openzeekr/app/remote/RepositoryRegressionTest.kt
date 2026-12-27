package com.openzeekr.app.remote

import com.openzeekr.app.config.*
import com.openzeekr.app.net.*
import com.openzeekr.app.net.model.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito.*
import java.io.IOException
import java.lang.reflect.Proxy

class RepositoryRegressionTest {
    private val cfg = SecretsConfig(vin = "first", userId = "owner")
    private val store = mock(ConfigStore::class.java).also {
        doReturn(cfg).`when`(it).current()
        doReturn(MutableStateFlow(cfg)).`when`(it).config
    }
    private val client = mock(ApiClient::class.java)

    @Test fun rejectedCreateReleasesSlotButLostReceiptHoldsItUntilSignOut() = runBlocking {
        val attempts = mutableListOf<Int>()
        val api = Proxy.newProxyInstance(TspApi::class.java.classLoader, arrayOf(TspApi::class.java)) { _, method, args ->
            when (method.name) {
                "getTravelPlans" -> BaseResponse(success = true, data = emptyList<BookingTravelSetting>())
                "setTravelPlan" -> {
                    attempts += (args[0] as SetTravelPlanRequest).setting.btId
                    if (attempts.size == 2) throw IOException("Connection lost")
                    BaseResponse<SetTravelPlanResponse>()
                }
                else -> error("Unexpected call " + method.name)
            }
        } as TspApi
        doReturn(api).`when`(client).api
        val schedule = ScheduleRepository(store, client)
        val departure = BookingTravelSetting(0, "Trip", 1, 1, 0, "07:30", emptyList(), 0)
        assertTrue(schedule.createDeparture(cfg.vin, departure) is CallResult.Err)
        assertFalse(schedule.hasPendingDeparture(cfg.vin))
        assertTrue(schedule.createDeparture(cfg.vin, departure) is CallResult.Err)
        assertTrue(schedule.hasPendingDeparture(cfg.vin))
        schedule.clearPendingDepartures()
        assertFalse(schedule.hasPendingDeparture(cfg.vin))
        assertEquals(listOf(1, 1), attempts)
    }

    @Test fun knownEquipmentAvoidsNetwork() = runBlocking {
        val caps = VehicleCapabilities(emptySet())
        val control = RemoteControlRepository(store, client) { vin -> caps.takeIf { vin == cfg.vin } }
        assertSame(caps, control.equipmentFor(cfg.vin))
        verifyNoInteractions(client)
    }

    @Test fun callbacksSeeTheNewStateOutsideTheMonitor() = runTest {
        val events = mutableListOf<String>()
        lateinit var holder: VehicleStatusHolder
        fun checkCallback(event: String) {
            assertFalse(Thread.holdsLock(holder))
            assertEquals(2000L, holder.snapshot.value?.status?.updateTime)
            events += event
        }
        holder = VehicleStatusHolder(RemoteControlRepository(store, client), backgroundScope, store,
            onLockTransition = { _, _ -> checkCallback("transition") },
            onLocked = { _, _ -> checkCallback("locked") })
        for (i in 0..1) holder.recordReport(cfg.vin, VehicleStatusBean(
            additionalVehicleStatus = AdditionalStatusVo(drivingSafetyStatus = DrivingSafetyStatusVo(i.toString())),
            updateTime = (i + 1) * 1000L))
        assertEquals(listOf("locked", "transition"), events)
    }

    @Test fun remoteCommandsCarryTheAccountEvenWithAVinOnlyCaller() = runBlocking {
        val targets = mutableListOf<VehicleRequest>()
        val api = Proxy.newProxyInstance(TspApi::class.java.classLoader, arrayOf(TspApi::class.java)) { _, method, args ->
            check(method.name == "sendControl")
            targets += args.filterIsInstance<VehicleRequest>().single()
            BaseResponse<RemoteControlResponse>(success = true)
        } as TspApi
        doReturn(api).`when`(client).api
        val control = RemoteControlRepository(store, client)
        assertTrue(control.send(Command.LOCK) is CallResult.Ok)
        assertTrue(control.send(Command.LOCK, vehicle = VehicleRequest(cfg.vin)) is CallResult.Ok)
        assertEquals(List(2) { VehicleRequest(cfg.vin, cfg.userId) }, targets)
    }

    @Test fun trailingSlashDoesNotChangeVehicleConfigurationPath() = runBlocking {
        val config = cfg.copy(azureHost = "https://unit.invalid/")
        doReturn(config).`when`(store).current()
        var requested: String? = null
        val api = Proxy.newProxyInstance(TspApi::class.java.classLoader, arrayOf(TspApi::class.java)) { _, method, args ->
            val json = when (method.name) {
                "vehicleList" -> """[{"vin":"first","isOwner":true}]"""
                "vehicleConfig" -> { requested = args[0] as String; "{}" }
                else -> error("Unexpected call " + method.name)
            }
            BaseResponse(success = true, data = kotlinx.serialization.json.Json.parseToJsonElement(json))
        } as TspApi
        doReturn(api).`when`(client).api
        RemoteControlRepository(store, client).vehicleInfo()
        assertEquals("https://unit.invalid/overseas-app/ucd/service/vehicle/config/first", requested)
    }

    @Test fun singleFlightCoalescesWaitersAndSurvivesSingleCallerCancellation() = runBlocking {
        val sf = SingleFlight<String, Int>()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val runs = java.util.concurrent.atomic.AtomicInteger(0)

        val first = async {
            sf.run("k") {
                runs.incrementAndGet()
                started.complete(Unit)
                release.await()
                42
            }
        }
        started.await()
        val second = async {
            sf.run("k") {
                runs.incrementAndGet()
                99
            }
        }
        // Let second join the in-flight entry, then cancel first: second must still get 42.
        yield()
        first.cancel()
        release.complete(Unit)
        assertEquals(42, second.await())
        assertEquals(1, runs.get())

        // When all callers cancel, the underlying job cancels too.
        val started2 = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val lone = async {
            sf.run("k2") {
                started2.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    cancelled.complete(Unit)
                }
            }
        }
        started2.await()
        lone.cancel()
        cancelled.await()
    }

    @Test fun concurrentStartupReadsCoalesceIntoSingleNetworkRoundTrip() = runBlocking {
        val config = cfg.copy(
            accessToken = "tok",
            accountUuid = "owner",
            azureHost = "https://unit.invalid",
            overseasAccessKey = "ak",
            overseasSecretKey = "sk",
        )
        doReturn(config).`when`(store).current()
        doReturn(MutableStateFlow(config)).`when`(store).config

        val counts = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicInteger>()
        fun hit(name: String) = counts.computeIfAbsent(name) { java.util.concurrent.atomic.AtomicInteger(0) }.incrementAndGet()
        val api = Proxy.newProxyInstance(TspApi::class.java.classLoader, arrayOf(TspApi::class.java)) { _, method, _ ->
            hit(method.name)
            // Small pause so concurrent callers overlap cleanly on Dispatchers.IO.
            Thread.sleep(60)
            val json = when (method.name) {
                "vehicleList" -> """[{"vin":"first","isOwner":true}]"""
                "vehicleConfig" -> """{"seriesName":"Zeekr 009","exDecoration":{"featureName":"Mineral Green"}}"""
                "remoteControlState" -> """{"vstdModeState":"1"}"""
                "shareAcceptList" -> """{"data":[]}"""
                "inboxHome" -> """{"totalUnreadCount":2,"msgTypeList":[]}"""
                "vehicleStatus" -> """{"updateTime":1000}"""
                else -> error("Unexpected call " + method.name)
            }
            BaseResponse(success = true, data = kotlinx.serialization.json.Json.parseToJsonElement(json))
        } as TspApi
        doReturn(api).`when`(client).api

        val control = RemoteControlRepository(store, client)
        val share = ShareRepository(store, client)
        val inbox = InboxRepository(store, client)
        val holderScope = kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO,
        )
        try {
            val holder = VehicleStatusHolder(control, holderScope, store)

            val infos = listOf(
                async { control.vehicleInfo() },
                async { control.vehicleInfo() },
            ).map { it.await() }
            assertTrue(infos.all { it is CallResult.Ok && it.value?.model == "Zeekr 009" })
            assertEquals(1, counts["vehicleList"]?.get())
            assertEquals(1, counts["vehicleConfig"]?.get())

            val states = listOf(
                async { control.controlState("first") },
                async { control.controlState("first") },
            ).map { it.await() }
            assertTrue(states.all { it is CallResult.Ok && it.value["vstdModeState"] == "1" })
            assertEquals(1, counts["remoteControlState"]?.get())

            val invites = listOf(
                async { share.pending() },
                async { share.pending() },
            ).map { it.await() }
            assertTrue(invites.all { it is CallResult.Ok })
            assertEquals(1, counts["shareAcceptList"]?.get())

            val homes = listOf(
                async { inbox.unreadCount() },
                async { inbox.pollMessages(InboxPoll()) },
            ).map { it.await() }
            assertTrue(homes.all { it is CallResult.Ok })
            assertEquals(1, counts["inboxHome"]?.get())

            val statuses = listOf(
                async { holder.refresh("first") },
                async { holder.refresh("first") },
            ).map { it.await() }
            assertTrue(statuses.all { it is CallResult.Ok })
            assertEquals(1, counts["vehicleStatus"]?.get())
        } finally {
            holderScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
    }
}
