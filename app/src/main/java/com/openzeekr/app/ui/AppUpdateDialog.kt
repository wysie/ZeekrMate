package com.openzeekr.app.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.Observer
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.openzeekr.app.AppUpdateWorker
import com.openzeekr.app.R
import com.openzeekr.app.net.ReleaseInfo

@Composable
internal fun AppUpdateDialog(installed: String, release: ReleaseInfo, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val apk = release.apk
    var jobs by remember(apk) { mutableStateOf(emptyList<WorkInfo>()) }
    DisposableEffect(ctx, apk) {
        val source = apk?.let {
            WorkManager.getInstance(ctx).getWorkInfosForUniqueWorkLiveData(AppUpdateWorker.workName(it.sha256))
        }
        val observer = Observer<List<WorkInfo>> { jobs = it.orEmpty() }
        source?.observeForever(observer)
        onDispose { source?.removeObserver(observer) }
    }
    var installMessage by remember(apk) { mutableIntStateOf(0) }
    val active = jobs.firstOrNull { !it.state.isFinished }
    val failed = jobs.firstOrNull { it.state == WorkInfo.State.FAILED }
    val completedJob = jobs.firstOrNull { it.state == WorkInfo.State.SUCCEEDED }?.id
    var file by remember(release, completedJob) { mutableStateOf<java.io.File?>(null) }
    var verifying by remember(release, completedJob) { mutableStateOf(apk != null) }
    LaunchedEffect(release, completedJob, active?.id) {
        file = null
        verifying = apk != null && active == null
        if (apk != null && active == null) file = AppUpdateWorker.verifiedDownload(ctx, apk, release.version)
        verifying = false
    }
    val verifiedFile = file
    val ready = verifiedFile != null
    val percent = active?.progress?.getInt("percent", -1) ?: -1
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.nav_update_available_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.nav_update_available_body, release.version, installed))
                Text(stringResource(R.string.ota_release_notes), style = MaterialTheme.typography.titleSmall)
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val notes = remember(release.notes) { release.notes.lines().map(String::trim).filter(String::isNotEmpty) }
                    if (notes.isEmpty()) Text(stringResource(R.string.app_update_empty_notes))
                    for (line in notes) {
                        val heading = line.takeWhile { it == '#' }.length
                        when {
                            heading in 1..6 && line.getOrNull(heading) == ' ' ->
                                Text(line.drop(heading + 1), style = MaterialTheme.typography.titleSmall)
                            line.startsWith("- ") || line.startsWith("* ") ->
                                Text("• " + line.drop(2), style = MaterialTheme.typography.bodyMedium)
                            else -> Text(line, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                val message = when {
                    apk == null -> stringResource(R.string.app_update_no_apk)
                    active != null -> when (percent) {
                        -1 -> stringResource(R.string.app_update_queued)
                        100 -> stringResource(R.string.app_update_verifying)
                        else -> stringResource(R.string.app_update_progress, percent)
                    }
                    verifying -> stringResource(R.string.app_update_verifying)
                    ready && installMessage != 0 -> stringResource(installMessage)
                    !ready && failed != null -> stringResource(if (failed.outputData.getBoolean("mismatch", false))
                        R.string.app_update_mismatch else R.string.app_update_failed)
                    else -> null
                }
                if (message != null) Text(message, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            if (apk != null && active == null && !verifying) TextButton(onClick = {
                if (verifiedFile == null || !verifiedFile.isFile) {
                    file = null
                    installMessage = 0
                    AppUpdateWorker.enqueue(ctx, release)
                } else try {
                    if (ctx.packageManager.canRequestPackageInstalls()) {
                        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", verifiedFile)
                        ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                        installMessage = 0
                    } else {
                        installMessage = R.string.app_update_permission
                        ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}")))
                    }
                } catch (_: android.content.ActivityNotFoundException) {
                    installMessage = R.string.app_update_install_failed
                } catch (_: SecurityException) {
                    installMessage = R.string.app_update_install_failed
                }
            }) {
                Text(if (ready) stringResource(R.string.app_update_install) else
                    stringResource(R.string.app_update_download_size, Formatter.formatShortFileSize(ctx, apk.size)))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) {
            Text(stringResource(if (active != null || ready || apk == null) R.string.app_update_close else R.string.nav_later))
        } },
    )
}
