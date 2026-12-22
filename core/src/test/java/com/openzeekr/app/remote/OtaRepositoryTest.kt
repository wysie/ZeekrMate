package com.openzeekr.app.remote

import com.openzeekr.app.config.*
import com.openzeekr.app.net.*
import com.openzeekr.app.net.model.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import java.lang.reflect.Proxy
import org.junit.Test
import org.junit.Assert.*
import org.mockito.Mockito.*

class OtaRepositoryTest {
    private val vehicle = OtaRepository.Vehicle("CAR-A", "owner", "user")
    private var selected = SecretsConfig(vin = vehicle.vin, accountUuid = vehicle.accountUuid, userId = vehicle.userId)
    private var switchAfterRead = false
    private var order = "order"
    private var versionOk = true
    private val requests = mutableListOf<String>()
    private var time = 0L
    private var garageReads = 0
    private var statusReads = 0
    private var phase = "READY"
    private var id = 101
    private var garageOk = true

    private fun repository(): OtaRepository {
        val config = mock(ConfigStore::class.java)
        doAnswer { selected }.`when`(config).current()
        val client = mock(ApiClient::class.java)
        val api = Proxy.newProxyInstance(TspApi::class.java.classLoader, arrayOf(TspApi::class.java)) { _, method, args ->
            if (method.name.startsWith("ota")) {
                assertEquals(VehicleRequest(vehicle.vin, vehicle.userId), args.filterIsInstance<VehicleRequest>().single())
            }
            if (method.name == "vehicleList") garageReads++
            if (method.name == "otaVersion") statusReads++
            val payload = when (method.name) {
                "vehicleList" -> """[{"vin":"CAR-A","isOwner":true}]"""
                "otaVersion" -> """{
                    "hasNewAssignment":true,"newStatus":"$phase",
                    "assignmentInfo":{"availableAssignmentId":$id,"installationOrderId":"$order"},
                    "currentVehicleVersion":{"displayVersion":"2.3.1"},
                    "targetVehicleVersion":{"displayVersion":"2.3.$id"}
                }"""
                "otaInstallation" -> { requests += (args[1] as OtaInstallRequest).installationOperation; "{}" }
                "otaCancel" -> { requests += "cancel:" + (args[1] as OtaCancelRequest).availableAssignmentId; "{}" }
                "otaDownload" -> { requests += "download"; "{}" }
                else -> error("Unexpected " + method.name)
            }
            if (switchAfterRead && method.name == "otaVersion") selected = selected.copy(accountUuid = "other")
            val accepted = when (method.name) {
                "vehicleList" -> garageOk
                "otaVersion" -> versionOk
                else -> true
            }
            BaseResponse(success = accepted, data = Json.parseToJsonElement(payload))
        } as TspApi
        doReturn(api).`when`(client).api
        return OtaRepository(config, client) { time }
    }

    private suspend fun OtaRepository.shown() = (checkUpdate(vehicle) as CallResult.Ok).value

    @Test fun changedAssignmentOrOrderRequiresReview() = runBlocking {
        val repo = repository()
        val shown = repo.shown()
        id++
        assertTrue(repo.install(vehicle, shown, true) is CallResult.Err)
        assertTrue(repo.cancel(vehicle, shown) is CallResult.Err)
        id--
        order = "replacement"
        assertTrue(repo.install(vehicle, shown, false, "2030-01-01 09:00:00") is CallResult.Err)
        assertTrue(requests.isEmpty())
    }

    @Test fun completedOrMissingOrderCannotBeActioned() = runBlocking {
        val repo = repository()
        val ready = repo.shown()
        phase = "INSTALLATION_COMPLETED"
        for (shown in listOf(ready, repo.shown())) {
            assertTrue(repo.install(vehicle, shown, true) is CallResult.Err)
            assertTrue(repo.cancel(vehicle, shown) is CallResult.Err)
            assertTrue(repo.startDownload(vehicle, shown) is CallResult.Err)
        }
        phase = "READY"
        order = " "
        assertTrue(repo.install(vehicle, repo.shown(), true) is CallResult.Err)
        assertTrue(requests.isEmpty())
    }

    @Test fun refusedReadsAndAccountSwitchBlockDispatch() = runBlocking {
        val repo = repository()
        phase = "NEW"
        val offer = repo.shown()
        garageOk = false
        assertTrue(repo.startDownload(vehicle, offer) is CallResult.Err)
        assertTrue(repo.checkUpdate(vehicle) is CallResult.Err)
        garageOk = true
        versionOk = false
        assertTrue(repo.startDownload(vehicle, offer) is CallResult.Err)
        versionOk = true
        switchAfterRead = true
        assertTrue(repo.startDownload(vehicle, offer) is CallResult.Err)
        assertTrue(requests.isEmpty())
    }

    @Test fun rapidChecksReuseModelCodesOnlyAndExpire() = runBlocking {
        val repo = repository()
        repeat(4) {
            id++
            assertEquals(id.toLong(), repo.shown().availableAssignmentId)
            time += 900
        }
        assertEquals(1, garageReads)
        assertEquals(4, statusReads)
        time = 60_000
        repo.shown()
        assertEquals(2, garageReads)
        selected = selected.copy(accessToken = "changed")
        repo.shown()
        assertEquals(3, garageReads)
    }

    @Test fun eligibleActionsSendOnceEach() = runBlocking {
        val repo = repository()
        phase = "NEW"
        assertTrue(repo.startDownload(vehicle, repo.shown()) is CallResult.Ok)
        phase = "READY"
        assertTrue(repo.install(vehicle, repo.shown(), true) is CallResult.Ok)
        phase = "INSTALLATION_CONSENT_SCHEDULED"
        assertTrue(repo.install(vehicle, repo.shown(), false, "2030-01-01 09:00:00") is CallResult.Ok)
        assertTrue(repo.cancel(vehicle, repo.shown()) is CallResult.Ok)
        assertEquals(listOf("download", "INSTALL", "SCHEDULE_INSTALL", "cancel:101"), requests)
    }
}
