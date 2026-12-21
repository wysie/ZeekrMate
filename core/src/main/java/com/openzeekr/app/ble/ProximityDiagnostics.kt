package com.openzeekr.app.ble

import com.openzeekr.app.config.SecretsConfig
import com.openzeekr.app.net.model.SecurityControl
import com.openzeekr.app.net.model.VehicleStatusBean
import com.openzeekr.app.remote.VehicleSnapshot
import com.openzeekr.app.util.Logx

/** Allowlisted vehicle state only. Never log a whole report, location, key or error. */
internal object ProximityDiagnostics {
    private val stateCode = Regex(
        "-?[0-9]{1,4}|true|false|on|off|active|inactive|enabled|disabled|valid|invalid|open|closed|" +
            "locked|unlocked|unknown|present|absent|engaged|released|normal|standby|parked|driving|" +
            "engine[-_](on|off|running|starting|stopped)|camp(ing)?([-_]mode)?([-_](on|off))?|km/h|mph|kph|m/s",
        RegexOption.IGNORE_CASE,
    )

    enum class Read { STATUS, LOCK_CHECK }

    private fun sameVehicle(start: SecretsConfig, current: SecretsConfig) =
        start.vin.isNotBlank() && current.vin == start.vin && start.accessToken.isNotBlank() &&
            current.accessToken.isNotBlank() && current.accountUuid == start.accountUuid &&
            current.userId == start.userId && current.baseUrl == start.baseUrl

    // Log each existing cloud read, even if no approach is in progress. A cloud observation
    // may be much older than a Bluetooth event and doesn't tell us who operated the lock.
    fun vehicle(start: SecretsConfig, current: SecretsConfig, read: Read, status: VehicleStatusBean?,
                now: Long = System.currentTimeMillis()) {
        val tag = when {
            start.logBle && current.logBle && Logx.isBleEnabled -> "carprox"
            start.logHttp && current.logHttp && Logx.isHttpEnabled -> "status"
            else -> return
        }
        if (!sameVehicle(start, current)) return
        val prefix = "event=VEHICLE_READING source=cloud read=$read"
        if (status == null) {
            Logx.d(tag, "$prefix report=unavailable")
            return
        }
        val report = VehicleSnapshot(start.vin, status)
        Logx.d(tag, "$prefix${details(report, now)}")
    }

    fun approach(vin: String, report: VehicleSnapshot?, now: Long, stage: ApproachVehicleCheck.Stage,
                 state: ApproachVehicleCheck.State, lock: BluetoothLockReading?) {
        val source = if (state == ApproachVehicleCheck.State.CLOUD_LOCKED) "cloud" else "bluetooth"
        val prefix = "event=APPROACH_CHECK stage=$stage state=$state source=$source"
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
        report ?: return
        val trigger = if (state == ApproachVehicleCheck.State.IN_USE) {
            val basic = report.status?.basicVehicleStatus
            " trigger=${ApproachVehicleCheck.inUseTrigger(basic?.speed, basic?.engineStatus)}"
        } else ""
        Logx.d("carprox", "$prefix$trigger${details(report, now)} $ble")
    }

    private fun details(report: VehicleSnapshot, now: Long): String {
        val status = report.status ?: return " report=missing_status"
        val basic = status.basicVehicleStatus
        val additional = status.additionalVehicleStatus
        val safety = additional?.drivingSafetyStatus
        fun age(at: Long?) = at?.takeIf { it > 0 }?.let { (now - it).toString() } ?: "unknown"
        fun code(value: String?): String {
            val token = value?.trim()?.takeIf { it.isNotEmpty() } ?: return "unknown"
            return if (stateCode.matches(token) && !token.contains(report.vin, ignoreCase = true)) token else "redacted"
        }
        fun four(driver: String?, passenger: String?, driverRear: String?, passengerRear: String?) =
            "${code(driver)}/${code(passenger)}/${code(driverRear)}/${code(passengerRear)}"
        return buildString {
            append(" speed=${basic?.speed ?: "unknown"} speedUnit=${code(basic?.speedUnit)}")
            append(" engineStatus=${code(basic?.engineStatus)} locked=${report.locked ?: "unknown"}")
            append(" reportAgeMs=${age(status.updateTime)}")
            if (report.checkedAt != null) append(" checkAgeMs=${age(report.checkedAt)}")
            append(" carMode=${code(basic?.carMode)} usageMode=${code(basic?.usageMode)}")
            append(" keyStatus=${code(basic?.keyStatus)} parkBrake=${code(safety?.electricParkBrakeStatus)}")
            append(" driverDoor=${code(safety?.doorOpenStatusDriver)}")
            append(" preClimateActive=${additional?.climateStatus?.preClimateActive ?: "unknown"}")
            append(" campVstdModeStatus=${code(basic?.campVstdModeStatus)} petModeStatus=${code(safety?.petModeStatus)}")
            append(" danceModeStatus=${code(basic?.danceModeStatus)} speedValidity=${code(basic?.speedValidity)}")
            append(" moveCarActive=${code(basic?.moveCarActive)} engineBlockedStatus=${code(basic?.engineBlockedStatus)}")
            append(" driverBelt=${code(safety?.seatBeltStatusDriver)} parkingCamera=${code(safety?.prkgCameraActive)}")
            append(" centralLock=${code(safety?.centralLockingStatus)}")
            append(" doorLocks=" + four(safety?.doorLockStatusDriver, safety?.doorLockStatusPassenger,
                safety?.doorLockStatusDriverRear, safety?.doorLockStatusPassengerRear))
            append(" doorOpen=" + four(safety?.doorOpenStatusDriver, safety?.doorOpenStatusPassenger,
                safety?.doorOpenStatusDriverRear, safety?.doorOpenStatusPassengerRear))
            append(" doorGrip=" + four(safety?.doorGripStatusDriver, safety?.doorGripStatusPassenger,
                safety?.doorGripStatusDriverRear, safety?.doorGripStatusPassengerRear))
            append(" trunkOpen=${code(safety?.trunkOpenStatus)} trunkLock=${code(safety?.trunkLockStatus)}")
            append(" hoodOpen=${code(safety?.engineHoodOpenStatus)}")
            append(" pluggedIn=${additional?.electricVehicleStatus?.isPluggedIn ?: "unknown"}")
            append(" charging=${additional?.electricVehicleStatus?.isCharging ?: "unknown"}")
        }
    }

    // Sentry comes from a separate request. Give it its own timestamp, never carry it into a later check.
    fun sentry(start: SecretsConfig, current: SecretsConfig, fields: Map<String, String>) {
        if (!start.logBle || !current.logBle || !sameVehicle(start, current)) return
        val enabled = SecurityControl.SENTRY.reportedState(fields)
        Logx.d("carprox", "event=SENTRY_READING sentry=${enabled ?: "unknown"}")
    }
}
