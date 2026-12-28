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

        // Shared failure propagates to all waiters and does not poison subsequent retries.
        val failGate = CompletableDeferred<Unit>()
        val failRelease = CompletableDeferred<Unit>()
        val f1 = async {
            runCatching {
                sf.run("k3") {
                    failGate.complete(Unit)
                    failRelease.await()
                    throw IOException("boom")
                }
            }
        }
        failGate.await()
        val f2 = async { runCatching { sf.run("k3") { 77 } } }
        yield()
        failRelease.complete(Unit)
        assertTrue(f1.await().exceptionOrNull() is IOException)
        assertTrue(f2.await().exceptionOrNull() is IOException)
        assertEquals(77, sf.run("k3") { 77 })
    }

    @Test fun concurrentStartupReadsCoalesceDeterministicallyAndRespectMutationsAndSessions() = runBlocking {
        var config = cfg.copy(
            accessToken = "tok1",
            accountUuid = "owner",
            azureHost = "https://unit.invalid",
            overseasAccessKey = "ak",
            overseasSecretKey = "sk",
        )
        val configFlow = MutableStateFlow(config)
        doAnswer { config }.`when`(store).current()
        doReturn(configFlow).`when`(store).config

        val counts = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicInteger>()
        val gates = java.util.concurrent.ConcurrentHashMap<String, Pair<CompletableDeferred<Unit>, CompletableDeferred<Unit>>>()
        var controlStateValue = "0"
        fun gateFor(method: String): Pair<CompletableDeferred<Unit>, CompletableDeferred<Unit>> =
            gates.computeIfAbsent(method) { CompletableDeferred<Unit>() to CompletableDeferred() }
        fun hit(name: String) = counts.computeIfAbsent(name) { java.util.concurrent.atomic.AtomicInteger(0) }.incrementAndGet()

        val api = Proxy.newProxyInstance(TspApi::class.java.classLoader, arrayOf(TspApi::class.java)) { _, method, _ ->
            hit(method.name)
            val snapshotControl = controlStateValue
            gates[method.name]?.let { (entered, release) ->
                entered.complete(Unit)
                runBlocking { release.await() }
            }
            val json = when (method.name) {
                "vehicleList" -> """[{"vin":"first","isOwner":true}]"""
                "vehicleConfig" -> """{"seriesName":"Zeekr 009","exDecoration":{"featureName":"Mineral Green"}}"""
                "remoteControlState" -> """{"vstdModeState":"$snapshotControl"}"""
                "shareAcceptList" -> """{"data":[]}"""
                "shareAccept" -> """{"success":true}"""
                "inboxHome" -> """{"totalUnreadCount":2,"msgTypeList":[]}"""
                "inboxMarkRead" -> """{}"""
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

            // 1. Concurrent vehicleInfo coalesces vehicleList + vehicleConfig with deterministic gate.
            val (vlEntered, vlRelease) = gateFor("vehicleList")
            val i1 = async { control.vehicleInfo() }
            vlEntered.await()
            val i2 = async { control.vehicleInfo() }
            yield()
            kotlinx.coroutines.delay(15)
            vlRelease.complete(Unit)
            gates.remove("vehicleList")
            assertTrue(listOf(i1.await(), i2.await()).all { it is CallResult.Ok && it.value?.model == "Zeekr 009" })
            assertEquals(1, counts["vehicleList"]?.get())
            assertEquals(1, counts["vehicleConfig"]?.get())

            // 2. Concurrent controlState coalesces, while coalesce=false (awaitControlState) never joins pre-command flight.
            val (csEntered, csRelease) = gateFor("remoteControlState")
            val s1 = async { control.controlState("first") }
            csEntered.await()
            val s2 = async { control.controlState("first") }
            yield()
            kotlinx.coroutines.delay(15)
            // Uncoalesced read (used by awaitControlState) runs independently with new state.
            gates.remove("remoteControlState")
            controlStateValue = "1"
            val fresh = control.controlState("first", coalesce = false)
            assertTrue(fresh is CallResult.Ok && fresh.value["vstdModeState"] == "1")
            csRelease.complete(Unit)
            assertTrue(listOf(s1.await(), s2.await()).all { it is CallResult.Ok && it.value["vstdModeState"] == "0" })
            assertEquals(2, counts["remoteControlState"]?.get())

            // 3. ShareRepository.pending coalesces concurrently, and respond() invalidates pre-mutation flight.
            val (shEntered, shRelease) = gateFor("shareAcceptList")
            val sh1 = async { share.pending() }
            shEntered.await()
            val sh2 = async { share.pending() }
            yield()
            kotlinx.coroutines.delay(15)
            gates.remove("shareAcceptList")
            assertTrue(share.respond(ShareInvite(
                shareId = "s1", vin = "first", model = null, ownerName = null, ownerContact = null,
                functionNames = null, startTime = null, endTime = null, expireTime = null, acceptTime = null,
            ), accept = false) is CallResult.Ok)
            // Post-decline refresh must NOT join the still-open pre-decline flight.
            val postDecline = share.pending()
            assertTrue(postDecline is CallResult.Ok)
            shRelease.complete(Unit)
            assertTrue(listOf(sh1.await(), sh2.await()).all { it is CallResult.Ok })
            assertEquals(2, counts["shareAcceptList"]?.get())

            // 4. InboxRepository.pollMessages coalesces inboxHome (no real heartbeat HTTP) and markRead invalidates.
            val (inEntered, inRelease) = gateFor("inboxHome")
            val in1 = async { inbox.pollMessages(InboxPoll()) }
            inEntered.await()
            val in2 = async { inbox.pollMessages(InboxPoll()) }
            yield()
            kotlinx.coroutines.delay(15)
            gates.remove("inboxHome")
            assertTrue(inbox.markRead("m1") is CallResult.Ok)
            val postMark = inbox.pollMessages(InboxPoll())
            assertTrue(postMark is CallResult.Ok)
            inRelease.complete(Unit)
            assertTrue(listOf(in1.await(), in2.await()).all { it is CallResult.Ok })
            assertEquals(2, counts["inboxHome"]?.get())

            // 5. VehicleStatusHolder.refresh coalesces same-session calls, but never across re-login token change or fresh=true.
            val (stEntered, stRelease) = gateFor("vehicleStatus")
            val st1 = async { holder.refresh("first") }
            stEntered.await()
            val st2 = async { holder.refresh("first") }
            yield()
            kotlinx.coroutines.delay(15)
            gates.remove("vehicleStatus")
            // Re-login with a new accessToken must start a distinct flight rather than joining tok1's flight.
            config = config.copy(accessToken = "tok2")
            configFlow.value = config
            val relogin = async { holder.refresh("first") }
            yield()
            kotlinx.coroutines.delay(15)
            stRelease.complete(Unit)
            assertTrue(relogin.await() is CallResult.Ok)
            st1.await()
            st2.await()
            assertEquals(2, counts["vehicleStatus"]?.get())
        } finally {
            holderScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
    }
}
