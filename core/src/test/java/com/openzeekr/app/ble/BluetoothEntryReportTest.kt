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

    private fun vehicle(central: Int, locks: Int, doors: Int = 0xaa, seconds: Int = 1234) =
        DkPayload.wrap(7, seconds, ByteArray(16).apply {
            this[0] = doors.toByte()
            this[1] = locks.toByte()
            this[11] = (0xac or central).toByte()
            this[12] = 0xc1.toByte()
            this[13] = 0x80.toByte()
        })

    @Test fun observed009TransitionNeedsCentralAndAllFourDoorLocksToAgree() {
        val probe = BluetoothEntryProbe()
        probe.receive(vehicle(3, 0xaa), 1_234_200)
        assertNull(probe.reports.value)
        probe.authenticated()
        assertEquals(BluetoothLockReading(true, 1_234_000), probe.reports.value?.lock)
        // The 009 can change the central state before the door actuators.
        probe.receive(vehicle(1, 0xaa), 1_234_300)
        assertNull(probe.reports.value?.lock)
        probe.receive(vehicle(1, 0x55, doors = 0xa9), 1_234_400)
        assertEquals(BluetoothLockReading(false, 1_234_000), probe.reports.value?.lock)
        probe.receive(vehicle(3, 0xa5), 1_234_500)
        assertNull(probe.reports.value?.lock)
        probe.receive(vehicle(3, 0xaa), 1_234_600)
        assertEquals(true, probe.reports.value?.lock?.locked)
        probe.close()
        assertNull(probe.reports.value)
    }

    @Test fun disconnectSeesTheLastAuthenticatedChangeEvenWhenThePhoneWasIdle() {
        val probe = BluetoothEntryProbe()
        val session = WalkAwaySession()
        probe.receive(vehicle(3, 0xaa), 1_234_200)
        assertNull(probe.walkAway.last)
        probe.authenticated()
        session.observe(DkBleManager.State.SESSION_READY, "009", probe.walkAway)
        repeat(2) { assertEquals(true, session.sample("009", far = true)?.locked) }
        // A door unlocked between the last RSSI poll and the disconnect.
        probe.receive(vehicle(1, 0x55, seconds = 1236), 1_236_500)
        probe.close()
        assertNull(probe.reports.value)
        val drop = requireNotNull(session.observe(DkBleManager.State.IDLE, null))
        assertEquals(BluetoothLockReading(false, 1_236_000), drop.last)
        assertFalse(drop.distantLockedOnly(1_242_000, null))
    }

    @Test fun anInterveningHandleUnlockOrMixedReportInvalidatesTheApproachEvenBetweenSamples() {
        for (interrupted in listOf(vehicle(1, 0x55), vehicle(3, 0xa5), vehicle(3, 0xaa, 0xa9), byteArrayOf())) {
            val probe = BluetoothEntryProbe()
            probe.authenticated()
            fun locked() = checkNotNull(probe.reports.value)
            probe.receive(vehicle(3, 0xaa), 1_234_000)
            val path = ApproachPath()
            path.observe(0, 1_234_000, locked(), far = true, moving = true)
            path.observe(1100, 1_235_100, locked(), far = true, moving = true)
            val approach = checkNotNull(path.take())
            probe.receive(vehicle(3, 0xaa, seconds = 1235), 1_235_200)
            assertTrue(approach.matches(locked(), 1200))
            probe.receive(interrupted, 1_235_300)
            probe.receive(vehicle(3, 0xaa, seconds = 1235), 1_235_400)
            assertFalse(approach.matches(locked(), 1400))
            assertFalse(probe.walkAway.lockedThroughout)
        }
    }

    @Test fun partialLocksAndUnrecognisedCodesNeverCountAsLocked() {
        for (central in 0..3) for (locks in 0..255) {
            val report = checkNotNull(BluetoothEntryReport.read(vehicle(central, locks), 1_235_000))
            val expected = when {
                central == 3 && locks == 0xaa -> true
                central == 1 && locks == 0x55 -> false
                else -> null
            }
            assertEquals(expected, report.lock?.locked)
            assertTrue(report.approachActive && report.walkAwayActive)
        }
        for (doors in 0..255) if (doors != 0xaa) {
            assertNull(BluetoothEntryReport.read(vehicle(3, 0xaa, doors), 1_235_000)?.lock)
        }
    }

    @Test fun lockAgeUsesCarTimeEvenWhenTheSettingsJustArrived() {
        val old = checkNotNull(BluetoothEntryReport.read(vehicle(3, 0xaa), 1_295_000))
        assertTrue(old.validForMs(1_295_000) > 0)
        assertFalse(checkNotNull(old.lock).freshAt(1_295_000))
        // Small positive car RTC skew (+1..+15s) is clamped to receipt time rather than discarding lock status.
        val skewed = checkNotNull(BluetoothEntryReport.read(vehicle(3, 0xaa, seconds = 1236), 1_235_000))
        assertEquals(BluetoothLockReading(true, 1_235_000), skewed.lock)
        for (time in listOf(0, 1251, -1)) {
            assertNull(BluetoothEntryReport.read(vehicle(3, 0xaa, seconds = time), 1_235_000)?.lock)
        }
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

    @Test fun onlyBleLoggingCanRecordTheFlagsAndLockSummary() {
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
        assertEquals("event=KEY_READING source=bluetooth approachSwitch=true automaticUnlock=false walkAwaySwitch=true automaticLock=true " +
            "previousBleLocked=unknown bleLocked=unknown bleReportAgeMs=unknown", entry)
        probe.receive(vehicle(3, 0xaa), 1_234_560)
        assertTrue(Logx.dump().trim().endsWith("bleLocked=true bleReportAgeMs=560"))
        probe.receive(vehicle(1, 0x55, seconds = 1235), 1_235_120)
        assertTrue(Logx.dump().trim().endsWith("previousBleLocked=true bleLocked=false bleReportAgeMs=120"))
        assertFalse(Logx.dump().contains("COMMAND_REQUEST"))
    }
}
