package com.openzeekr.app.ui

import android.text.format.DateFormat
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.openzeekr.app.R
import com.openzeekr.app.ble.AutomaticKeyEvent
import com.openzeekr.app.ble.AutomaticKeyEvent.Outcome
import com.openzeekr.app.ble.AutomaticKeyEvent.Trigger
import java.util.Date

@Composable
internal fun KeyActivityRow(events: List<AutomaticKeyEvent>, paused: Boolean) {
    val title = stringResource(R.string.key_activity)
    val latest = events.maxByOrNull { it.time }
    val pause = if (paused) stringResource(R.string.key_event_excluded) else null
    if (latest == null) {
        StudioRow(title, subtitle = pause ?: stringResource(R.string.key_activity_empty), icon = Icons.Filled.History)
        return
    }
    var show by remember { mutableStateOf(false) }
    StudioNavRow(title, subtitle = pause ?: eventTitle(latest), icon = Icons.Filled.History) { show = true }
    if (show) StudioSheet(
        onDismiss = { show = false }, title = title, subtitle = stringResource(R.string.key_activity_session),
    ) {
        StudioCard {
            events.sortedByDescending { it.time }.forEach { event ->
                val result = stringResource(event.outcome.description())
                val detail = if (event.trigger == Trigger.LINK_LOSS) stringResource(R.string.key_activity_loss, result) else result
                StudioRow(eventTitle(event), subtitle = detail)
            }
        }
        StudioButton(stringResource(R.string.inbox_close), Modifier.fillMaxWidth(), StudioButtonStyle.Tonal,
            onClick = { show = false })
    }
}

@Composable
private fun eventTitle(event: AutomaticKeyEvent): String {
    val label = when (event.trigger) {
        Trigger.APPROACH -> R.string.key_activity_approach
        Trigger.WALK_AWAY, Trigger.LINK_LOSS -> R.string.key_activity_walk
    }
    val context = LocalContext.current
    val date = Date(event.time)
    val time = DateFormat.getTimeFormat(context).format(date)
    val stamp = if (android.text.format.DateUtils.isToday(event.time)) time
        else DateFormat.getDateFormat(context).format(date) + " " + time
    return stringResource(R.string.key_activity_when, stringResource(label), stamp)
}

private fun Outcome.description() = when (this) {
    Outcome.UNLOCK_ACCEPTED -> R.string.key_event_unlock_accepted
    Outcome.LOCK_VERIFIED -> R.string.key_event_lock_verified
    Outcome.ALREADY_UNLOCKED -> R.string.key_event_already_unlocked
    Outcome.ALREADY_LOCKED -> R.string.key_event_already_locked
    Outcome.REJECTED -> R.string.key_event_rejected
    Outcome.NO_REPLY -> R.string.key_event_no_reply
    Outcome.WRITE_FAILED -> R.string.key_event_write_failed
    Outcome.LOCK_UNCONFIRMED -> R.string.key_event_lock_unconfirmed
    Outcome.STILL_UNLOCKED -> R.string.key_event_still_unlocked
    Outcome.DOOR_OPEN -> R.string.key_event_door_open
    Outcome.EXCLUDED -> R.string.key_event_excluded
    Outcome.IN_USE -> R.string.key_event_in_use
    Outcome.NO_APPROACH -> R.string.key_event_no_approach
    Outcome.MOTION_BLOCKED -> R.string.key_event_motion_blocked
    Outcome.STALE -> R.string.key_event_stale
    Outcome.UNAVAILABLE -> R.string.key_event_unavailable
    Outcome.MANUAL -> R.string.key_event_manual
    Outcome.WAIT_FOR_DEPARTURE -> R.string.key_event_wait_for_departure
    Outcome.INTERRUPTED -> R.string.key_event_interrupted
}
