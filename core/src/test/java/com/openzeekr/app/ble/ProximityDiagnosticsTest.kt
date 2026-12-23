package com.openzeekr.app.ble

import com.openzeekr.app.ble.ApproachVehicleCheck.Stage
import com.openzeekr.app.ble.ApproachVehicleCheck.State
import com.openzeekr.app.config.SecretsConfig
import com.openzeekr.app.net.model.AdditionalStatusVo
import com.openzeekr.app.net.model.BasicVehicleStatusVo
import com.openzeekr.app.net.model.ClimateStatusVo
import com.openzeekr.app.net.model.DrivingSafetyStatusVo
import com.openzeekr.app.net.model.VehicleStatus
import com.openzeekr.app.net.model.VehicleStatusBean
import com.openzeekr.app.remote.VehicleSnapshot
import com.openzeekr.app.util.Logx
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class ProximityDiagnosticsTest {
    private val now = 1_800_000_000_000L
    private val cfg = SecretsConfig(vin = "private-car", logBle = true, accessToken = "private-token",
        userId = "private-user", accountUuid = "private-account")

    @Before fun start() { Logx.clear(); Logx.setBle(true) }
    @After fun finish() { Logx.setBle(false); Logx.setHttp(false); Logx.clear() }

    private fun report(speed: Int?, engine: String?, age: Long = 900) = VehicleSnapshot(
        cfg.vin, VehicleStatusBean(
            basicVehicleStatus = BasicVehicleStatusVo(speed = speed, speedUnit = "km/h", engineStatus = engine,
                carMode = "normal", usageMode = "inactive", keyStatus = "absent"),
            additionalVehicleStatus = AdditionalStatusVo(
                drivingSafetyStatus = DrivingSafetyStatusVo(centralLockingStatus = "1",
                    electricParkBrakeStatus = "engaged", doorOpenStatusDriver = "0"),
                climateStatus = ClimateStatusVo(preClimateActive = false)),
            updateTime = now - age,
        ), checkedAt = now - 30)

    private val entry = BluetoothEntryReport(now, false, false, false, false, BluetoothLockReading(true, now - 41_262))

    private fun parse(json: String) = VehicleStatus.parse(Json.parseToJsonElement(json).jsonObject)

    @Test fun onlyAnExplicitZeroSpeedCountsAsStopped() {
        fun speed(value: String) = parse("""{"basicVehicleStatus":{"speed":$value}}""").basicVehicleStatus?.speed
        assertEquals(0, speed("0"))
        assertEquals(0, speed("\"0.0\""))
        assertTrue(checkNotNull(speed("0.5")) > 0)
        assertNull(speed("-0.5"))
        assertNull(speed("\"NaN\""))
        assertNull(speed("null"))
    }

    @Test fun cloudReadingIncludesCampAndDoorDetailsEvenWithoutAnApproach() {
        val status = parse("""{
            "updateTime":${now - 9000},
            "basicVehicleStatus":{"campVstdModeStatus":1,"speedValidity":true,"moveCarActive":false,
                "speed":0,"engineStatus":"engine-off","danceModeStatus":0,"engineBlockedStatus":"0",
                "position":{"latitude":1.234567,"longitude":103.789123}},
            "additionalVehicleStatus":{"drivingSafetyStatus":{
                "petModeStatus":"off","seatBeltStatusDriver":"1","prkgCameraActive":0,"centralLockingStatus":"1",
                "doorLockStatusDriver":"1","doorLockStatusPassenger":0,"doorLockStatusDriverRear":"1","doorLockStatusPassengerRear":"1",
                "doorOpenStatusPassenger":1,"doorOpenStatusDriverRear":"0",
                "doorGripStatusDriver":0,"doorGripStatusPassenger":1,"doorGripStatusDriverRear":2,"doorGripStatusPassengerRear":3,
                "trunkOpenStatus":0,"trunkLockStatus":1,"engineHoodOpenStatus":"0"},
                "electricVehicleStatus":{"isPluggedIn":true,"isCharging":false}},
            "vin":"private-car","unrelated":"private-value"
        }""")
        ProximityDiagnostics.vehicle(cfg, cfg, ProximityDiagnostics.Read.STATUS, status, now)
        val line = Logx.dump().lines().single()
        for (expected in listOf("event=VEHICLE_READING source=cloud read=STATUS", "locked=true reportAgeMs=9000",
            "campVstdModeStatus=1 petModeStatus=off", "danceModeStatus=0 speedValidity=true",
            "moveCarActive=false engineBlockedStatus=0", "driverBelt=1 parkingCamera=0",
            "doorLocks=1/0/1/1", "doorOpen=unknown/1/0/unknown", "doorGrip=0/1/2/3",
            "trunkOpen=0 trunkLock=1 hoodOpen=0", "pluggedIn=true charging=false")) {
            assertTrue(expected, line.contains(expected))
        }
        for (secret in listOf("private-", "1.234567", "103.789123", "position")) assertFalse(line.contains(secret))
        Logx.clear()
        // Diagnostic fields never veto or authorise a phone-controlled unlock.
        assertEquals(State.DOOR_OPEN, decide(VehicleSnapshot(cfg.vin, status, now - 2)))
        assertTrue(Logx.dump().contains("campVstdModeStatus=1 "))
        assertTrue(Logx.dump().contains("reportAgeMs=9000 checkAgeMs=2"))
        val additional = requireNotNull(status.additionalVehicleStatus)
        val closed = status.copy(additionalVehicleStatus = additional.copy(
            drivingSafetyStatus = requireNotNull(additional.drivingSafetyStatus).copy(doorOpenStatusPassenger = "0")
        ))
        assertEquals(State.INCOMPLETE, decide(VehicleSnapshot(cfg.vin, closed, now - 2)))
        val consistent = closed.copy(additionalVehicleStatus = additional.copy(
            drivingSafetyStatus = requireNotNull(closed.additionalVehicleStatus?.drivingSafetyStatus)
                .copy(doorLockStatusPassenger = "1")
        ))
        assertEquals(State.BLE_LOCKED, decide(VehicleSnapshot(cfg.vin, consistent, now - 2)))
    }

    @Test fun campStatusKeepsZeroMissingAndRejectedReadsDistinct() {
        for ((value, expected) in listOf("0" to "0", "false" to "false", "\"on\"" to "on",
            "null" to "unknown", "{}" to "unknown", "\"private-value\"" to "redacted",
            "\"1\\nprivate-car\"" to "redacted")) {
            Logx.clear()
            val status = parse("""{"basicVehicleStatus":{"campVstdModeStatus":$value,"keyStatus":"private-token"}}""")
            ProximityDiagnostics.vehicle(cfg, cfg, ProximityDiagnostics.Read.LOCK_CHECK, status, now)
            val line = Logx.dump().lines().single()
            assertTrue(line.contains("read=LOCK_CHECK"))
            assertTrue(line.contains("campVstdModeStatus=$expected "))
            assertTrue(line.contains("locked=unknown reportAgeMs=unknown"))
            assertFalse(line.contains("private-"))
        }
        Logx.clear()
        ProximityDiagnostics.vehicle(cfg, cfg, ProximityDiagnostics.Read.STATUS, null, now)
        assertTrue(Logx.dump().endsWith("report=unavailable"))
        assertFalse(Logx.dump().contains("campVstdModeStatus="))
    }

    @Test fun vehicleReadingsRespectBothLoggingGatesAndAccountChanges() {
        val both = cfg.copy(logHttp = true)
        val status = parse("""{"basicVehicleStatus":{"campVstdModeStatus":"2"}}""")
        fun read(current: SecretsConfig) =
            ProximityDiagnostics.vehicle(both, current, ProximityDiagnostics.Read.STATUS, status, now)
        Logx.setBle(false)
        read(both)
        Logx.setHttp(true)
        read(cfg)
        Logx.setBle(true)
        for (changed in listOf(both.copy(vin = "other"), both.copy(accountUuid = "other"),
            both.copy(baseUrl = "other"), both.copy(userId = "other"), both.copy(accessToken = ""),
            both.copy(logBle = false, logHttp = false))) read(changed)
        assertEquals("", Logx.dump())
        read(both)
        assertTrue(Logx.dump().lines().single().contains("D/carprox"))
        Logx.clear()
        Logx.setBle(false)
        read(both)
        assertTrue(Logx.dump().lines().single().contains("D/status"))
        assertTrue(Logx.dump().contains("campVstdModeStatus=2 "))
    }

    private fun decide(cached: VehicleSnapshot?, stage: Stage = Stage.CHECK): State {
        val path = ApproachPath()
        path.observe(0, now - 2000, entry, far = true, moving = true)
        path.observe(1000, now - 1000, entry, far = true, moving = true)
        path.observe(2000, now, entry, far = false, moving = true, near = true)
        return ApproachVehicleCheck(cfg.vin, path.take()).state(stage, entry, cached, true, now, 2000)
    }

    @Test fun onlyMovementIsLoggedAsTheApproachInUseTrigger() {
        for (engine in listOf(" ENGINE-OFF ", "engine-on", "engine-running")) {
            Logx.clear()
            assertEquals(State.IN_USE, decide(report(5, engine)))
            val entry = Logx.dump()
            assertTrue(entry.contains("state=IN_USE source=bluetooth trigger=speed speed=5 "))
            assertTrue(entry.contains("speedUnit=km/h engineStatus=${engine.trim()} locked=true"))
            assertTrue(entry.contains("reportAgeMs=900 checkAgeMs=30"))
            assertTrue(entry.contains("carMode=normal usageMode=inactive keyStatus=absent"))
            assertTrue(entry.contains("parkBrake=engaged driverDoor=0 preClimateActive=false"))
            assertFalse(entry.contains("private-"))
        }
    }

    @Test fun powerAloneNeverProducesAnInUseDiagnostic() {
        assertEquals(State.BLE_LOCKED, decide(report(0, "engine-running")))
        assertEquals(State.WAITING_FOR_STATUS, decide(report(null, "standby")))
        assertFalse(Logx.dump().contains("trigger="))
        assertTrue(Logx.dump().contains("engineStatus=engine-running"))
    }

    @Test fun bluetoothAndCloudTimesAreKeptSeparateAcrossBothChecks() {
        assertEquals(State.BLE_LOCKED, decide(report(0, "engine-off", age = 26_422)))
        assertEquals(State.IN_USE, decide(report(1, "engine-off"), Stage.BEFORE_SEND))
        val lines = Logx.dump().lines()
        assertEquals(2, lines.size)
        assertTrue(lines[0].contains("stage=CHECK state=BLE_LOCKED source=bluetooth"))
        assertTrue(lines[0].contains("reportAgeMs=26422 checkAgeMs=30"))
        assertTrue(lines[0].contains("bleLocked=true bleReportAgeMs=41262"))
        assertTrue(lines[1].contains("stage=BEFORE_SEND state=IN_USE source=bluetooth trigger=speed speed=1"))
        assertFalse(Logx.dump().contains("private-"))
    }

    @Test fun cloudConfirmationReportsTheSourceAndBothVehicleAges() {
        val stale = entry.copy(lock = BluetoothLockReading(true, now - 220_598))
        val path = ApproachPath()
        path.observe(0, now - 2000, stale, far = true, moving = true)
        path.observe(1000, now - 1000, stale, far = true, moving = true)
        path.observe(2000, now, stale, far = false, moving = true, near = true)
        val check = ApproachVehicleCheck(cfg.vin, path.take())
        val cloud = approachReport(cfg.vin, now, 14_920)
        assertEquals(State.CLOUD_LOCKED, check.state(Stage.BEFORE_SEND, stale, cloud, true, now, 2000))
        val line = Logx.dump().lines().single()
        assertTrue(line.contains("stage=BEFORE_SEND state=CLOUD_LOCKED source=cloud"))
        assertTrue(line.contains("reportAgeMs=14920"))
        assertTrue(line.contains("bleReportAgeMs=220598"))
        assertFalse(line.contains("private-"))
    }

    @Test fun missingOrUntrustedDataDoesNotLeakOrBecomeZero() {
        var current: VehicleSnapshot? = report(null, " ")
        assertEquals(State.BLE_LOCKED, decide(current))
        assertTrue(Logx.dump().contains("speed=unknown speedUnit=km/h engineStatus=unknown"))
        for (value in listOf(cfg.vin, "on\nprivate-data")) {
            Logx.clear()
            current = report(0, value)
            assertEquals(State.BLE_LOCKED, decide(current))
            assertTrue(Logx.dump().contains("engineStatus=redacted"))
            assertFalse(Logx.dump().contains("private-"))
        }
        for ((snapshot, reason, expected) in listOf(
            Triple(null, "missing", State.BLE_LOCKED),
            Triple(report(2, "private-status").copy(vin = "private-other"), "different_vehicle", State.BLE_LOCKED),
            Triple(report(4, "private-status").copy(error = "private-error"), "read_failed", State.IN_USE),
        )) {
            Logx.clear()
            current = snapshot
            assertEquals(expected, decide(current))
            assertTrue(Logx.dump().contains("report=$reason"))
            assertFalse(Logx.dump().contains("private-"))
            assertFalse(Logx.dump().contains("speed="))
        }
    }

    @Test fun sentryIsASeparateReadingAndNeverReusedAcrossVehiclesOrAccounts() {
        val on = mapOf("vstdModeState" to "1", "unrelated" to "private-value")
        ProximityDiagnostics.sentry(cfg, cfg.copy(vin = "other"), on)
        ProximityDiagnostics.sentry(cfg, cfg.copy(accountUuid = "other"), on)
        ProximityDiagnostics.sentry(cfg, cfg.copy(logBle = false), on)
        assertEquals("", Logx.dump())
        ProximityDiagnostics.sentry(cfg, cfg, on)
        ProximityDiagnostics.sentry(cfg, cfg, mapOf("vstdModeState" to "0"))
        ProximityDiagnostics.sentry(cfg, cfg, emptyMap())
        assertEquals(State.BLE_LOCKED, decide(report(0, "engine-off")))
        val lines = Logx.dump().lines()
        assertTrue(lines[0].endsWith("event=SENTRY_READING sentry=true"))
        assertTrue(lines[1].endsWith("event=SENTRY_READING sentry=false"))
        assertTrue(lines[2].endsWith("event=SENTRY_READING sentry=unknown"))
        assertFalse(lines[3].contains("sentry"))
        assertFalse(Logx.dump().contains("private-"))
    }

    @Test fun httpLoggingAloneDoesNotLogProximityOrSentry() {
        Logx.setHttp(true)
        Logx.setBle(false)
        assertEquals(State.BLE_LOCKED, decide(report(0, "engine-on")))
        ProximityDiagnostics.sentry(cfg, cfg, mapOf("vstdModeState" to "1"))
        assertEquals("", Logx.dump())
    }
}
