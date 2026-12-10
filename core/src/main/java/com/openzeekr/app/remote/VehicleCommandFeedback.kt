package com.openzeekr.app.remote

import com.openzeekr.app.net.model.BaseResponse
import com.openzeekr.app.net.model.RemoteControlResponse
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import retrofit2.HttpException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

private val successfulCodes = setOf("000000", "0", "200")
private val rejectedCommandStatuses = setOf("fail", "failed", "failure", "error", "rejected", "denied", "timeout")

internal val RemoteControlResponse.isRejected: Boolean
    get() = status?.trim()?.lowercase() in rejectedCommandStatuses

internal fun BaseResponse<*>.requireVehicleAcceptance(fallback: String = "The car didn’t accept the request.") {
    val reportedCode = code?.trim()?.takeIf { it.isNotEmpty() }
    if (success == false || (reportedCode != null && reportedCode !in successfulCodes)) {
        error(vehicleRejection(reportedCode, msg, message, fallback))
    }
}

internal fun BaseResponse<*>.requireAcknowledgement(fallback: String) {
    requireVehicleAcceptance(fallback)
    check(success == true || code?.trim() in successfulCodes) { fallback }
}

internal fun BaseResponse<RemoteControlResponse>.commandAcknowledgement(serviceId: String): RemoteControlResponse {
    requireVehicleAcceptance()
    val reply = data
    if (reply?.isRejected == true) error(vehicleRejection(code, msg, message))
    return reply ?: if (success == true || code?.trim() in successfulCodes || !sessionId.isNullOrBlank()) {
        RemoteControlResponse(serviceId = serviceId)
    } else {
        error(vehicleRejection(code, msg, message, "The server didn’t confirm receipt of the request."))
    }
}

internal fun vehicleRejection(
    code: String?,
    msg: String?,
    message: String?,
    fallback: String = "The car didn’t accept the request.",
): String = when (code?.trim()) {
    "1006708" -> "The vehicle is in use. Try again once it’s parked and inactive."
    "088028" -> "The car isn’t responding to remote requests right now. Wake it and try again."
    else -> listOfNotNull(msg, message).firstOrNull { it.isNotBlank() }?.trim()
        ?: code?.trim()?.takeIf { it.isNotEmpty() && it !in successfulCodes }?.let { "$fallback (Code $it)" }
        ?: fallback
}

internal fun Exception.isTransientNetworkFailure(): Boolean = when (this) {
    is HttpException -> code() == 408 || code() == 429 || code() in 500..599
    is java.net.SocketException, is java.io.InterruptedIOException,
    is UnknownHostException, is java.io.EOFException -> true
    else -> false
}

internal fun Exception.userMessage(): String = when (this) {
    is HttpException -> {
        val body = runCatching {
            response()?.errorBody()?.use { Json.parseToJsonElement(it.string().take(16_384)) as? JsonObject }
        }.getOrNull()
        fun field(name: String) = (body?.get(name) as? JsonPrimitive)?.contentOrNull
        val fallback = when (code()) {
            401 -> "Your session expired. Sign in again and retry."
            403 -> "Your account doesn’t have permission for this action."
            429 -> "Too many requests. Wait a moment and try again."
            in 500..599 -> "Zeekr’s service is temporarily unavailable. Try again shortly."
            else -> "Zeekr’s service couldn’t complete the request. Try again."
        }
        vehicleRejection(field("code"), field("msg"), field("message"), fallback)
    }
    is SocketTimeoutException -> "The request timed out. Check the car’s current state before trying again."
    is UnknownHostException, is ConnectException -> "Couldn’t reach Zeekr’s service. Check your connection and try again."
    else -> message?.takeIf { it.isNotBlank() } ?: "The request couldn’t be completed. Try again."
}


internal suspend fun <T : Any> awaitMatchingVehicleReport(
    timeoutMs: Long,
    pollDelays: List<Long>,
    selected: () -> Boolean,
    read: suspend () -> T?,
    matches: (T) -> Boolean,
): T? = withTimeoutOrNull(timeoutMs) {
    for (gap in pollDelays) {
        delay(gap)
        if (!selected()) return@withTimeoutOrNull null
        val report = read()
        if (!selected()) return@withTimeoutOrNull null
        if (report != null && matches(report)) return@withTimeoutOrNull report
    }
    null
}
