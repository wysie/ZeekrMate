package com.openzeekr.app.net.model

import com.openzeekr.app.remote.Command
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

enum class FindCarMode(val command: Command, private val code: String) {
    FLASH(Command.FLASH, "flash"),
    HONK_AND_FLASH(Command.FLASH_HORN, "honk_flash"),
    HORN(Command.HONK, "honk");

    companion object {
        val legacy = setOf(FLASH, HONK_AND_FLASH)

        /** null means the garage supplied no find-car configuration. An empty set explicitly disables it. */
        internal fun from(rows: List<JsonObject>): Set<FindCarMode>? {
            fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull?.trim()
            fun enabled(flag: String?) = flag?.lowercase() in setOf("true", "1", "y")
            val modern = rows.filter { it.text("functionId") == "honk_flash" }
            val codes = if (modern.isNotEmpty()) {
                modern.filter { enabled(it.text("valueEnable")) }.flatMap { row ->
                    (row["paramsJson"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                        .flatMap { it.text("config").orEmpty().split(',') }
                }
            } else {
                val legacyRows = rows.filter { it.text("functionCode") == "honk_flash" }
                if (legacyRows.isEmpty()) {
                    // A modern equipment list omitting this group advertises no locate actions.
                    return if (rows.any { !it.text("functionId").isNullOrEmpty() }) emptySet() else null
                }
                legacyRows.filter { row ->
                    row.text("paramCode") == "honk_flash_param" &&
                        listOfNotNull(row.text("paramValueUse"), row.text("valueEnable")).all(::enabled)
                }.mapNotNull { it.text("paramValueCode") }
            }
            val tokens = codes.map { it.trim() }.toSet()
            return entries.filterTo(mutableSetOf()) { it.code in tokens }
        }
    }
}
