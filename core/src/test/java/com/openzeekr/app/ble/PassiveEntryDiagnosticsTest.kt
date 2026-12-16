package com.openzeekr.app.ble

import com.openzeekr.app.ble.PassiveEntryDiagnostics.Event
import com.openzeekr.app.config.SecretsConfig
import com.openzeekr.app.util.Logx
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PassiveEntryDiagnosticsTest {
    private var cfg = SecretsConfig(
        logBle = true, userId = "private-user", accountUuid = "private-account",
        vin = "private-car", accessToken = "private-token", proximityEnabled = true,
        autoUnlockOnApproach = true, autoLockOnWalkAway = false,
    )
    private var key = PassiveKeyTarget(cfg.userId, cfg.accountUuid, cfg.baseUrl, cfg.vin, "private-device", "private-key")
    private var time = 0L
    private var reads = 0
    private var response: suspend () -> PassiveSettings = { PassiveSettings(false, true) }
    private val diagnostics = PassiveEntryDiagnostics(
        config = { cfg }, selected = { key.takeIf { k -> k.matches(it) } },
        authenticated = { true }, read = { reads++; response() }, now = { time },
    )

    @Before fun start() { Logx.clear(); Logx.setBle(true) }
    @After fun finish() { Logx.setBle(false); Logx.setHttp(false); Logx.clear() }

    @Test fun separatesPhoneAndKeyFlagsWithoutWritingIdentifiers() = runTest {
        diagnostics.record(Event.SESSION_READY, cfg.vin)
        val entry = Logx.dump()
        assertTrue(entry.contains("D/carprox  event=SESSION_READY mode=PHONE authenticated=true"))
        assertTrue(entry.contains("phoneApproachUnlock=on phoneWalkAwayLock=off"))
        assertTrue(entry.contains("carApproachUnlock=off carWalkAwayLock=on source=key-list"))
        assertFalse(entry.contains("private-"))
        assertFalse(entry.contains(cfg.baseUrl))
    }

    @Test fun httpLoggingAloneNeverQueriesOrLogsTheKey() = runTest {
        Logx.setHttp(true)
        Logx.setBle(false)
        diagnostics.record(Event.UNLOCKED, cfg.vin)
        diagnostics.onSettingsRead(key, PassiveSettings(true, true))
        assertEquals(0, reads)
        assertEquals("", Logx.dump())
    }

    @Test fun overlappingEventsShareOneLookupAndOnlyANewEventCanRefreshIt() = runTest {
        response = { delay(500); PassiveSettings(true, null) }
        launch { diagnostics.record(Event.SESSION_READY, cfg.vin) }
        launch { diagnostics.record(Event.LOCKED, cfg.vin) }
        delay(1_000)
        time = 20_000
        diagnostics.record(Event.APPROACH_ALREADY_UNLOCKED, cfg.vin)
        assertEquals(1, reads)
        assertEquals(3, Logx.dump().lines().size)
        assertTrue(Logx.dump().lines().last().contains("event=APPROACH_ALREADY_UNLOCKED"))
        assertTrue(Logx.dump().lines().last().contains("carWalkAwayLock=unknown source=key-list cached ageMs=20000"))
        time = 60_000
        delay(60_000)
        assertEquals(1, reads)
        diagnostics.record(Event.LOCKED, cfg.vin)
        assertEquals(2, reads)
    }

    @Test fun carModeAndUnavailableKeysDoNotImplyPhoneCommands() = runTest {
        cfg = cfg.confirmCarControl(key, key, PassiveSettings(true, true))
        diagnostics.record(Event.LOCKED, cfg.vin)
        assertTrue(Logx.dump().contains("mode=CAR authenticated=true phoneApproachUnlock=off phoneWalkAwayLock=off"))
        cfg = cfg.copy(vin = "other-car")
        diagnostics.record(Event.UNLOCKED, cfg.vin)
        assertEquals(1, reads)
        assertTrue(Logx.dump().lines().last().contains("carApproachUnlock=unknown carWalkAwayLock=unknown source=no-matching-key"))
    }

    @Test fun lateResultsCannotCrossVehiclesKeysOrDisabledLogging() = runTest {
        val first = cfg
        response = { cfg = first.copy(vin = "other-car"); PassiveSettings(true, true) }
        diagnostics.record(Event.LOCKED, first.vin)
        diagnostics.record(Event.UNLOCKED, first.vin)
        assertEquals("", Logx.dump())
        cfg = first
        response = { Logx.setBle(false); PassiveSettings(true, true) }
        diagnostics.record(Event.UNLOCKED, cfg.vin)
        Logx.setBle(true)
        assertEquals("", Logx.dump())
        response = { PassiveSettings() }
        diagnostics.record(Event.LOCKED, cfg.vin)
        assertTrue(Logx.dump().contains("carApproachUnlock=unknown carWalkAwayLock=unknown"))
        key = key.copy(cloudKeyId = "new-key")
        diagnostics.record(Event.UNLOCKED, cfg.vin)
        assertEquals(4, reads)
    }

    @Test fun explicitSettingsReadSupersedesAnOlderPendingCheck() = runTest {
        val reply = CompletableDeferred<PassiveSettings>()
        response = { reply.await() }
        val job = launch { diagnostics.record(Event.UNLOCKED, cfg.vin) }
        delay(1)
        diagnostics.onSettingsRead(key, PassiveSettings(true, false))
        reply.complete(PassiveSettings(false, true))
        job.join()
        diagnostics.record(Event.LOCKED, cfg.vin)
        assertEquals(1, reads)
        assertTrue(Logx.dump().contains("event=SETTINGS"))
        assertTrue(Logx.dump().lines().all { it.contains("carApproachUnlock=on carWalkAwayLock=off") })
    }

    @Test fun timeoutNeverReportsOffOrReusesAnExpiredReading() = runTest {
        diagnostics.record(Event.LOCKED, cfg.vin)
        time = 75_000
        response = { delay(9_000); PassiveSettings(false, false) }
        diagnostics.record(Event.UNLOCKED, cfg.vin)
        assertTrue(Logx.dump().lines().last().contains("carApproachUnlock=unknown carWalkAwayLock=unknown source=key-list timeout"))
    }
}
