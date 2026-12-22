package com.openzeekr.app.ble

import com.openzeekr.app.ble.AutomaticKeyEvent.Outcome
import com.openzeekr.app.ble.AutomaticKeyEvent.Trigger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomaticKeyHistoryTest {
    private val key = PassiveKeyTarget("user", "account", "site", "car", "device", "key")

    @Test fun lateLockDoesNotReplaceNewerDepartureOrAnUnlock() = runTest {
        val history = AutomaticKeyHistory { key }
        val old = history.begin(key.vin, Trigger.LINK_LOSS)
        history.begin(key.vin, Trigger.WALK_AWAY)?.finish(Outcome.LOCK_VERIFIED)
        history.begin(key.vin, Trigger.APPROACH)?.finish(Outcome.ALREADY_UNLOCKED)
        old?.finish(Outcome.LOCK_UNCONFIRMED)
        assertEquals(listOf(Outcome.ALREADY_UNLOCKED, Outcome.LOCK_VERIFIED),
            history.forKey(key).first().map { it.outcome })
    }

    @Test fun switchingAccountsSigningOutOrReplacingTheKeyClearsPendingAndFinishedAttempts() = runTest {
        for (next in listOf(key.copy(accountUuid = "another"), key.copy(cloudKeyId = "replacement"), null)) {
            var active: PassiveKeyTarget? = key
            val history = AutomaticKeyHistory { active }
            history.begin(key.vin, Trigger.WALK_AWAY)?.finish(Outcome.ALREADY_LOCKED)
            val pending = history.begin(key.vin, Trigger.APPROACH)
            active = next
            history.clearIfKeyChanged()
            assertTrue(history.forKey(next).first().isEmpty())
            active = key
            pending?.finish(Outcome.UNLOCK_ACCEPTED)
            assertTrue(history.forKey(key).first().isEmpty())
        }
    }

    @Test fun manualOverrideCannotReplaceSentCommand() = runTest {
        val history = AutomaticKeyHistory { key }
        val pending = history.begin(key.vin, Trigger.APPROACH)!!
        pending.sent = true
        history.manualOverride()
        pending.finish(Outcome.UNLOCK_ACCEPTED)
        assertEquals(Outcome.UNLOCK_ACCEPTED, history.forKey(key).first().single().outcome)
    }

    @Test fun clearingOneSessionDoesNotEraseTheNextFallbackKey() {
        val first = DkCrypto.CMAC_FALLBACK_KEY
        val expected = first.copyOf()
        first.fill(0)
        assertTrue(expected.contentEquals(DkCrypto.CMAC_FALLBACK_KEY))
    }
}
