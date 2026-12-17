package com.openzeekr.app.ble

import com.openzeekr.app.util.Logx
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class BluetoothEntryReportTest {
    @After fun clearLogging() {
        Logx.setBle(false)
        Logx.setHttp(false)
        Logx.clear()
    }

    private fun status(first: Int, second: Int) = ByteArray(22) { 0x55.toByte() }.apply {
        this[18] = first.toByte()
        this[19] = second.toByte()
    }

    @Test fun handoffRequiresAllFourFlagsInOneFreshReport() {
        val noCloud = PassiveSettings()
        for (bits in 0..15) {
            val report = BluetoothEntryReport(1000, bits and 1 != 0, bits and 2 != 0,
                bits and 4 != 0, bits and 8 != 0)
            val reports = MutableStateFlow(report)
            val check = CarControlCheck(reports)
            assertEquals(bits == 15, noCloud.carControlStatus(report, 1000) == CarControlStatus.BLUETOOTH)
            assertEquals(bits == 15, check.confirmedSettings(reports, 60_999)?.bothEnabled == true)
            assertNull(check.confirmedSettings(reports, 61_000))
            assertNull(check.confirmedSettings(reports, 999))
        }
    }

    @Test fun handoffRechecksTheLiveSessionAndNeverUsesAPreEditOrDisconnectedReading() {
        val original = BluetoothEntryProbe()
        val both = status(0xc1, 0x80)
        original.receive(both, 10)
        val tap = CarControlCheck(original.reports)
        assertNull(tap.confirmedSettings(original.reports, 11))
        original.authenticated()
        assertTrue(tap.confirmedSettings(original.reports, 12)!!.bothEnabled)
        original.invalidateForEdit()
        assertNull(tap.confirmedSettings(original.reports, 13))
        original.receive(status(0xc0, 0x80), 14)
        assertNull(tap.confirmedSettings(original.reports, 15))
        original.receive(both, 16)
        val replacement = BluetoothEntryProbe()
        replacement.authenticated()
        replacement.receive(both, 16)
        assertNull(tap.confirmedSettings(replacement.reports, 17))
        assertNull(tap.confirmedSettings(null, 17))
        original.close()
        assertNull(tap.confirmedSettings(original.reports, 18))
    }

    @Test fun cloudVerificationCannotOverrideLiveOffOrConfirmAcrossAReconnect() {
        val reports = MutableStateFlow<BluetoothEntryReport?>(null)
        val cloud = PassiveSettings(true, true)
        val tap = CarControlCheck(reports, cloud)
        assertEquals(cloud, tap.confirmedSettings(reports, 10))
        assertNull(tap.confirmedSettings(MutableStateFlow(null), 10))
        val on = BluetoothEntryReport(20, true, true, true, true)
        reports.value = on.copy(automaticUnlock = false)
        assertNull(tap.confirmedSettings(reports, 20))
        reports.value = on.copy(walkAwaySwitch = false)
        assertNull(tap.confirmedSettings(reports, 20))
        reports.value = on
        assertEquals(CarControlStatus.CONFLICT, PassiveSettings(approach = false).carControlStatus(on, 20))
        assertEquals(CarControlStatus.BLUETOOTH, PassiveSettings(approach = true).carControlStatus(on, 20))
        assertEquals(CarControlStatus.EXPIRED, PassiveSettings().carControlStatus(on, 60_020))
        assertEquals(CarControlStatus.UNKNOWN, PassiveSettings(walkAway = true).carControlStatus(null, 20))
    }

    @Test fun independentSwitchesAndAutomaticFlagsIgnoreUnrelatedFields() {
        // Exhaustively vary both bytes including every adjacent field.
        for (first in 0..255) for (second in 0..255) {
            val report = checkNotNull(BluetoothEntryReport.read(status(first, second), 42))
            val approach = first >= 128
            val walkAway = (first / 64) % 2 != 0
            val unlock = first % 2 != 0
            val lock = second >= 128
            assertEquals(BluetoothEntryReport(42, approach, unlock, walkAway, lock), report)
            assertEquals(approach && unlock, report.approachActive)
            assertEquals(walkAway && lock, report.walkAwayActive)
        }
    }

    @Test fun shortReportCannotMasqueradeAsOffOrRetainAPreviousReading() {
        val probe = BluetoothEntryProbe()
        probe.authenticated()
        val full = status(0xc1, 0x80)
        for (size in 0..19) {
            probe.receive(full.copyOf(20), 21)
            assertTrue(probe.reports.value!!.walkAwayActive)
            probe.receive(full.copyOf(size), 22)
            assertNull(probe.reports.value)
        }
        probe.receive(status(0, 0), 23)
        assertEquals(BluetoothEntryReport(23, false, false, false, false), probe.reports.value)
    }

    @Test fun earlyReportIsPublishedOnlyAfterAuthenticationAndClearedOnDisconnect() {
        Logx.setBle(true)
        val probe = BluetoothEntryProbe()
        val body = status(0x81, 0)
        probe.receive(body, 100)
        body.fill(0)
        assertNull(probe.reports.value)
        assertFalse(Logx.dump().contains("source=bluetooth"))
        probe.authenticated()
        assertEquals(BluetoothEntryReport(100, true, true, false, false), probe.reports.value)
        probe.receive(status(0x40, 0x80), 200)
        assertEquals(BluetoothEntryReport(200, false, false, true, true), probe.reports.value)
        probe.close()
        probe.receive(status(0xc1, 0x80), 300)
        probe.authenticated()
        assertNull(probe.reports.value)
        assertEquals(2, Logx.dump().lines().count { "source=bluetooth" in it })
    }

    @Test fun failedAuthenticationCannotLeakIntoTheNextSession() {
        Logx.setBle(true)
        val failed = BluetoothEntryProbe()
        failed.receive(status(0xc1, 0x80), 80)
        failed.close()
        failed.authenticated()
        val next = BluetoothEntryProbe()
        next.authenticated()
        assertNull(failed.reports.value)
        assertNull(next.reports.value)
        assertFalse(Logx.dump().contains("source=bluetooth"))
    }

    @Test fun onlyBleLoggingCanRecordTheFourFlags() {
        Logx.setHttp(true)
        Logx.setBle(false)
        val probe = BluetoothEntryProbe()
        probe.authenticated()
        val body = status(0xc0, 0x80)
        "private-fixture".toByteArray().copyInto(body)
        probe.receive(body, 100)
        assertEquals("", Logx.dump())
        assertFalse(probe.reports.value!!.approachActive)
        Logx.setBle(true)
        probe.receive(body, 120)
        val entry = Logx.dump().trim().substringAfter("D/carprox  ")
        assertEquals("source=bluetooth approachSwitch=true automaticUnlock=false walkAwaySwitch=true automaticLock=true", entry)
    }
}
