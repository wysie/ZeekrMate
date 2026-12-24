package com.openzeekr.app.ui

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openzeekr.app.R
import com.openzeekr.app.ble.AutomaticKeyEvent
import com.openzeekr.app.ble.AutomaticKeyEvent.Outcome
import com.openzeekr.app.ble.AutomaticKeyEvent.Trigger
import com.openzeekr.app.ui.theme.Brand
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
        val sorted = events.sortedByDescending { it.time }
        StudioCard(padding = PaddingValues(horizontal = 14.dp, vertical = 6.dp), spacing = 4.dp) {
            sorted.forEachIndexed { idx, event ->
                if (idx > 0) StudioDivider()
                val result = stringResource(event.outcome.description())
                val detail = if (event.trigger == Trigger.LINK_LOSS) stringResource(R.string.key_activity_loss, result) else result
                val (icon, tint) = event.outcome.visual()
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        Modifier.size(34.dp).clip(CircleShape).background(Brand.tint(tint)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(icon, null, tint = tint, modifier = Modifier.size(18.dp))
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(eventTitle(event), fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, color = Brand.text)
                        Text(detail, style = MaterialTheme.typography.bodyMedium, color = Brand.muted)
                    }
                }
            }
        }
        StudioButton(stringResource(R.string.inbox_close), Modifier.fillMaxWidth(), StudioButtonStyle.Tonal,
            onClick = { show = false })
    }
}

private fun Outcome.visual(): Pair<ImageVector, Color> = when (this) {
    Outcome.UNLOCK_ACCEPTED, Outcome.LOCK_VERIFIED -> Icons.Filled.CheckCircle to Brand.good
    Outcome.ALREADY_UNLOCKED, Outcome.ALREADY_LOCKED, Outcome.MANUAL, Outcome.EXCLUDED -> Icons.Filled.Info to Brand.accent
    Outcome.REJECTED, Outcome.NO_REPLY, Outcome.WRITE_FAILED, Outcome.LOCK_UNCONFIRMED, Outcome.STILL_UNLOCKED ->
        Icons.Filled.ErrorOutline to Brand.crit
    Outcome.DOOR_OPEN, Outcome.IN_USE, Outcome.STALE, Outcome.UNAVAILABLE -> Icons.Filled.Warning to Brand.energy
    Outcome.NO_APPROACH, Outcome.MOTION_BLOCKED, Outcome.WAIT_FOR_DEPARTURE, Outcome.INTERRUPTED ->
        Icons.Filled.Info to Brand.muted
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
