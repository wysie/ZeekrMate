package com.openzeekr.app.remote

import com.openzeekr.app.net.model.BaseResponse
import com.openzeekr.app.net.model.RemoteControlResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import okhttp3.ResponseBody.Companion.toResponseBody
import retrofit2.HttpException
import retrofit2.Response
import org.junit.Test
import org.junit.Assert.assertNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking

class VehicleCommandFeedbackTest {
    @Test fun transientReadsCanRetryWithoutRetryingRefusals() {
        fun http(code: Int) = HttpException(Response.error<Unit>(code, "".toResponseBody()))
        for (code in listOf(408, 429, 502, 503, 504)) assertTrue(http(code).isTransientNetworkFailure())
        for (code in listOf(400, 401, 403, 404)) assertFalse(http(code).isTransientNetworkFailure())
        assertTrue(java.net.SocketTimeoutException().isTransientNetworkFailure())
        assertTrue(java.net.UnknownHostException().isTransientNetworkFailure())
        assertFalse(IllegalStateException("Vehicle rejected request").isTransientNetworkFailure())
        assertFalse(javax.net.ssl.SSLHandshakeException("Untrusted certificate").isTransientNetworkFailure())
    }

    @Test fun sharingAndOtaRequireAnExplicitAcceptance() {
        BaseResponse<Unit>(code = "000000").requireAcknowledgement("Unconfirmed")
        BaseResponse<Unit>(success = true).requireAcknowledgement("Unconfirmed")
        for (reply in listOf(BaseResponse<Unit>(), BaseResponse(success = false, code = "000000"),
                BaseResponse(success = true, code = "DENIED"))) {
            assertThrows(IllegalStateException::class.java) { reply.requireAcknowledgement("Unconfirmed") }
        }
    }

    @Test fun unknownShareRosterCannotConfirmRevocation() {
        val parser = kotlinx.serialization.json.Json
        val owner = com.openzeekr.app.net.model.ShareOwner
        assertNull(owner.rows(parser.parseToJsonElement("""{"other":[]}""")))
        assertEquals(0, owner.rows(parser.parseToJsonElement("""{"records":[]}"""))?.size)
        val rows = owner.rows(parser.parseToJsonElement("""{"list":[{"id":"grant-1"}]}"""))
        assertEquals("grant-1", owner.parseList(rows).single().shareId)
    }

    @Test
    fun requestWithDataStillSurfacesARejection() {
        val response = BaseResponse(code = "037005", msg = "Try again when the vehicle is inactive.",
            data = RemoteControlResponse(operationId = "accepted-id"))
        val failure = assertThrows(IllegalStateException::class.java) { response.commandAcknowledgement("ZAJ") }
        assertEquals("Try again when the vehicle is inactive.", failure.message)
    }

    @Test
    fun explicitFalseAndFailedOperationStatusAreFailures() {
        assertThrows(IllegalStateException::class.java) {
            BaseResponse(success = false, data = RemoteControlResponse()).commandAcknowledgement("ZAJ")
        }
        assertThrows(IllegalStateException::class.java) {
            BaseResponse(code = "000000", data = RemoteControlResponse(status = "FAILED")).commandAcknowledgement("ZAJ")
        }
    }

    @Test
    fun oldRepliesWithDataAndNoSuccessFlagRemainCompatible() {
        val data = RemoteControlResponse(operationId = "accepted-id")
        assertEquals(data, BaseResponse(data = data).commandAcknowledgement("ZAJ"))
        assertEquals("ZAJ", BaseResponse<RemoteControlResponse>(code = "000000").commandAcknowledgement("ZAJ").serviceId)
    }

    @Test
    fun delayedFridgeReportMatchesOnlyAfterRequestedSettingsArrive() {
        val pending = FridgeChange.AwaitingReport(on = true, target = 0.0, thermostat = false, duration = 60)
        val initial = FridgeStatus(false, 5.0, 60, false, 30.5)
        assertFalse(pending.matches(initial))
        assertFalse(pending.matches(initial.copy(on = true)))
        assertTrue(pending.matches(initial.copy(on = true, targetTemperature = 0.0)))
    }

    @Test
    fun onlyVehicleReadbackCanConfirmFridgeChange() {
        val off = FridgeStatus(on = false, targetTemperature = 4.0, durationMinutes = 60,
            thermostat = false, currentTemperature = 9.0)
        assertFalse(off.confirms(true, 4.0, false, 60))
        assertFalse(off.copy(on = null).confirms(true, 4.0, false, 60))
        assertFalse(off.copy(on = true).confirms(true, 4.0, false, 120))
        assertTrue(off.copy(on = true, durationMinutes = 120).confirms(true, 4.0, false, 120))
        assertTrue(off.confirms(false, 4.0, false, 60))
    }

    @Test fun partialFridgeSettingsCannotConfirmTheRequestedChange() {
        val pending = FridgeChange.AwaitingReport(true, 4.0, false, 60)
        val full = FridgeStatus(true, 4.0, 60, false, 9.0)
        assertFalse(pending.matches(full.copy(targetTemperature = null)))
        assertFalse(pending.matches(full.copy(durationMinutes = null)))
        assertFalse(pending.matches(full.copy(thermostat = null)))
    }

    @Test fun delayedSentryReadbackAndTimeout() = runBlocking {
        val readings = listOf(null, "0", "1").iterator()
        assertEquals("1", awaitMatchingVehicleReport(1_000, listOf(0, 0, 0), { true },
            read = { readings.next() }, matches = { it == "1" }))
        assertNull(awaitMatchingVehicleReport(20, listOf(0), { true },
            read = { delay(1_000); "1" }, matches = { it == "1" }))
    }

    @Test fun changedSelectionDuringReadCannotConfirmSentry() = runBlocking {
        var selected = true
        assertNull(awaitMatchingVehicleReport(1_000, listOf(0), { selected },
            read = { selected = false; "1" }, matches = { it == "1" }))
    }
}
