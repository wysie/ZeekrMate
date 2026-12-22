package com.openzeekr.app.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry
import com.openzeekr.app.R
import com.openzeekr.app.ble.AutomaticKeyEvent
import com.openzeekr.app.ble.AutomaticKeyEvent.Outcome
import com.openzeekr.app.ble.AutomaticKeyEvent.Trigger
import com.openzeekr.app.net.model.InboxMessage
import com.openzeekr.app.net.model.OtaStatus
import com.openzeekr.app.net.model.forDisplay
import com.openzeekr.app.ui.theme.OpenZeekrTheme
import com.openzeekr.app.ui.theme.ThemeKeys
import org.junit.Rule
import org.junit.Test

class SecondaryScreenTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun label(id: Int) = compose.onNodeWithText(context.getString(id))

    @Test fun phoneKeyShowsBothOutcomesAndClearsForAnEmptyKey() {
        val time = System.currentTimeMillis()
        val events = mutableStateOf(listOf(
            AutomaticKeyEvent(time, Trigger.LINK_LOSS, Outcome.LOCK_VERIFIED),
            AutomaticKeyEvent(time - 180_000, Trigger.APPROACH, Outcome.STALE),
        ))
        val paused = mutableStateOf(false)
        compose.setContent {
            OpenZeekrTheme(ThemeKeys.DARK) {
                StudioPage { StudioCard { KeyActivityRow(events.value, paused.value) } }
            }
        }
        label(R.string.key_activity).performClick()
        compose.onNodeWithText(context.getString(R.string.key_event_lock_verified), substring = true).performScrollTo().assertIsDisplayed()
        label(R.string.key_event_stale).performScrollTo().assertIsDisplayed()
        label(R.string.inbox_close).performScrollTo().performClick()
        compose.runOnIdle { paused.value = true }
        label(R.string.key_event_excluded).assertIsDisplayed()
        compose.runOnIdle { events.value = emptyList(); paused.value = false }
        label(R.string.key_activity_empty).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.key_event_lock_verified), substring = true).assertDoesNotExist()
    }

    @Test fun ambiguousMessageExplainsTheMissingNameAndDoesNotOpenADeepLink() {
        val message = InboxMessage("event", "Operation log", "The switch is on.", "LOG",
            "zeekr-overseas://message", null, System.currentTimeMillis(), false).forDisplay()
        val selected = mutableStateOf<InboxMessage?>(null)
        compose.setContent {
            OpenZeekrTheme(ThemeKeys.LIGHT) {
                StudioInbox(
                    StudioInboxState(listOf(message, message.copy(id = "other", title = "Door locked", read = true)),
                        loading = false, hasMore = false, error = null, hasUnread = true, markingAll = false,
                        open = selected.value),
                    StudioInboxActions({}, {}, {}, {}, { selected.value = it }, { selected.value = null }, { error("unexpected link") }),
                )
            }
        }
        compose.onNodeWithText(requireNotNull(message.title)).performClick()
        label(R.string.inbox_unknown_switch).performScrollTo().assertIsDisplayed()
        label(R.string.inbox_open_link).assertDoesNotExist()
        label(R.string.inbox_close).performScrollTo().performClick()
        label(R.string.inbox_unknown_switch).assertDoesNotExist()
    }

    @Test fun installationNeedsAnOrderAndUnknownDurationIsNeverZeroMinutes() {
        val shown = mutableStateOf(OtaStatus("2.3.1", "2.3.2", emptyList(), newStatus = "READY",
            availableAssignmentId = 1))
        compose.setContent {
            OpenZeekrTheme(ThemeKeys.LIGHT) {
                StudioOta(
                    StudioOtaState(shown.value, context.getString(R.string.ota_phase_ready_to_install),
                        "18:39", null, checking = false, downloading = false, installing = false,
                        cancelling = false, disclaimerAccepted = false, devMode = true),
                    StudioOtaActions({}, {}, {}, {}, {}, {}),
                )
            }
        }
        label(R.string.ota_missing_order).performScrollTo().assertIsDisplayed()
        label(R.string.ota_install_now).assertDoesNotExist()
        label(R.string.ota_cancel_update_dev).assertDoesNotExist()
        compose.runOnIdle { shown.value = shown.value.copy(installationOrderId = "order") }
        label(R.string.ota_duration_unknown).performScrollTo().assertIsDisplayed()
        label(R.string.ota_install_now).performScrollTo().assertIsNotEnabled()
    }
}
