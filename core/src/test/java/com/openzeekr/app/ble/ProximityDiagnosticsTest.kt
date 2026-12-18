package com.openzeekr.app.ble

import com.openzeekr.app.ble.ApproachVehicleCheck.Stage
import com.openzeekr.app.ble.ApproachVehicleCheck.State
import com.openzeekr.app.config.SecretsConfig
import com.openzeekr.app.net.model.AdditionalStatusVo
import com.openzeekr.app.net.model.BasicVehicleStatusVo
import com.openzeekr.app.net.model.ClimateStatusVo
import com.openzeekr.app.net.model.DrivingSafetyStatusVo
import com.openzeekr.app.net.model.VehicleStatusBean
import com.openzeekr.app.remote.VehicleSnapshot
import com.openzeekr.app.util.Logx
import kotlinx.coroutines.test.runTest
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

    @Test fun identifiesWhichInputBlockedTheApproach() {
        for ((speed, engine, expected) in listOf(
            Triple(0, "engine-on", "engineStatus"),
            Triple(5, " ENGINE-OFF ", "speed"),
            Triple(5, "engine-on", "speed+engineStatus"),
            Triple(null, "standby", "engineStatus"),
        )) {
            Logx.clear()
            val check = ApproachVehicleCheck(cfg.vin, { report(speed, engine) }, {}, { now })
            assertEquals(State.IN_USE, check.state())
            val entry = Logx.dump()
            assertTrue(entry.contains("state=IN_USE refreshRequested=false trigger=$expected speed=${speed ?: "unknown"} "))
            assertTrue(entry.contains("speedUnit=km/h engineStatus=${engine.trim()} locked=true"))
            assertTrue(entry.contains("reportAgeMs=900 checkAgeMs=30"))
            assertTrue(entry.contains("carMode=normal usageMode=inactive keyStatus=absent"))
            assertTrue(entry.contains("parkBrake=engaged driverDoor=0 preClimateActive=false"))
            assertFalse(entry.contains("private-"))
        }
    }

    @Test fun logsTheSameSnapshotAsEachDecisionWithoutExtraReads() = runTest {
        var reads = 0
        var refreshes = 0
        var current = report(3, "engine-on", age = 20_000)
        val check = ApproachVehicleCheck(cfg.vin, { reads++; current },
            { refreshes++; current = report(0, "engine-off") }, { now })
        check.refreshIfNeeded()
        assertEquals(State.PARKED_LOCKED, check.state())
        current = report(1, "engine-off")
        assertEquals(State.IN_USE, check.state(Stage.BEFORE_SEND))
        check.refreshIfNeeded()
        assertEquals(3, reads)
        assertEquals(1, refreshes)
        val lines = Logx.dump().lines()
        assertEquals(3, lines.size)
        assertTrue(lines[0].contains("stage=CACHE state=STALE refreshRequested=false speed=3"))
        assertTrue(lines[1].contains("stage=CHECK state=PARKED_LOCKED refreshRequested=true speed=0"))
        assertTrue(lines[2].contains("stage=BEFORE_SEND state=IN_USE refreshRequested=true trigger=speed speed=1"))
    }

    @Test fun missingOrUntrustedDataDoesNotLeakOrBecomeZero() {
        var current: VehicleSnapshot? = report(null, " ")
        val check = ApproachVehicleCheck(cfg.vin, { current }, {}, { now })
        assertEquals(State.INCOMPLETE, check.state())
        assertTrue(Logx.dump().contains("speed=unknown speedUnit=km/h engineStatus=unknown"))
        for (value in listOf(cfg.vin, "on\nprivate-data")) {
            Logx.clear()
            current = report(0, value)
            assertEquals(State.IN_USE, check.state())
            assertTrue(Logx.dump().contains("engineStatus=redacted"))
            assertFalse(Logx.dump().contains("private-"))
        }
        for ((snapshot, reason) in listOf(
            null to "missing",
            report(2, "private-status").copy(vin = "private-other") to "different_vehicle",
            report(4, "private-status").copy(error = "private-error") to "read_failed",
        )) {
            Logx.clear()
            current = snapshot
            assertEquals(State.UNAVAILABLE, check.state())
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
        val check = ApproachVehicleCheck(cfg.vin, { report(0, "engine-off") }, {}, { now })
        assertEquals(State.PARKED_LOCKED, check.state())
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
        val check = ApproachVehicleCheck(cfg.vin, { report(0, "engine-on") }, {}, { now })
        assertEquals(State.IN_USE, check.state())
        ProximityDiagnostics.sentry(cfg, cfg, mapOf("vstdModeState" to "1"))
        assertEquals("", Logx.dump())
    }
}
