package com.openzeekr.app.net.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

data class SwitchEvent(
    val names: Set<String> = emptySet(),
    val vins: Set<String> = emptySet(),
    val operationIds: Set<String> = emptySet(),
    val modes: Set<String> = emptySet(),
    val reportCodes: Set<String> = emptySet(),
) {
    operator fun plus(other: SwitchEvent) = SwitchEvent(
        names + other.names, vins + other.vins, operationIds + other.operationIds, modes + other.modes,
        reportCodes + other.reportCodes,
    )
}

// These codes identify the same control in Zeekr 1.6.0 and 1.6.8. RSM_1_1 and RSM_1_0
// are deliberately absent: Sentry, comfort and overheat protection share those codes.
private fun codeName(code: String?) = when (code) {
    "RCC_2_1_1_4", "RCC_2_1_0_4" -> "Cabin ventilation"
    "RCE_2_1_1_1", "RCE_2_1_0_1" -> "Steering wheel heating"
    "RCE_2_1_1_2", "RCE_2_1_0_2" -> "Seat heating"
    "RCE_2_1_1_3", "RCE_2_1_0_3" -> "Seat ventilation"
    "RCE_2_1_1_4", "RCE_2_1_0_4" -> "Defrost"
    "RFD_1_1", "RFD_1_0" -> "Fragrance"
    "ZAG_1_1", "ZAG_1_0" -> "Visitor mode"
    "JOU_1_1", "JOU_1_0" -> "Journey log"
    "RCS_1_1_1", "RCS_1_0_1" -> "Charging"
    "Operation_ZAN_1", "Operation_ZAN_2" -> "Battery preconditioning"
    "Operation_ZAJ_2" -> "Fridge"
    else -> null
}

// Only log event families and codes from the known control vocabulary.
private val stockCode = Regex("""(?:RSM|RCC|RCE|RFD|ZAG|JOU|RCS|Operation_ZAN|Operation_ZAJ)(?:_[0-9]{1,2}){1,5}""")
private val seatToggle = Regex("""(SH|SV)\.\d{2}""")

internal fun climateSwitch(key: String?, value: String?): String? {
    if (value != "true" && value != "false") return null
    return when (key) {
        "AC" -> "Air conditioning"
        "DF" -> "Defrost"
        "SW" -> "Steering wheel heating"
        else -> when (seatToggle.matchEntire(key.orEmpty())?.groupValues?.get(1)) {
            "SH" -> "Seat heating"
            "SV" -> "Seat ventilation"
            else -> null
        }
    }
}

private fun JsonElement?.text() = (this as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

private fun JsonElement?.structured(): JsonElement? = when (this) {
    is JsonObject, is JsonArray -> this
    else -> text()?.takeIf { it.length <= 32_768 && (it.startsWith("{") || it.startsWith("[")) }?.let {
        runCatching { Json.parseToJsonElement(it) }.getOrNull()
    }
}

fun switchEvent(fields: Map<String, String>) =
    switchEvent(JsonObject(fields.mapValues { JsonPrimitive(it.value) }))

fun switchEvent(envelope: JsonObject): SwitchEvent {
    val names = mutableSetOf<String>()
    val vins = mutableSetOf<String>()
    val operations = mutableSetOf<String>()
    val modes = mutableSetOf<String>()
    val codes = mutableSetOf<String>()
    // Inbox rows, pushes and deep links can wrap the same fields as objects or JSON strings.
    // Only descend through control envelopes. Free text and unrelated URL paths are not evidence.
    for (node in listOfNotNull(envelope, envelope["data"].structured() as? JsonObject)) {
        val feature = node["feature"].structured() as? JsonObject
        val parts = listOfNotNull(node, feature, node["setting"].structured() as? JsonObject,
            feature?.get("setting").structured() as? JsonObject)
        val climate = parts.any { it["serviceId"].text() == "ZAF" }
        for (part in parts) {
            part["vin"].text()?.let(vins::add)
            part["vehicleVin"].text()?.let(vins::add)
            part["operationId"].text()?.let(operations::add)
            fun parameter(key: String?, value: String?) {
                if (key == "rsm" && value != null) modes.add(value)
                if (climate) climateSwitch(key, value)?.let(names::add)
            }
            part.forEach { (key, value) -> parameter(key, value.text()) }
            for (key in listOf("controlName", "functionName", "serviceId", "bizType", "title")) {
                controlName(part[key].text())?.let(names::add)
            }
            for (key in listOf("titleCode", "descriptionCode", "code")) {
                val code = part[key].text() ?: continue
                if (stockCode.matches(code)) codes.add(code)
                codeName(code)?.let(names::add)
            }
            when (val params = part["serviceParameters"].structured()) {
                is JsonArray -> for (param in params.filterIsInstance<JsonObject>()) {
                    parameter(param["key"].text(), param["value"].text())
                    param.forEach { (key, value) -> parameter(key, value.text()) }
                }
                is JsonObject -> params.forEach { (key, value) -> parameter(key, value.text()) }
                else -> Unit
            }
        }
    }
    if (modes == setOf("6")) names.add("Sentry")
    return SwitchEvent(names, vins, operations, modes, codes)
}

/** Log only recognized vocabulary and presence flags, including after the normal log scrubber. */
internal fun SwitchEvent.diagnosticSummary(): String {
    val families = reportCodes.filter { stockCode.matches(it) }.take(4)
    val hints = names.mapNotNull(::controlName).distinct()
    return "Unidentified switch: reports=$families hints=$hints modePresent=${modes.isNotEmpty()} " +
        "vehiclePresent=${vins.isNotEmpty()} operationPresent=${operationIds.isNotEmpty()}"
}

/** A receipt is useful only for the same account, VIN and operation. A lock at a similar time is
 * never evidence that a subsequent generic switch event came from Sentry. */
internal class SwitchReceipts(private val now: () -> Long = { android.os.SystemClock.elapsedRealtime() }) {
    private data class Key(val account: String, val vin: String, val operationId: String)
    private data class Receipt(val name: String?, val time: Long)
    private val entries = LinkedHashMap<Key, Receipt>()

    @Synchronized
    fun record(account: String, vin: String, operationId: String?, name: String?) {
        if (account.isBlank() || vin.isBlank() || operationId.isNullOrBlank()) return
        if (operationId in setOf("0", "-1", "null")) return
        val key = Key(account, vin, operationId)
        val time = now()
        val previous = entries.remove(key)
        val ambiguous = previous != null && time - previous.time <= MAX_AGE && previous.name != name
        entries[key] = Receipt(if (ambiguous) null else name, time)
        if (entries.size > 64) entries.remove(entries.keys.first())
    }

    @Synchronized
    fun lookup(account: String, event: SwitchEvent): String? {
        val vin = event.vins.singleOrNull() ?: return null
        val id = event.operationIds.singleOrNull() ?: return null
        val receipt = entries[Key(account, vin, id)] ?: return null
        return receipt.name.takeIf { now() - receipt.time in 0L..MAX_AGE }
    }

    private companion object { const val MAX_AGE = 15 * 60_000L }
}
