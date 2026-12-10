package com.openzeekr.app.net.model

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

enum class SecurityControl(private val capability: String, val statusKey: String, val ownerOnly: Boolean) {
    SENTRY("ZK_sentry_mode", "vstdModeState", false),
    GLOVEBOX("ZK_storageBox_codeLock_control", "gloveboxLocked", true),
    VISITOR("customer_mode", "visitorModeState", true);

    fun available(equipment: VehicleCapabilities, owner: Boolean): Boolean =
        this in equipment.securityControls && (!ownerOnly || owner)

    fun reportedState(fields: Map<String, String>): Boolean? = when (fields[statusKey]?.trim()?.lowercase()) {
        "1", "true" -> true
        "0", "false" -> false
        else -> null
    }

    companion object {
        /** Newer capability IDs have an enable bit. Older function-code lists can advertise by presence. */
        internal fun from(rows: List<JsonObject>): Set<SecurityControl>? {
            fun JsonObject.field(name: String) = (this[name] as? JsonPrimitive)?.contentOrNull?.trim()
            var recognized = false
            val supported = entries.filterTo(mutableSetOf()) { control ->
                val modern = rows.filter { it.field("functionId").equals(control.capability, true) }
                val matching = modern.ifEmpty { rows.filter { it.field("functionCode").equals(control.capability, true) } }
                if (matching.isNotEmpty()) recognized = true
                matching.any { row ->
                    val flag = row.field("valueEnable") ?: row.field("paramValueUse").takeIf { modern.isEmpty() }
                    when (flag?.lowercase()) {
                        "1", "true", "y" -> true
                        null -> modern.isEmpty()
                        else -> false
                    }
                }
            }
            return supported.takeIf { recognized }
        }
    }
}
