package com.openzeekr.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.background
import android.content.Context
import com.openzeekr.app.Deps
import com.openzeekr.app.R
import com.openzeekr.app.net.model.OtaStatus
import com.openzeekr.app.remote.CallResult
import com.openzeekr.app.remote.OtaRepository
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.openzeekr.app.ui.theme.Brand
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** How often to re-poll versionV2 while the car is actively downloading (the car does the work; we read). */
private const val OTA_POLL_MS = 10_000L
/** After an install/schedule action: poll faster, briefly, to catch the ~20s server-side state transition
 *  so the card updates without a manual Refresh (20 x 5s ~= 100s, covers the CONSENT -> PENDING -> STARTED ramp). */
private const val POST_ACTION_POLL_MS = 5_000L
private const val POST_ACTION_POLLS = 20

internal data class OtaFollowUp(
    val before: OtaStatus,
    val action: Action,
    val scheduledTime: String? = null,
) {
    enum class Action { INSTALL, SCHEDULE, CANCEL }

    // Lifecycle stops and changes to the phase do not grant another twenty reads.
    private var remaining = POST_ACTION_POLLS
    fun takePoll(): Boolean {
        if (remaining == 0) return false
        remaining--
        return true
    }

    fun finished(status: OtaStatus?): Boolean {
        if (status == null) return false
        if (status.installed || status.failed || status.availableAssignmentId != before.availableAssignmentId ||
            status.installationOrderId != before.installationOrderId) return true
        return when (action) {
            Action.INSTALL -> status.installing
            Action.SCHEDULE -> status.installing || (status.installScheduled &&
                (!before.installScheduled || status.scheduledTime == scheduledTime || status.scheduledTime != before.scheduledTime))
            Action.CANCEL -> !status.installActioned && !status.canCancel
        }
    }
}

@Composable
internal fun installDisclaimer(status: OtaStatus): String {
    val seconds = status.totalInstallationTimeSec
    return if (seconds == null || seconds <= 0L) stringResource(R.string.ota_duration_unknown)
    else stringResource(R.string.ota_disclaimer, (seconds / 60).coerceAtLeast(1L))
}

/** Friendly label for the stock OTA `newStatus` (hyphen or underscore form; see stock enum `rf/b`). */
private fun phaseLabel(context: Context, newStatus: String?): String = when (newStatus?.trim()?.uppercase()?.replace('-', '_')) {
    null, "" -> context.getString(R.string.ota_phase_checking)
    "NEWBORN", "NEW" -> context.getString(R.string.ota_phase_update_assigned)
    "DOWNLOAD_CONSENT_GRANTED" -> context.getString(R.string.ota_phase_download_starting)
    "DOWNLOAD_STARTED", "DOWNLOAD_PROGRESS" -> context.getString(R.string.ota_phase_downloading)
    "DOWNLOAD_PAUSE", "DOWNLOAD_DISTRIBUTE_PAUSE" -> context.getString(R.string.ota_phase_download_paused)
    "DOWNLOAD_COMPLETED" -> context.getString(R.string.ota_phase_downloaded)
    "DOWNLOAD_FAILED", "DOWNLOAD_FAILED_DISTRIBUTE", "FAILED" -> context.getString(R.string.ota_phase_download_failed)
    "DOWNLOAD_ABORTED", "ABORTED" -> context.getString(R.string.ota_phase_download_cancelled)
    "READY" -> context.getString(R.string.ota_phase_ready_to_install)
    "INSTALLATION_CONSENT_SCHEDULED" -> context.getString(R.string.ota_phase_install_scheduled)
    "INSTALLATION_CONSENT_GRANTED" -> context.getString(R.string.ota_phase_preparing_install)
    "INSTALLATION_PENDING", "INSTALLATION_DEFERRED" -> context.getString(R.string.ota_phase_vehicle_self_check)   // stock: "Vehicle self inspection in progress"
    "INSTALLATION_STARTED", "INSTALLATION_PROGRESS", "INSTALLING", "UPGRADING" -> context.getString(R.string.ota_phase_installing)
    "POSTINSTALLATION_START", "POSTINSTALLATION_STARTED" -> context.getString(R.string.ota_phase_finalizing)
    "INSTALLATION_COMPLETED", "INSTALLATION_FINISHED", "POSTINSTALLATION_COMPLETED", "COMPLETED", "INSTALLED" -> context.getString(R.string.ota_phase_installed)
    "INSTALLATION_FAILED", "INSTALLATION_FAILED_CRITICAL" -> context.getString(R.string.ota_phase_install_failed)
    "INSTALLATION_ABORTED" -> context.getString(R.string.ota_phase_install_aborted)
    "INSTALLATION_CONSENT_REVOKED", "USER_REVOKES_CONSENT_FOR_SCHEDULED" -> context.getString(R.string.ota_phase_install_cancelled)
    "TIMEOUT" -> context.getString(R.string.ota_phase_timed_out)
    else -> newStatus
}

/**
 * Software-update (OTA) tab. CHECKS whether the cloud has a new version for the car (stock
 * `ota/os/versionV2`) and, when the car is downloading an update, shows the LIVE phase + progress by
 * re-polling that same call (the car runs the GEEA FOTA download/flash itself; we only read its state).
 * A manual "Start download" kick is offered for the rare case the car hasn't auto-started. Once the car has
 * downloaded the package, Install now / Schedule install post ota/os/installation (captured byte-exact from
 * stock; no confirm call - the disclaimer is a client gate). The check needs the overseas credentials, so
 * on setups without them it fails soft.
 */
@Composable
fun OtaScreen(deps: Deps, modifier: Modifier = Modifier) {
    val config by deps.config.config.collectAsState()
    val vehicle = OtaRepository.Vehicle(config.vin, config.accountUuid, config.userId)
    androidx.compose.runtime.key(vehicle) {
        VehicleOtaScreen(deps, vehicle, modifier)
    }
}

@Composable
private fun VehicleOtaScreen(deps: Deps, vehicle: OtaRepository.Vehicle, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    var checking by remember { mutableStateOf(false) }
    var downloading by remember { mutableStateOf(false) }
    var installing by remember { mutableStateOf(false) }
    var cancelling by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<OtaStatus?>(null) }
    // Capture the offer rendered with these controls, even if a reply arrives before the next frame.
    val reviewed = status
    var disclaimerAccepted by remember { mutableStateOf(false) }
    var showCancelConfirm by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var followUp by remember { mutableStateOf<OtaFollowUp?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    fun isBusy() = checking || downloading || installing || cancelling || refreshing || followUp != null
    var error by remember { mutableStateOf<String?>(null) }
    // Time of the last successful read.
    var checkedAt by remember { mutableStateOf<Long?>(null) }

    fun currentOffer() = reviewed?.takeIf { it.actionState == status?.actionState && !isBusy() }

    fun display(updated: OtaStatus) {
        if (status?.actionState != updated.actionState) {
            disclaimerAccepted = false
            showCancelConfirm = false
        }
        status = updated
        error = null
        checkedAt = System.currentTimeMillis()
    }

    suspend fun refresh() {
        if (refreshing || installing || downloading || cancelling) return
        refreshing = true
        try {
            when (val r = deps.ota.checkUpdate(vehicle)) {
                is CallResult.Ok -> display(r.value)
                is CallResult.Err -> {
                    disclaimerAccepted = false
                    showCancelConfirm = false
                    error = context.getString(R.string.ota_err_check, r.message)
                }
            }
        } finally { refreshing = false }
    }

    // The Refresh button (both looks).
    fun doRefresh() {
        if (isBusy()) return
        checking = true; error = null
        scope.launch { refresh(); checking = false }
    }

    // Manual download kick (both looks).
    fun doStartDownload() {
        val shown = currentOffer()?.takeIf { it.canStartDownload } ?: return
        downloading = true; error = null
        scope.launch {
            when (val r = deps.ota.startDownload(vehicle, shown)) {
                is CallResult.Ok -> display(r.value)
                is CallResult.Err -> error = context.getString(R.string.ota_err_download_start, r.message)
            }
            downloading = false
        }
    }

    fun doInstall(shown: OtaStatus, now: Boolean, scheduledTime: String?) {
        if (isBusy() || !shown.canInstall || shown.actionState != status?.actionState || (now && !disclaimerAccepted)) return
        disclaimerAccepted = false
        installing = true; error = null
        scope.launch {
            when (val r = deps.ota.install(vehicle, shown, now = now, scheduledTime = scheduledTime)) {
                is CallResult.Ok -> display(r.value)
                is CallResult.Err -> error = if (now) context.getString(R.string.ota_err_install_start, r.message)
                    else context.getString(R.string.ota_err_install_schedule, r.message)
            }
            installing = false
            if (error == null) {
                val action = if (now) OtaFollowUp.Action.INSTALL else OtaFollowUp.Action.SCHEDULE
                followUp = OtaFollowUp(shown, action, scheduledTime)
            }
        }
    }

    val picker = rememberInstallPicker(reviewed?.actionState)

    // Native date+time picker chain -> "yyyy-MM-dd HH:mm:ss" (the format stock sends for SCHEDULE_INSTALL).
    fun pickScheduleAndInstall() {
        val shown = currentOffer()?.takeIf { it.canInstall } ?: return
        val cal = java.util.Calendar.getInstance()
        val owner = picker.activity() ?: return
        picker.show(android.app.DatePickerDialog(
            owner,
            date@{ _, y, m, d ->
                if (picker.activity() == null || currentOffer() == null) return@date
                picker.show(android.app.TimePickerDialog(
                    owner,
                    time@{ _, h, min ->
                        if (picker.activity() == null) return@time
                        cal.set(y, m, d, h, min, 0)
                        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
                        when {
                            cal.timeInMillis <= System.currentTimeMillis() -> error = context.getString(R.string.ota_future_time)
                            status?.actionState != shown.actionState || isBusy() -> error = context.getString(R.string.ota_review_again)
                            else -> doInstall(shown, now = false, scheduledTime = fmt.format(cal.time))
                        }
                    },
                    cal.get(java.util.Calendar.HOUR_OF_DAY), cal.get(java.util.Calendar.MINUTE), true,
                ))
            },
            cal.get(java.util.Calendar.YEAR), cal.get(java.util.Calendar.MONTH), cal.get(java.util.Calendar.DAY_OF_MONTH),
        ).apply { datePicker.minDate = System.currentTimeMillis() })
    }

    // DEV: abort the assignment to clear a STUCK install (car done but cloud frozen mid-install,
    // synchronizeStatus=NOK, blocking remote control). Aborts - does not finalize the update.
    fun doCancel() {
        val shown = currentOffer()?.takeIf { it.canCancel && showCancelConfirm && deps.config.current().devMode } ?: return
        showCancelConfirm = false
        cancelling = true; error = null
        scope.launch {
            when (val r = deps.ota.cancel(vehicle, shown)) {
                is CallResult.Ok -> display(r.value)
                is CallResult.Err -> error = context.getString(R.string.ota_err_cancel, r.message)
            }
            cancelling = false
            if (error == null) followUp = OtaFollowUp(shown, OtaFollowUp.Action.CANCEL)
        }
    }

    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            refresh()
            com.openzeekr.app.push.OtaStatusBus.events.collect { event ->
                // Pushes carry no assignment identity. Refresh instead of applying an
                // old phase to a newer package. A concurrent read already covers it.
                if (event.vin == null || event.vin == vehicle.vin) refresh()
            }
        }
    }

    // A single visible-screen loop owns both cadences. Stop fast checks when the
    // cloud acknowledges the request, and never run a second loop alongside it.
    LaunchedEffect(lifecycle, followUp, if (followUp == null) status?.active else null) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val action = followUp
            if (action != null) {
                while (action.takePoll()) {
                    if (action.finished(status)) { followUp = null; return@repeatOnLifecycle }
                    delay(POST_ACTION_POLL_MS)
                    refresh()
                }
                if (!action.finished(status)) error = context.getString(R.string.ota_check_again)
                followUp = null
            } else while (status?.active == true) {
                delay(OTA_POLL_MS)
                refresh()
            }
        }
    }

    val cfg by deps.config.config.collectAsState()
    val busy = isBusy()

    // Studio: its own layout over the same state and the same calls (OtaStudio.kt).
    if (Brand.isStudio) StudioOta(
        StudioOtaState(
            status = status,
            phase = phaseLabel(context, status?.newStatus),
            checkedAt = checkedAt?.let { android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(it)) },
            error = error,
            checking = checking || (refreshing && status == null), downloading = downloading, installing = installing, cancelling = cancelling,
            disclaimerAccepted = disclaimerAccepted,
            devMode = cfg.devMode, refreshing = refreshing, confirming = followUp != null,
        ),
        StudioOtaActions(
            onRefresh = { doRefresh() },
            onStartDownload = { doStartDownload() },
            onDisclaimer = { disclaimerAccepted = it && currentOffer()?.canInstall == true },
            onInstallNow = { reviewed?.let { doInstall(it, now = true, scheduledTime = null) } },
            onSchedule = { pickScheduleAndInstall() },
            onCancelUpdate = { if (currentOffer()?.canCancel == true) showCancelConfirm = true },
        ),
        modifier,
    ) else Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        SectionHeader(stringResource(R.string.ota_section_title))
        if (followUp != null) Text(stringResource(R.string.ota_confirming), color = Brand.accent)

        // Status card.
        CockpitCard {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(38.dp).clip(RoundedCornerShape(11.dp)).background(Brand.surface2), contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.SystemUpdate, null, tint = Brand.accent, modifier = Modifier.size(20.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.ota_vehicle_software), fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    Text(stringResource(R.string.ota_check_subtitle), color = Brand.muted, fontSize = 12.sp)
                }
            }

            status?.let { s ->
                Spacer(Modifier.height(2.dp))
                Text(stringResource(R.string.ota_current_version), color = Brand.muted, fontSize = 12.sp)
                Text(s.currentVersion ?: stringResource(R.string.ota_unknown), fontWeight = FontWeight.Bold, fontSize = 18.sp)
                if (s.updateAvailable) {
                    Text(stringResource(R.string.ota_update_available) + (s.targetVersion?.let { stringResource(R.string.ota_version_suffix, it) } ?: ""),
                        color = Brand.good, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                } else if (s.inProgress) {
                    if (s.installScheduled) Text(phaseLabel(context, s.newStatus), color = Brand.accent, fontSize = 13.sp)
                    s.targetVersion?.let { Text(it, color = Brand.muted, fontSize = 13.sp) }
                } else if (!s.installed && !s.failed && s.currentVersion != null) {
                    Text(stringResource(R.string.ota_up_to_date), color = Brand.muted, fontSize = 13.sp)
                }

                // Live phase + progress bar - tracks BOTH the download and the install (the car does the work;
                // we poll versionV2, which carries the phase in newStatus and the % in reason/progress).
                if (s.downloading || s.readyToInstall || s.installing) {
                    Spacer(Modifier.height(6.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(phaseLabel(context, s.newStatus), color = Brand.accent, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        s.progressPercent?.let { Text(stringResource(R.string.ota_percent, it), color = Brand.accent, fontWeight = FontWeight.SemiBold, fontSize = 13.sp) }
                    }
                    Spacer(Modifier.height(4.dp))
                    val pct = s.progressPercent
                    if (s.readyToInstall) {
                        LinearProgressIndicator(progress = { 1f }, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)))
                    } else if (pct != null) {
                        LinearProgressIndicator(progress = { pct / 100f }, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)))
                    } else {
                        // STARTED with no percent yet - indeterminate until *_PROGRESS reports one.
                        LinearProgressIndicator(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)))
                    }
                    s.totalInstallationTimeSec?.takeIf { it > 0 && (s.downloading || s.readyToInstall) }?.let {
                        Text(stringResource(R.string.ota_est_install_time, (it / 60).coerceAtLeast(1L)), color = Brand.faint, fontSize = 11.sp)
                    }
                    if (s.installing) Text(stringResource(R.string.ota_installing_warning),
                        color = Brand.faint, fontSize = 11.sp)
                }

                // Install controls - the car has the package (ready) OR an install is already scheduled.
                // From a scheduled state the same endpoint overrides it: Install now, or pick a new time.
                if ((s.readyToInstall || s.installScheduled) && !s.canInstall) {
                    Text(stringResource(R.string.ota_missing_order), color = Brand.muted)
                }
                if (s.canInstall) {
                    Spacer(Modifier.height(8.dp))
                    if (s.installScheduled) {
                        s.scheduledTime?.takeIf { it.isNotBlank() }?.let {
                            Text(stringResource(R.string.ota_scheduled_for, it), color = Brand.accent, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                            Text(stringResource(R.string.ota_scheduled_hint), color = Brand.muted, fontSize = 12.sp)
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        androidx.compose.material3.Checkbox(checked = disclaimerAccepted, enabled = !busy, onCheckedChange = { disclaimerAccepted = it && currentOffer()?.canInstall == true })
                        Text(installDisclaimer(s),
                            color = Brand.muted, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    }
                    // Install now needs the disclaimer (starts the flash immediately); rescheduling is for later
                    // so it isn't gated behind it.
                    PrimaryButton(if (installing) stringResource(R.string.ota_working) else stringResource(R.string.ota_install_now), Modifier.fillMaxWidth(),
                        enabled = disclaimerAccepted && !busy) { reviewed?.let { doInstall(it, now = true, scheduledTime = null) } }
                    Spacer(Modifier.height(6.dp))
                    PrimaryButton(if (s.installScheduled) stringResource(R.string.ota_change_schedule) else stringResource(R.string.ota_schedule_install),
                        Modifier.fillMaxWidth(), tint = Brand.muted, enabled = !busy) { pickScheduleAndInstall() }
                }
                if (s.installed) {
                    Spacer(Modifier.height(6.dp))
                    Text(stringResource(R.string.ota_installed_check), color = Brand.good, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                }
                if (s.failed) {
                    Spacer(Modifier.height(6.dp))
                    Text(phaseLabel(context, s.newStatus), color = Brand.crit, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                }

                if (s.releaseNotes.isNotEmpty()) {
                    Spacer(Modifier.height(2.dp))
                    Text(stringResource(R.string.ota_release_notes), color = Brand.muted, fontSize = 12.sp)
                    s.releaseNotes.forEach { note ->
                        Text(stringResource(R.string.ota_release_note_item, note.trim()), color = Brand.faint, fontSize = 12.sp)
                    }
                }
            }
            error?.let { Text(it, color = Brand.crit, fontSize = 12.5.sp) }

            PrimaryButton(if (checking) stringResource(R.string.ota_checking) else stringResource(R.string.ota_refresh), Modifier.fillMaxWidth(), enabled = !busy) {
                doRefresh()
            }
            // Manual download kick - only when an update is assigned but the car hasn't auto-started it.
            status?.takeIf { it.canStartDownload }?.let {
                PrimaryButton(if (downloading) stringResource(R.string.ota_starting) else stringResource(R.string.ota_start_download), Modifier.fillMaxWidth(), enabled = !busy) {
                    doStartDownload()
                }
            }
            // DEV-only: cancel/abort the assignment - recovery for a stuck install. Shown only in dev mode
            // and only when there's an assignment to cancel. Destructive, so it confirms first.
            if (cfg.devMode && status?.canCancel == true) {
                androidx.compose.material3.TextButton(
                    onClick = { if (currentOffer()?.canCancel == true) showCancelConfirm = true },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (cancelling) stringResource(R.string.ota_cancelling) else stringResource(R.string.ota_cancel_update_dev), color = Brand.crit, fontSize = 13.sp) }
            }
        }
    }

    if (showCancelConfirm && cfg.devMode && status?.canCancel == true) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showCancelConfirm = false },
            containerColor = Brand.surface,
            shape = androidx.compose.material3.MaterialTheme.shapes.small,
            title = { Text(stringResource(R.string.ota_cancel_title)) },
            text = {
                Text(
                    stringResource(R.string.ota_cancel_body),
                    fontSize = 13.sp,
                )
            },
            confirmButton = {
                androidx.compose.material3.TextButton(enabled = !busy, onClick = { doCancel() }) {
                    Text(stringResource(R.string.ota_cancel_confirm), color = Brand.crit)
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { showCancelConfirm = false }) { Text(stringResource(R.string.ota_keep)) }
            },
        )
    }
}

/** Both native pickers belong to the visible vehicle and offer. */
@Composable
internal fun rememberInstallPicker(offer: OtaStatus?): InstallPicker {
    val context = androidx.compose.ui.platform.LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val picker = remember(context, lifecycle) { InstallPicker(context) }
    androidx.compose.runtime.DisposableEffect(picker, offer) {
        onDispose { picker.dismiss() }
    }
    return picker
}

internal class InstallPicker(private val context: android.content.Context) {
    private var dialog: android.app.Dialog? = null

    fun activity() = generateSequence(context) { (it as? android.content.ContextWrapper)?.baseContext }
        .filterIsInstance<android.app.Activity>().firstOrNull()?.takeUnless { it.isFinishing || it.isDestroyed }

    fun show(next: android.app.Dialog) {
        if (activity() == null) return
        dismiss()
        dialog = next
        next.setOnDismissListener { if (dialog === next) dialog = null }
        next.show()
    }

    fun dismiss() {
        runCatching { dialog?.dismiss() }
        dialog = null
    }
}
