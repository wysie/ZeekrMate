package com.openzeekr.app.net.model

import java.net.URLDecoder
import java.util.Locale

/** Text for display only. Routing, channel selection and message identity use the original event. */
private val switchReport = Regex(
    """\b(?:the\s+)?switch\s+(?:(?:is|turned|was turned)\s+)?(on|off)[.!]?$""",
    RegexOption.IGNORE_CASE,
)
private val failedActivation = Regex(
    """Remote (activation|deactivation) of (.+?) failed(?:[.,;]\s*(.*))?""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
)

internal fun controlName(value: String?): String? = when (
    value?.trim()?.lowercase(Locale.ROOT)?.replace('_', ' ')
) {
    "sentry", "sentry mode", "sentry guard", "sentinel mode" -> "Sentry"
    "fridge", "refrigerator", "refrigeration box" -> "Fridge"
    "air conditioning", "a/c" -> "Air conditioning"
    "seat ventilation" -> "Seat ventilation"
    "seat heating" -> "Seat heating"
    "cabin ventilation", "rcc" -> "Cabin ventilation"
    "steering wheel heating" -> "Steering wheel heating"
    "defrost" -> "Defrost"
    "visitor mode", "valet mode", "zag" -> "Visitor mode"
    "fragrance", "rfd" -> "Fragrance"
    "charging" -> "Charging"
    "battery preconditioning" -> "Battery preconditioning"
    "journey log" -> "Journey log"
    "cabin overheat protection", "overheat protection" -> "Cabin overheat protection"
    "comfort mode" -> "Comfort mode"
    "constant temperature" -> "Constant temperature"
    else -> null
}

fun messageQuery(url: String?): Map<String, String> =
    url.orEmpty().substringAfter('?', "").substringBefore('#').split('&').mapNotNull { field ->
        val index = field.indexOf('=')
        if (index <= 0) return@mapNotNull null
        val value = field.substring(index + 1)
        field.substring(0, index) to runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
    }.toMap()

/** Apply after formatting, so a matched receipt or an informative warning still reaches the owner. */
internal fun InboxMessage.isUnnamedSwitchNotice() =
    unidentifiedSwitch

fun InboxMessage.forDisplay(receiptName: (SwitchEvent) -> String? = { null }): InboxMessage {
    val rawTitle = title.orEmpty().trim()
    // Some data pushes put the entire switch report in the title. A nonempty
    // body can carry a warning, so never discard it to extract a headline.
    val titleOnly = body.isNullOrBlank() && switchReport.containsMatchIn(rawTitle)
    val heading = if (titleOnly) "" else rawTitle
    val detail = if (titleOnly) rawTitle else body.orEmpty().trim()
    val operation = heading.equals("Operation log", true)
    val generic = operation || heading.isEmpty() || heading.equals("Zeekr", true) ||
        heading.equals("Vehicle activity", true) || heading.equals("Information", true)
    val state = switchReport.find(detail)
    if (state != null) {
        val prefix = detail.substring(0, state.range.first).trimEnd(' ', ':', '-', '–')
        val inlineName = controlName(prefix.removePrefix("The ").removePrefix("the "))
        if (prefix.isNotEmpty() && inlineName == null) {
            return if (operation) copy(title = "Vehicle activity") else this
        }
        if (!generic && controlName(heading) == null) return this
        val event = if (redirectUrl.isNullOrBlank()) switchEvent else switchEvent + switchEvent(messageQuery(redirectUrl))
        val names = (event.names + categoryHints + listOfNotNull(category, heading, inlineName, receiptName(event)))
            .mapNotNull(::controlName).distinct()
        val setting = names.singleOrNull()?.takeUnless {
            event.vins.size > 1 || event.operationIds.size > 1 ||
                (it == "Sentry" && event.modes.any { mode -> mode != "6" })
        }
        val onOff = state.groupValues[1].lowercase(Locale.ROOT)
        return copy(
            title = when {
                setting != null -> "$setting is $onOff"
                event.reportCodes.isNotEmpty() && event.reportCodes.all { it.startsWith("RSM_") } -> "Vehicle mode turned $onOff"
                else -> "Setting turned $onOff"
            },
            body = null,
            unidentifiedSwitch = setting == null,
        )
    }
    if (!operation) return this

    val failure = failedActivation.matchEntire(detail)
    if (failure != null) {
        val setting = controlName(failure.groupValues[2])
        if (setting != null) {
            val direction = if (failure.groupValues[1].equals("activation", true)) "on" else "off"
            val explanation = failure.groupValues[3].trim()
            val reason = if (explanation.equals("please turn off the Privacy Mode or other scenario modes and try again.", true)) {
                "Turn off Privacy mode or any other active scenario mode, then try again."
            } else explanation.replaceFirstChar { it.uppercaseChar() }
            return copy(title = "$setting couldn’t turn $direction", body = reason.ifEmpty { null })
        }
    }
    // A short, complete report already makes a better headline than its database category.
    return if (detail.length in 1..80 && detail.any(Char::isLetter)) {
        copy(title = detail.removeSuffix("."), body = null)
    } else copy(title = "Vehicle activity")
}
