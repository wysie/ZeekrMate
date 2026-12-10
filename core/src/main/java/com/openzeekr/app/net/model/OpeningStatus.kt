package com.openzeekr.app.net.model

fun reportedPanelOpen(raw: String?): Boolean? = when (raw?.trim()?.lowercase()) {
    "0", "closed", "false" -> false
    "1", "open", "true" -> true
    else -> null
}

/** An open panel is actionable immediately. All panels must report closed to say closed. */
fun anyReportedOpen(readings: List<Boolean?>): Boolean? = when {
    true in readings -> true
    readings.isNotEmpty() && readings.all { it == false } -> false
    else -> null
}

enum class WindowState { OPEN, VENTING, CLOSED, UNKNOWN }

internal fun String?.windowPercent(): Int? = this?.trim()?.toIntOrNull()?.takeIf { it in 0..100 }

enum class RoofShadeState { OPEN, CLOSED, MIXED, UNKNOWN }

/** A car can report one or two shades. The climate report encodes open as 2 and closed as 1. */
val ClimateStatusVo?.roofShadeState: RoofShadeState
    get() {
        val readings = listOfNotNull(this?.curtainOpenStatus, this?.sunCurtainRearOpenStatus).map { it.trim() }.toSet()
        return when (readings) {
            setOf("2") -> RoofShadeState.OPEN
            setOf("1") -> RoofShadeState.CLOSED
            setOf("1", "2") -> RoofShadeState.MIXED
            else -> RoofShadeState.UNKNOWN
        }
    }
