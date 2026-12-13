package com.openzeekr.app.ble

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PassiveSettingsTest {
    @Test fun failedOrPartialWritePreservesIndependentReading() {
        val previous = PassiveSettings(true, false)
        assertEquals(previous, PassiveChange(PassiveChangeResult.SEND_FAILED).updated(previous, PassiveSetting.APPROACH))
        assertEquals(PassiveSettings(null, false),
            PassiveChange(PassiveChangeResult.UNCONFIRMED).updated(previous, PassiveSetting.APPROACH))
        assertEquals(PassiveSettings(true, true), PassiveChange(PassiveChangeResult.CONFIRMED, PassiveSettings(walkAway = true))
            .updated(previous, PassiveSetting.WALK_AWAY))
    }

    private val target = PassiveKeyTarget("account", "region-account", "service", "car", "phone", "key")
    private val ours = KeyItem("key", vin = "car", deviceId = "phone", approachUnlock = 0, walkAwayLock = 1)

    private fun read(vararg items: KeyItem) =
        target.read(DkResp(code = "000000", data = items.toList()))

    @Test fun readsOnlyOneMatchingKeyOnTheSelectedCar() {
        val otherPhone = ours.copy(deviceId = "other-phone")
        val otherCar = ours.copy(vin = "other-car")
        val oldKey = ours.copy(dkId = "old-key")
        assertEquals(PassiveSettings(false, true), read(oldKey, otherPhone, otherCar, ours))
        assertEquals(PassiveSettings(), read(oldKey, otherPhone, otherCar))
        assertEquals(PassiveSettings(), read(ours, ours))
        assertEquals(PassiveSettings(false, true), read(ours.copy(deviceId = null, vin = null)))
    }

    @Test fun treatsOmittedAndUnrecognisedFlagsIndependently() {
        assertEquals(PassiveSettings(null, false), read(ours.copy(approachUnlock = null, walkAwayLock = 0)))
        assertEquals(PassiveSettings(true, null), read(ours.copy(approachUnlock = 1, walkAwayLock = 2)))
        assertEquals(PassiveSettings(), read())
    }

    @Test fun rejectedRepliesCannotConfirmSettings() {
        assertEquals(PassiveSettings(), target.read(DkResp("000000", data = listOf(ours), success = false)))
        assertEquals(PassiveSettings(), target.read(DkResp("FAIL", data = listOf(ours), success = true)))
    }

    @Test fun delayedConfirmationRetriesOnlyTheReadForTheRequestedSwitch() = runBlocking {
        var writes = 0
        val replies = listOf(PassiveSettings(), PassiveSettings(true, false), PassiveSettings(false, true)).iterator()
        val result = changePassiveSetting(PassiveSetting.WALK_AWAY, true, { true },
            send = { writes++; true }, read = replies::next, wait = {})
        assertEquals(1, writes)
        assertFalse(replies.hasNext())
        assertEquals(PassiveChange(PassiveChangeResult.CONFIRMED, PassiveSettings(false, true)), result)
    }

    @Test fun declinedWriteDoesNotConfirmOrRetryAndMissingReplyNeverBecomesOff() = runBlocking {
        val failed = changePassiveSetting(PassiveSetting.APPROACH, false, { true },
            send = { false }, read = { error("read after failed write") }, wait = {})
        assertEquals(PassiveChangeResult.SEND_FAILED, failed.result)
        var writes = 0
        var reads = 0
        val unclear = changePassiveSetting(PassiveSetting.APPROACH, false, { true },
            send = { writes++; true }, read = { reads++; PassiveSettings(walkAway = true) }, wait = {})
        assertEquals(1, writes)
        assertEquals(4, reads)
        assertEquals(PassiveChange(PassiveChangeResult.UNCONFIRMED, PassiveSettings(walkAway = true)), unclear)
    }

    @Test fun priorOrMidReadSelectionChangeCannotWriteOrConfirmForAnotherKey() = runBlocking {
        var selected = false
        changePassiveSetting(PassiveSetting.WALK_AWAY, false, { selected },
            send = { error("write after switch") }, read = { error("read after switch") })
        var read = false
        selected = true
        val result = changePassiveSetting(PassiveSetting.WALK_AWAY, false, { selected },
            send = { true }, read = { selected = false; read = true; PassiveSettings(walkAway = false) }, wait = {})
        assertTrue(read)
        assertEquals(PassiveChange(PassiveChangeResult.UNCONFIRMED), result)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun stalledWriteAndSlowConfirmationShareOneDeadlineAndNeverResend() = runTest {
        for (writeDelay in listOf(20_000L, 4_000L)) {
            val started = testScheduler.currentTime
            var writes = 0
            var reads = 0
            val result = changePassiveSetting(PassiveSetting.APPROACH, false, { true },
                send = { writes++; delay(writeDelay); true },
                read = { reads++; delay(10_000L); PassiveSettings(approach = false) })
            assertEquals(12_000L, testScheduler.currentTime - started)
            assertEquals(1, writes)
            assertEquals(if (writeDelay > 12_000L) 0 else 1, reads)
            assertEquals(PassiveChangeResult.UNCONFIRMED, result.result)
            assertEquals(PassiveSettings(null, true), result.updated(PassiveSettings(true, true), PassiveSetting.APPROACH))
        }
    }
}
