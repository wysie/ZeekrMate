package com.openzeekr.app.ble

import com.openzeekr.app.util.Logx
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
