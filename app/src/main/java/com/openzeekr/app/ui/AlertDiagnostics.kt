package com.openzeekr.app.ui

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openzeekr.app.App
import com.openzeekr.app.R
import com.openzeekr.app.push.PushStatus
import com.openzeekr.app.ui.theme.Brand
import com.openzeekr.app.util.CarNotifier

@Composable
internal fun AlertDiagnostics() {
    val app = LocalContext.current.applicationContext as? App ?: return
    val cfg by app.deps.config.config.collectAsState()
    val status by app.push.state.collectAsState()
    val account = remember(cfg) { CarNotifier.accountKey(cfg) }
    fun formatted(time: Long) = DateUtils.formatDateTime(app, time,
        DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH)

    key(account) {
        val times by remember { CarNotifier.alertTimes(app, account) }
            .collectAsState(CarNotifier.AlertTimes(0, 0))
        val message = when (status) {
            PushStatus.UNCONFIGURED -> R.string.settings_push_missing
            PushStatus.WAITING -> R.string.settings_push_waiting
            PushStatus.REGISTERING -> R.string.settings_push_connecting
            PushStatus.FAILED -> R.string.settings_push_failed
            PushStatus.REGISTERED -> if (times.push > 0) R.string.settings_push_active else R.string.settings_push_registered
        }
        Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(stringResource(R.string.settings_alerts), color = Brand.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(stringResource(message), color = Brand.muted, fontSize = 13.sp)
            if (cfg.overseasReady && status != PushStatus.REGISTERED) {
                Text(stringResource(R.string.settings_push_inbox), color = Brand.muted, fontSize = 13.sp)
            }
            if (times.push > 0) Text(stringResource(R.string.settings_last_push, formatted(times.push)), fontSize = 13.sp, color = Brand.muted)
            if (times.inbox > 0) Text(stringResource(R.string.settings_last_inbox, formatted(times.inbox)), fontSize = 13.sp, color = Brand.muted)
        }
    }
}
