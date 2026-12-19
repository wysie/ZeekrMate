package com.openzeekr.app.ble

import com.openzeekr.app.config.SecretsConfig
import com.openzeekr.app.net.model.SecurityControl
import com.openzeekr.app.remote.VehicleSnapshot
import com.openzeekr.app.util.Logx

/** Only fields relevant to an approach. Never log a whole vehicle report, key or error. */
internal object ProximityDiagnostics {
    private val statusToken = Regex("[A-Za-z0-9_./-]{1,32}")

    fun approach(vin: String, report: VehicleSnapshot?, now: Long, stage: ApproachVehicleCheck.Stage,
                 state: ApproachVehicleCheck.State, lock: BluetoothLockReading?) {
        val prefix = "event=APPROACH_CHECK stage=$stage state=$state source=bluetooth"
        val ble = "bleLocked=${lock?.locked ?: "unknown"} bleReportAgeMs=${lock?.let { now - it.reportedAtMs } ?: "unknown"}"
        val unavailable = when {
            report == null -> "missing"
            report.vin != vin -> "different_vehicle"
            report.error != null -> "read_failed"
            report.status == null -> "missing_status"
            else -> null
        }
        if (unavailable != null) {
            Logx.d("carprox", "$prefix report=$unavailable $ble")
            return
        }
        val status = report?.status ?: return
        val basic = status.basicVehicleStatus
        val additional = status.additionalVehicleStatus
        val safety = additional?.drivingSafetyStatus
        fun age(at: Long?) = at?.takeIf { it > 0 }?.let { (now - it).toString() } ?: "unknown"
        fun field(value: String?): String {
            val token = value?.trim()?.takeIf { it.isNotEmpty() } ?: return "unknown"
            return if (statusToken.matches(token) && !token.contains(vin, ignoreCase = true)) token else "redacted"
        }
        Logx.d("carprox", buildString {
            append(prefix)
            if (state == ApproachVehicleCheck.State.IN_USE) {
                append(" trigger=${ApproachVehicleCheck.inUseTrigger(basic?.speed, basic?.engineStatus)}")
            }
            append(" speed=${basic?.speed ?: "unknown"} speedUnit=${field(basic?.speedUnit)}")
            append(" engineStatus=${field(basic?.engineStatus)} locked=${report.locked ?: "unknown"}")
            append(" reportAgeMs=${age(status.updateTime)} checkAgeMs=${age(report.checkedAt)}")
            append(" carMode=${field(basic?.carMode)} usageMode=${field(basic?.usageMode)}")
            append(" keyStatus=${field(basic?.keyStatus)} parkBrake=${field(safety?.electricParkBrakeStatus)}")
            append(" driverDoor=${field(safety?.doorOpenStatusDriver)}")
            append(" preClimateActive=${additional?.climateStatus?.preClimateActive ?: "unknown"}")
            append(" $ble")
        })
    }

    // Sentry comes from a separate request. Give it its own timestamp, never carry it into a later check.
    fun sentry(start: SecretsConfig, current: SecretsConfig, fields: Map<String, String>) {
        if (!start.logBle || !current.logBle || current.accessToken.isBlank() || current.vin != start.vin ||
            current.accountUuid != start.accountUuid || current.userId != start.userId || current.baseUrl != start.baseUrl) return
        val enabled = SecurityControl.SENTRY.reportedState(fields)
        Logx.d("carprox", "event=SENTRY_READING sentry=${enabled ?: "unknown"}")
    }
}
