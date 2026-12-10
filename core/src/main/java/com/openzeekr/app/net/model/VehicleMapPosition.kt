package com.openzeekr.app.net.model

/** A position for display. The digital key has its own, stricter requirements for a GPS fix. */
@ConsistentCopyVisibility
data class VehicleMapPosition private constructor(
    val coordinates: Pair<Double, Double>,
    val approximate: Boolean,
    val lastKnown: Boolean,
) {
    companion object {
        fun fromReport(position: PositionVo?, previous: VehicleMapPosition? = null): VehicleMapPosition? =
            restore(position?.latitude, position?.longitude, position?.posCanBeTrusted == false, lastKnown = false)
                ?: previous?.copy(lastKnown = true)

        fun restore(latitude: Double?, longitude: Double?, approximate: Boolean, lastKnown: Boolean): VehicleMapPosition? {
            if (latitude == null || latitude !in -90.0..90.0 || longitude == null || longitude !in -180.0..180.0 ||
                (latitude == 0.0 && longitude == 0.0)
            ) return null
            return VehicleMapPosition(latitude to longitude, approximate, lastKnown)
        }
    }
}


/** Only classify an explicit service refusal. Missing coordinates alone do not identify its cause. */
enum class VehicleLocationIssue(val suppressCachedPosition: Boolean) {
    PRIVACY(true), SERVICES_OFF(true), LOCATOR_OFF(true), PHONE_LOCATION_OFF(false), SERVICE(false);

    companion object {
        fun fromSettings(settings: Map<String, String>): VehicleLocationIssue? = when {
            settings["rvsEnable"] == "0" -> SERVICES_OFF
            settings["privacyMode"] == "0" -> PRIVACY
            (settings["gpsstate"] ?: settings["carLocatorActive"]) == "0" -> LOCATOR_OFF
            else -> null
        }

        fun fromService(message: String?): VehicleLocationIssue? {
            val reason = message?.trim()?.lowercase()?.takeIf(String::isNotEmpty) ?: return null
            return when {
                listOf("privacy mode is on", "privacy mode is active", "privacy mode enabled", "privacy mode is enabled",
                    "turn off privacy mode", "disable full privacy mode").any(reason::contains) -> PRIVACY
                "connected services are disabled" in reason -> SERVICES_OFF
                listOf("locator is disabled", "locator is off", "locator is turned off",
                    "vehicle location is disabled").any(reason::contains) -> LOCATOR_OFF
                listOf("phone location is off", "phone location is disabled", "phone location services are disabled")
                    .any(reason::contains) -> PHONE_LOCATION_OFF
                else -> SERVICE
            }
        }
    }
}
