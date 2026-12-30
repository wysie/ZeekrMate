package com.openzeekr.app.ui

import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.BluetoothConnected
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.key
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.openzeekr.app.R
import com.openzeekr.app.ble.BluetoothEntryReport
import com.openzeekr.app.ble.BluetoothLockReading
import com.openzeekr.app.ble.CarControlCheck
import com.openzeekr.app.ble.CarControlStatus
import com.openzeekr.app.ble.carControlStatus
import com.openzeekr.app.ble.DkBleManager
import com.openzeekr.app.ble.CalibrationTestController
import com.openzeekr.app.ble.PassiveChange
import com.openzeekr.app.ble.PassiveKeyTarget
import com.openzeekr.app.ble.PassiveChangeResult
import com.openzeekr.app.ble.PassiveSetting
import com.openzeekr.app.ble.PassiveSettings
import com.openzeekr.app.ble.changePassiveSetting
import com.openzeekr.app.ble.DkProvisioning
import com.openzeekr.app.config.ConfigStore
import com.openzeekr.app.config.PassiveEntryMode
import com.openzeekr.app.ui.theme.Brand
import com.openzeekr.app.ble.ProximityController
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Digital-key screen ("Key" tab), cockpit-styled. When provisioned it shows a compact
 * "Key active" card (re-provision / remove); otherwise the provisioning stepper. Below:
 * an at-the-car connect/lock/unlock test, and passive-entry (approach unlock / walk-away).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SetupScreen(
    history: com.openzeekr.app.ble.AutomaticKeyHistory,
    insideExclusion: Boolean,
    provisioning: DkProvisioning,
    ble: DkBleManager,
    config: ConfigStore,
    calib: com.openzeekr.app.ble.CalibrationTestController,
    onOpenLocations: () -> Unit,
    isProvisioned: () -> Boolean,
    dkId: String?,
    onRemoveKey: () -> Unit,
    snackbar: (String) -> Unit,
    proximityState: StateFlow<ProximityController.State>? = null,
) {
    val prov by provisioning.state.collectAsState()
    val bleState by ble.state.collectAsState()
    val bleLiveRssi by ble.liveRssi.collectAsState()
    val cfg by config.config.collectAsState()
    val calibState by calib.state.collectAsState()
    val fallbackProx = remember { MutableStateFlow(ProximityController.State()) }
    val proxState by (proximityState ?: fallbackProx).collectAsState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    // Owner vs shared is known from the vehicle-list (`isOwner`) captured at login — no manual pick.
    val owner = cfg.isOwner
    var confirmRemove by remember { mutableStateOf(false) }
    var showPhoneCalib by remember { mutableStateOf(false) }
    var showCarCalib by remember { mutableStateOf(false) }
    // Force-unlock (volume combo on the lock screen) is only ENABLE-able on a phone with a secure lock:
    // without one, anyone could open the car just by waking a swipe-to-unlock screen.
    val keyguard = remember { context.getSystemService(android.content.Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager }
    val deviceSecure = keyguard?.isDeviceSecure == true
    var confirmForceUnlock by remember { mutableStateOf(false) }

    val ready = isProvisioned() || prov.step == DkProvisioning.Step.DONE
    val sessionReady = bleState == DkBleManager.State.SESSION_READY
    val busy = prov.step == DkProvisioning.Step.CERT || prov.step == DkProvisioning.Step.BIND ||
        prov.step == DkProvisioning.Step.KEY_LIST || prov.step == DkProvisioning.Step.KEY_INFO

    val blePerms = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }
    fun hasBlePerms() = blePerms.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
    // An explicitly opened key session lasts only while this screen is in use.
    var manualKey by remember(ble) { mutableStateOf<AutoCloseable?>(null) }
    fun releaseManualKey() {
        manualKey?.close()
        manualKey = null
    }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    androidx.compose.runtime.DisposableEffect(ble, lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP && !calib.isCalibrating) releaseManualKey()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            if (calib.isCalibrating) calib.cancel()
            releaseManualKey()
        }
    }
    LaunchedEffect(calibState.isCalibrating) {
        if (!calibState.isCalibrating && !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
            releaseManualKey()
        }
    }
    fun openManualKey() {
        if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) return
        if (manualKey == null) manualKey = ble.useManualKey()
        ble.resetHandshakeBackoff()
        ble.connect(null, diagnostic = true)
    }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result.values.all { it }) openManualKey() else snackbar(context.getString(R.string.setup_ble_perm_denied))
    }
    fun connect() { if (hasBlePerms()) openManualKey() else permLauncher.launch(blePerms) }
    fun provision() {
        scope.launch {
            provisioning.provision(owner)
                .onSuccess { snackbar(context.getString(R.string.setup_key_provisioned)) }
                .onFailure { snackbar(context.getString(R.string.setup_provisioning_failed, it.message)) }
        }
    }

    // ---- Worked out once and used by both looks: Classic below, Studio in SetupStudio.kt. ----
    val keyLine = dkId?.takeIf { it.isNotBlank() }
        ?.let { context.getString(R.string.setup_key_offline_dkid, it.takeLast(4).uppercase()) }
        ?: context.getString(R.string.setup_key_offline)
    // A Bluetooth link still has to authenticate the key before it can change settings.
    val connected = sessionReady
    // Keep the foreground proximity radar responsive even when the background proximity loop is
    // idle (STILL, quiet unlocked watch, Car/Manual mode, or exclusion zone). Stops automatically
    // on screen-off, navigation away, disconnect, or active calibration.
    LaunchedEffect(connected, calibState.busy, lifecycle) {
        if (!connected || calibState.busy) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                ble.requestRadarRssi()
                delay(400L)
            }
        }
    }
    val connecting = bleState == DkBleManager.State.CONNECTING || bleState == DkBleManager.State.SCANNING ||
        bleState == DkBleManager.State.CONNECTED
    val (statusText, statusColor) = when {
        connected -> context.getString(R.string.setup_status_connected) to Brand.good
        connecting -> context.getString(R.string.setup_status_connecting) to Brand.accent
        bleState == DkBleManager.State.ERROR -> (ble.lastError?.let { context.getString(R.string.setup_status_error, it) } ?: context.getString(R.string.setup_status_error_generic)) to Brand.crit
        else -> context.getString(R.string.setup_status_not_connected) to Brand.faint
    }
    fun toggleLink() {
        if (connected || connecting) {
            releaseManualKey()
            ble.disconnect()
        } else connect()
    }
    val mode = cfg.passiveEntryMode
    fun openPhoneCalibration() {
        if (sessionReady) {
            showCarCalib = false
            showPhoneCalib = true
        } else {
            connect()
            snackbar(context.getString(R.string.setup_connecting_try_again))
        }
    }
    fun openCarCalibration() {
        if (sessionReady) {
            showPhoneCalib = false
            showCarCalib = true
        } else {
            connect()
            snackbar(context.getString(R.string.setup_connecting_try_again))
        }
    }
    fun replayCarCalibration() {
        if (sessionReady) {
            showPhoneCalib = false
            showCarCalib = true
            calib.replayCalibration()
        } else {
            connect()
            snackbar(context.getString(R.string.setup_connecting_try_again))
        }
    }
    fun resetCalibration() { config.clearProximityCalibration(); snackbar(context.getString(R.string.setup_calib_cleared)) }
    fun setAutoUnlock(on: Boolean) { config.update { it.copy(autoUnlockOnApproach = on) } }
    fun setAutoLock(on: Boolean) { config.update { it.copy(autoLockOnWalkAway = on) } }
    fun setUnlockDistance(key: String) { config.update { it.copy(proximitySensitivity = key) } }
    fun setLockDistance(key: String) { config.update { it.copy(lockSensitivity = key) } }
    val unlockDistanceHint = if (cfg.isProximityCalibrated && cfg.calibDirectThresholds) {
        when (cfg.proximitySensitivity) {
            "veryclose" -> context.getString(R.string.setup_sens_desc_direct_veryclose)
            "far" -> context.getString(R.string.setup_sens_desc_direct_far)
            else -> context.getString(R.string.setup_sens_desc_direct_close)
        }
    } else when (cfg.proximitySensitivity) {
        "veryclose" -> context.getString(R.string.setup_sens_desc_veryclose)
        "far" -> context.getString(R.string.setup_sens_desc_far)
        else -> context.getString(R.string.setup_sens_desc_mid)
    }
    val lockDistanceHint = if (cfg.isProximityCalibrated && cfg.calibDirectThresholds) {
        context.getString(R.string.setup_lock_desc_direct)
    } else {
        context.getString(R.string.setup_lock_sensitivity_hint)
    }
    // Only ON when a secure lock exists; turning it ON routes through the warning dialog first.
    val shortcutOn = cfg.forceUnlockKeyCombo && deviceSecure
    fun setShortcut(on: Boolean) {
        if (on) confirmForceUnlock = true
        else config.update { it.copy(forceUnlockKeyCombo = false) }
    }

    val modeSelector: @Composable () -> Unit = {
        val target = provisioning.passiveKeyTarget()
        PassiveEntryControls(
            mode = mode, target = target, enabled = !calibState.busy && !busy,
            connected = sessionReady, connecting = connecting, onConnect = ::connect,
            currentTarget = provisioning::passiveKeyTarget,
            bluetoothReports = provisioning::bluetoothEntryReports,
            read = provisioning::passiveState, send = calib::sendPassiveSetting,
            onPhoneControl = { on ->
                config.update { it.withPhoneControl(on) }
                releaseManualKey()
            },
            onStartEdit = {
                // Keep an existing automatic connection available only for the foreground setup.
                if (manualKey == null) manualKey = ble.useManualKey()
                config.update { it.withPhoneControl(false) }
            },
            onActivate = { key, check ->
                provisioning.activateCarControl(key, check).also { if (it) releaseManualKey() }
            },
        )
        if (target != null) androidx.compose.runtime.key(target) {
            val events by remember(history, target) { history.forKey(target) }.collectAsState(emptyList())
            if (mode == PassiveEntryMode.PHONE || events.isNotEmpty()) {
                KeyActivityRow(events, paused = mode == PassiveEntryMode.PHONE && insideExclusion)
            }
        }
    }
    var watches by remember(cfg.vin, cfg.userId, dkId, ready) {
        mutableStateOf(emptyList<com.google.android.gms.wearable.Node>())
    }
    val onShareToWatch: (() -> Unit)? = if (!ready || dkId.isNullOrBlank()) null else ({
        com.google.android.gms.wearable.Wearable.getNodeClient(context).connectedNodes
            .addOnSuccessListener { nodes ->
                watches = nodes.filter { it.isNearby }
                if (watches.isEmpty()) snackbar(context.getString(R.string.watch_connect_first))
            }.addOnFailureListener { snackbar(context.getString(R.string.watch_lookup_failed)) }
        Unit
    })
    if (watches.isNotEmpty() && !dkId.isNullOrBlank()) AlertDialog(
        onDismissRequest = { watches = emptyList() },
        title = { Text(stringResource(R.string.watch_copy_title)) },
        text = {
            Column {
                Text(stringResource(R.string.watch_copy_explanation))
                watches.forEach { node ->
                    TextButton(onClick = {
                        watches = emptyList()
                        com.openzeekr.app.wear.PhoneKeyPush.sendToWatch(context, node.id, cfg.vin, dkId) {
                            snackbar(context.getString(if (it) R.string.watch_sent else R.string.watch_send_failed))
                        }
                    }) { Text(stringResource(R.string.watch_send_to, node.displayName, node.id.takeLast(4))) }
                }
            }
        },
        confirmButton = { TextButton(onClick = { watches = emptyList() }) { Text(stringResource(R.string.setup_cancel)) } },
    )

    val currentKeyTarget = provisioning.passiveKeyTarget()
    val hasCarCalibTable = calibState.hasTableFor(currentKeyTarget)
    val radarRssi = if (connected) (bleLiveRssi ?: proxState.smoothedRssi ?: proxState.rawRssi) else null
    val radarDistanceM = radarRssi?.let(ProximityController::rssiToDistance) ?: if (connected) proxState.distanceM else null
    val radarZone = when {
        !connected -> ProximityController.Zone.UNKNOWN
        radarDistanceM != null -> if (radarDistanceM <= 6.0) ProximityController.Zone.NEAR else ProximityController.Zone.FAR
        else -> proxState.zone
    }
    if (Brand.isStudio) {
        StudioKeyPage(
            StudioKeyState(
                ready = ready, busy = busy, owner = owner, step = prov.step, provMessage = prov.message, keyLine = keyLine,
                link = when {
                    connected -> StudioKeyLink.CONNECTED
                    connecting -> StudioKeyLink.CONNECTING
                    bleState == DkBleManager.State.ERROR -> StudioKeyLink.ERROR
                    else -> StudioKeyLink.OFF
                },
                linkText = statusText,
                calibrated = cfg.isProximityCalibrated, calibNear = cfg.calibNearRssi, calibFar = cfg.calibFarRssi,
                mode = mode, autoUnlock = cfg.autoUnlockOnApproach, autoLock = cfg.autoLockOnWalkAway,
                unlockDistance = cfg.proximitySensitivity, unlockDistanceHint = unlockDistanceHint,
                lockDistance = cfg.lockSensitivity,
                deviceSecure = deviceSecure, shortcutOn = shortcutOn,
                liveRssi = radarRssi,
                liveDistanceM = radarDistanceM,
                liveZone = radarZone,
                unlockThresholdDbm = cfg.sensitivityUnlockRssi,
                lockThresholdDbm = cfg.sensitivityLockRssi,
                insideExclusion = insideExclusion,
                calibDirect = cfg.calibDirectThresholds,
                hasCarCalibTable = hasCarCalibTable,
                lockDistanceHint = lockDistanceHint,
            ),
            StudioKeyActions(
                onShareToWatch = onShareToWatch,
                onProvision = { provision() },
                onRemove = { confirmRemove = true },
                onToggleLink = { toggleLink() },
                onCalibrate = { openPhoneCalibration() },
                onResetCalibration = { resetCalibration() },
                onCalibrateCar = { openCarCalibration() },
                onReplayCarCalib = { replayCarCalibration() },
                onAutoUnlock = { setAutoUnlock(it) },
                onAutoLock = { setAutoLock(it) },
                onUnlockDistance = { setUnlockDistance(it) },
                onLockDistance = { setLockDistance(it) },
                onShortcut = { setShortcut(it) },
                onNudgeUnlock = { config.nudgeUnlockRssi(it) },
                onNudgeLock = { config.nudgeLockRssi(it) },
            ),
            zones = { SavedLocationsLink(cfg.savedLocations.size, onOpenLocations) },
            modeSelector = modeSelector,
        )
    } else Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        SectionHeader(stringResource(R.string.setup_digital_key))

        // Adaptive card: compact "Key active" when provisioned, else the provisioning stepper.
        CockpitCard {
            if (ready && !busy) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.size(44.dp).clip(RoundedCornerShape(13.dp)).background(Brand.good.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.VpnKey, null, tint = Brand.good, modifier = Modifier.size(23.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.setup_key_active), fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        Text(keyLine, color = Brand.muted, fontSize = 12.sp)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    GhostButton(stringResource(R.string.setup_reprovision), Modifier.weight(1f), tint = Brand.muted) { provision() }
                    GhostButton(stringResource(R.string.setup_remove_key_btn), Modifier.weight(1f), tint = Brand.crit) { confirmRemove = true }
                }
                onShareToWatch?.let { share ->
                    GhostButton(stringResource(com.openzeekr.core.R.string.share_watch_key), Modifier.fillMaxWidth()) { share() }
                }
            } else {
                SectionHeader(stringResource(R.string.setup_provision_phone))
                StepRow(stringResource(R.string.setup_step_enrol_cert), prov.step, DkProvisioning.Step.CERT)
                StepRow(stringResource(R.string.setup_step_bind), prov.step, DkProvisioning.Step.BIND)
                StepRow(stringResource(R.string.setup_step_key_list), prov.step, DkProvisioning.Step.KEY_LIST)
                StepRow(stringResource(R.string.setup_step_key_info), prov.step, DkProvisioning.Step.KEY_INFO)
                prov.message?.let { Text(it, color = Brand.muted, fontSize = 12.sp) }
                Text(
                    if (owner) stringResource(R.string.setup_owner_note)
                    else stringResource(R.string.setup_shared_note),
                    color = Brand.muted, fontSize = 12.sp,
                )
                PrimaryButton(if (busy) stringResource(R.string.setup_provisioning) else stringResource(R.string.setup_setup_key_btn), Modifier.fillMaxWidth(), enabled = !busy) { provision() }
            }
        }

        // At the car — a small connect/disconnect control. Lock/unlock lives on the Vehicle
        // tab (the key just needs to be connected); no big buttons here.
        if (ready) CockpitCard {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.size(9.dp).clip(CircleShape).background(statusColor))
                    Column {
                        Text(stringResource(R.string.setup_at_the_car), fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        Text(statusText, color = statusColor, fontSize = 12.sp)
                    }
                }
                Box(
                    Modifier.size(44.dp).clip(CircleShape)
                        .background(if (connected) Brand.good.copy(alpha = 0.16f) else Brand.accent.copy(alpha = 0.16f))
                        .border(1.dp, if (connected) Brand.good.copy(alpha = 0.5f) else Brand.accent.copy(alpha = 0.5f), CircleShape)
                        .clickable { toggleLink() },
                    contentAlignment = Alignment.Center,
                ) {
                    if (connecting) CircularProgressIndicator(Modifier.size(18.dp), color = Brand.accent, strokeWidth = 2.dp)
                    else Icon(
                        if (connected) Icons.Filled.BluetoothConnected else Icons.Filled.Bluetooth,
                        if (connected) stringResource(R.string.setup_cd_disconnect) else stringResource(R.string.setup_cd_connect),
                        tint = if (connected) Brand.good else Brand.accent, modifier = Modifier.size(22.dp),
                    )
                }
            }

        }

        SectionHeader(stringResource(R.string.setup_passive_entry))
        CockpitCard { modeSelector() }
        if (mode == PassiveEntryMode.PHONE) CockpitCard {
            if (cfg.isProximityCalibrated) {
                Text(
                    stringResource(R.string.setup_phone_calib_calibrated, cfg.sensitivityUnlockRssi, cfg.sensitivityLockRssi),
                    color = Brand.good, fontSize = 11.5.sp, fontWeight = FontWeight.Medium,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SelectChip(stringResource(R.string.setup_recalibrate), selected = false) { openPhoneCalibration() }
                    SelectChip(stringResource(R.string.setup_reset), selected = false) { resetCalibration() }
                }
            } else {
                Text(stringResource(R.string.setup_calibration_recommended), color = Brand.faint, fontSize = 11.5.sp)
                PrimaryButton(stringResource(R.string.setup_phone_calib_btn), Modifier.fillMaxWidth()) { openPhoneCalibration() }
            }

            PassiveToggle(
                stringResource(R.string.setup_toggle_approach_title), stringResource(R.string.setup_toggle_approach_sub),
                checked = cfg.autoUnlockOnApproach, enabled = true,
            ) { on -> setAutoUnlock(on) }
            Text("${stringResource(R.string.setup_phone_calib_unlock_stat)}: ${cfg.sensitivityUnlockRssi} dBm", color = Brand.muted, fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SelectChip(stringResource(R.string.setup_distance_closer), selected = false) { config.nudgeUnlockRssi(+1) }
                SelectChip(stringResource(R.string.setup_distance_further), selected = false) { config.nudgeUnlockRssi(-1) }
            }
            Text(stringResource(R.string.setup_distance_unlock_hint), color = Brand.faint, fontSize = 11.5.sp)

            PassiveToggle(
                stringResource(R.string.setup_toggle_walkaway_title), stringResource(R.string.setup_toggle_walkaway_sub),
                checked = cfg.autoLockOnWalkAway, enabled = true,
            ) { on -> setAutoLock(on) }
            Text("${stringResource(R.string.setup_phone_calib_lock_stat)}: ${cfg.sensitivityLockRssi} dBm", color = Brand.muted, fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SelectChip(stringResource(R.string.setup_distance_closer), selected = false) { config.nudgeLockRssi(+1) }
                SelectChip(stringResource(R.string.setup_distance_further), selected = false) { config.nudgeLockRssi(-1) }
            }
            Text(stringResource(R.string.setup_distance_lock_hint), color = Brand.faint, fontSize = 11.5.sp)

            Text(
                stringResource(R.string.setup_proximity_footnote),
                color = Brand.faint, fontSize = 11.sp,
            )
        } else if (mode == PassiveEntryMode.CAR) CockpitCard {
            Text(stringResource(R.string.setup_car_calib_title), fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            Text(stringResource(R.string.setup_car_calib_card_hint), color = Brand.faint, fontSize = 11.5.sp)
            PrimaryButton(stringResource(R.string.setup_car_calib_btn), Modifier.fillMaxWidth()) { openCarCalibration() }
            if (hasCarCalibTable) {
                GhostButton(stringResource(R.string.setup_car_calib_replay), Modifier.fillMaxWidth(), tint = Brand.accent) {
                    replayCarCalibration()
                }
            }
        }

        CockpitCard { SavedLocationsLink(cfg.savedLocations.size, onOpenLocations) }

        // --- Force unlock: volume-button combo on the lock screen ---
        SectionHeader(stringResource(R.string.setup_force_unlock))
        CockpitCard {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(38.dp).clip(RoundedCornerShape(11.dp)).background(Brand.surface2), contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.VpnKey, null, tint = Brand.accent, modifier = Modifier.size(20.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.setup_force_title), fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    Text(stringResource(R.string.setup_force_subtitle), color = Brand.muted, fontSize = 12.sp)
                }
                Switch(
                    // Only ON when a secure lock exists; turning it ON routes through the warning dialog first.
                    checked = shortcutOn,
                    enabled = deviceSecure,
                    onCheckedChange = { on -> setShortcut(on) },
                    colors = brandSwitchColors(Brand.accent),
                )
            }
            if (!deviceSecure) {
                Text(stringResource(R.string.setup_force_needs_secure),
                    color = Brand.faint, fontSize = 11.5.sp)
            } else {
                Text(stringResource(R.string.setup_force_explain), color = Brand.faint, fontSize = 11.5.sp)
            }
        }
        Spacer(Modifier.height(16.dp))
    }

    if (showPhoneCalib) PhoneCalibrationSheet(calib) { showPhoneCalib = false }
    if (showCarCalib) CarCalibrationSheet(calib, hasCarCalibTable) { showCarCalib = false }

    if (confirmForceUnlock) AlertDialog(
        containerColor = Brand.surface,
        shape = androidx.compose.material3.MaterialTheme.shapes.small,
        onDismissRequest = { confirmForceUnlock = false },
        title = { Text(stringResource(R.string.setup_force_dialog_title)) },
        text = {
            Text(
                stringResource(R.string.setup_force_dialog_body),
            )
        },
        confirmButton = {
            TextButton(onClick = {
                config.update { it.copy(forceUnlockKeyCombo = true) }
                confirmForceUnlock = false
                val canShow = android.os.Build.VERSION.SDK_INT < 34 ||
                    context.getSystemService(android.app.NotificationManager::class.java)?.canUseFullScreenIntent() == true
                snackbar(if (canShow) context.getString(R.string.setup_force_enabled_snack)
                    else context.getString(R.string.setup_fullscreen_off))
            }) { Text(stringResource(R.string.setup_enable), color = Brand.crit) }
        },
        dismissButton = { TextButton(onClick = { confirmForceUnlock = false }) { Text(stringResource(R.string.setup_cancel)) } },
    )

    if (confirmRemove) AlertDialog(
        containerColor = Brand.surface,
        shape = androidx.compose.material3.MaterialTheme.shapes.small,
        onDismissRequest = { confirmRemove = false },
        title = { Text(stringResource(R.string.setup_remove_dialog_title)) },
        text = { Text(stringResource(R.string.setup_remove_dialog_body)) },
        confirmButton = {
            TextButton(onClick = { onRemoveKey(); confirmRemove = false }) {
                Text(stringResource(R.string.setup_remove), color = Brand.crit)
            }
        },
        dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text(stringResource(R.string.setup_cancel)) } },
    )
}

/**
 * 2-step Phone-control distance calibration sheet (unlock spot, then lock spot, with live RSSI
 * and a short pocket countdown). Separate from Zeekr's 4-step car table calibration below.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PhoneCalibrationSheet(
    calib: com.openzeekr.app.ble.CalibrationTestController,
    onClose: () -> Unit,
) {
    val cs by calib.state.collectAsState()
    val active = cs.mode == CalibrationTestController.Mode.PHONE
    val view = if (active) cs else CalibrationTestController.State(hasTable = cs.hasTable)
    val onStep: () -> Unit = { calib.advanceStep() }
    val onStart: () -> Unit = { calib.runPhoneCalibration() }
    val onLeave: () -> Unit = { if (view.busy) calib.cancel() else onClose() }
    val onDismiss: () -> Unit = {
        if (view.busy) calib.cancel()
        onClose()
    }
    if (Brand.isStudio) {
        StudioPhoneCalibrationSheet(cs, onStep = onStep, onStart = onStart, onLeave = onLeave, onDismiss = onDismiss)
        return
    }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(stringResource(R.string.setup_phone_calib_title), fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Text(stringResource(R.string.setup_phone_calib_desc), color = Brand.muted, fontSize = 12.5.sp)
            view.liveRssi?.takeIf { view.busy }?.let { rssi ->
                Text(
                    "${stringResource(R.string.setup_phone_calib_live)}: $rssi dBm",
                    color = Brand.accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                )
            }
            if (view.message.isNotBlank()) {
                Text(
                    view.message,
                    color = if (view.phase == CalibrationTestController.Phase.ERROR) Brand.crit
                    else if (view.phase == CalibrationTestController.Phase.DONE) Brand.good
                    else Brand.accent,
                    fontSize = 13.sp, fontWeight = FontWeight.Medium,
                )
            }
            if (view.step in 1..view.totalSteps) {
                when {
                    view.preparing -> PrimaryButton(stringResource(R.string.setup_phone_calib_preparing, view.secondsLeft), Modifier.fillMaxWidth(), enabled = false) {}
                    view.measuring -> PrimaryButton(stringResource(R.string.setup_calib_measuring, view.secondsLeft), Modifier.fillMaxWidth(), enabled = false) {}
                    else -> PrimaryButton(stringResource(R.string.setup_calib_in_position), Modifier.fillMaxWidth(), onClick = onStep)
                }
            }
            val done = view.phase == CalibrationTestController.Phase.DONE
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PrimaryButton(
                    if (view.busy) stringResource(R.string.setup_calib_running) else if (done) stringResource(R.string.setup_calib_again) else stringResource(R.string.setup_calib_start),
                    Modifier.weight(1f), enabled = !cs.busy, onClick = onStart,
                )
                GhostButton(if (view.busy) stringResource(R.string.setup_cancel) else stringResource(R.string.setup_close), Modifier.weight(1f), tint = Brand.muted, onClick = onLeave)
            }
            Text(stringResource(R.string.setup_phone_calib_footnote), color = Brand.faint, fontSize = 11.sp)
        }
    }
}

/**
 * 4-position [CalibrationTestController.runCalibration] flow for Zeekr's car-side multi-antenna
 * table (0x0190–0x0194). Separate from Phone-control thresholds.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CarCalibrationSheet(
    calib: com.openzeekr.app.ble.CalibrationTestController,
    hasTableForCar: Boolean,
    onClose: () -> Unit,
) {
    val cs by calib.state.collectAsState()
    val active = cs.mode == CalibrationTestController.Mode.CAR
    val view = if (active) cs else CalibrationTestController.State(hasTable = cs.hasTable, tableTargetKey = cs.tableTargetKey)
    val onStep: () -> Unit = { calib.advanceStep() }
    val onStart: () -> Unit = { calib.runCalibration() }
    val onReplay: () -> Unit = { calib.replayCalibration() }
    // Stops a running walk; otherwise closes the sheet.
    val onLeave: () -> Unit = { if (view.busy) calib.cancel() else onClose() }
    val onDismiss: () -> Unit = {
        if (view.busy) calib.cancel()
        onClose()
    }
    if (Brand.isStudio) {
        StudioCalibrationSheet(cs, hasTableForCar = hasTableForCar, onStep = onStep, onStart = onStart, onReplay = onReplay, onLeave = onLeave, onDismiss = onDismiss)
        return
    }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(stringResource(R.string.setup_car_calib_title), fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Text(stringResource(R.string.setup_car_calib_desc),
                color = Brand.muted, fontSize = 12.5.sp)

            if (view.message.isNotBlank()) {
                Text(view.message,
                    color = if (view.phase == com.openzeekr.app.ble.CalibrationTestController.Phase.ERROR) Brand.crit else Brand.accent,
                    fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
            if (view.step in 1..view.totalSteps) {
                if (view.measuring) {
                    PrimaryButton(stringResource(R.string.setup_calib_measuring, view.secondsLeft), Modifier.fillMaxWidth(), enabled = false) {}
                } else {
                    PrimaryButton(stringResource(R.string.setup_calib_in_position), Modifier.fillMaxWidth(), onClick = onStep)
                }
            }

            val done = view.phase == com.openzeekr.app.ble.CalibrationTestController.Phase.DONE
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PrimaryButton(
                    if (view.busy) stringResource(R.string.setup_calib_running) else if (done) stringResource(R.string.setup_calib_again) else stringResource(R.string.setup_calib_start),
                    Modifier.weight(1f), enabled = !cs.busy, onClick = onStart,
                )
                GhostButton(if (view.busy) stringResource(R.string.setup_cancel) else stringResource(R.string.setup_close), Modifier.weight(1f), tint = Brand.muted, onClick = onLeave)
            }
            if (hasTableForCar && !cs.busy) {
                GhostButton(stringResource(R.string.setup_car_calib_replay), Modifier.fillMaxWidth(), tint = Brand.accent, onClick = onReplay)
            }
            Text(stringResource(R.string.setup_calib_walk_footnote),
                color = Brand.faint, fontSize = 11.sp)
        }
    }
}

/** Opening setup only reads the key flags. The selected segment always means the active mode. */
@Composable
internal fun PassiveEntryControls(
    mode: PassiveEntryMode,
    target: PassiveKeyTarget?,
    enabled: Boolean,
    connected: Boolean,
    connecting: Boolean,
    onConnect: () -> Unit,
    currentTarget: () -> PassiveKeyTarget?,
    read: suspend (PassiveKeyTarget) -> PassiveSettings,
    send: suspend (PassiveKeyTarget, PassiveSetting, Boolean) -> Boolean,
    onPhoneControl: (Boolean) -> Unit,
    onStartEdit: () -> Unit,
    onActivate: (PassiveKeyTarget, CarControlCheck) -> Boolean,
    bluetoothReports: (PassiveKeyTarget) -> StateFlow<BluetoothEntryReport?>?,
) {
    var setup by remember(target) { mutableStateOf(false) }
    var confirmPhone by remember(target) { mutableStateOf(false) }
    var showCompare by remember { mutableStateOf(false) }
    val labels = listOf(R.string.setup_mode_phone, R.string.setup_mode_car, R.string.setup_mode_manual)
    StudioSegmented(labels.map { stringResource(it) }, mode.ordinal, enabled = enabled) { index ->
        when (PassiveEntryMode.entries[index]) {
            PassiveEntryMode.PHONE -> when (mode) {
                PassiveEntryMode.CAR -> confirmPhone = true
                PassiveEntryMode.MANUAL -> onPhoneControl(true)
                PassiveEntryMode.PHONE -> Unit
            }
            PassiveEntryMode.CAR -> setup = true
            PassiveEntryMode.MANUAL -> if (mode != PassiveEntryMode.MANUAL) onPhoneControl(false)
        }
    }
    val hint = when (mode) {
        PassiveEntryMode.PHONE -> R.string.setup_mode_phone_hint
        PassiveEntryMode.CAR -> R.string.setup_mode_car_hint
        PassiveEntryMode.MANUAL -> R.string.setup_mode_manual_hint
    }
    Text(stringResource(hint), color = Brand.muted, fontSize = 13.sp)
    PassiveModeComparison(expanded = showCompare, onToggle = { showCompare = !showCompare })
    if (mode == PassiveEntryMode.CAR) {
        StudioButton(stringResource(R.string.setup_mode_review), Modifier.fillMaxWidth(), StudioButtonStyle.Outline,
            enabled = enabled) { setup = true }
    }
    if (confirmPhone) {
        StudioSheet({ confirmPhone = false }, stringResource(R.string.setup_mode_return),
            stringResource(R.string.setup_mode_return_hint)) {
            StudioButton(stringResource(R.string.setup_mode_review), Modifier.fillMaxWidth()) {
                confirmPhone = false
                setup = true
            }
            StudioButton(stringResource(R.string.setup_mode_use_phone), Modifier.fillMaxWidth(), StudioButtonStyle.Outline) {
                confirmPhone = false
                onPhoneControl(true)
            }
        }
    }
    if (setup) {
        StudioSheet({ setup = false }, stringResource(R.string.setup_mode_experiment),
            stringResource(if (mode == PassiveEntryMode.MANUAL) R.string.setup_mode_manual_setup
                else R.string.setup_mode_edit_warning)) {
            StudioNote(stringResource(R.string.setup_mode_car_tradeoffs), color = Brand.muted)
            val reports = if (target != null && connected) bluetoothReports(target) else null
            val report = key(target, reports) { reports?.collectAsState()?.value }
            if (target != null) {
                BluetoothEntryPanel(report, reports != null)
                StudioGroupLabel(stringResource(R.string.setup_key_settings))
            }
            CarSidePassiveEntry(
                target, enabled, reports != null, connecting, onConnect, currentTarget, read,
                send = { key, setting, desired ->
                    // Pause before the write, including when a lost receipt leaves the outcome unknown.
                    if (mode != PassiveEntryMode.MANUAL) onStartEdit()
                    send(key, setting, desired)
                },
                bluetoothReport = report,
                activate = if (mode == PassiveEntryMode.CAR) null else { key, cloud ->
                    reports != null && onActivate(key, CarControlCheck(reports, cloud)).also { if (it) setup = false }
                },
            )
            StudioButton(stringResource(R.string.setup_mode_close), Modifier.fillMaxWidth(), StudioButtonStyle.Outline) {
                setup = false
            }
        }
    }
}

@Composable
private fun PassiveModeComparison(expanded: Boolean, onToggle: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable(onClick = onToggle)
                .heightIn(min = 38.dp)
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                stringResource(R.string.setup_mode_compare_toggle),
                color = Brand.accent,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Icon(
                if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                contentDescription = null,
                tint = Brand.accent,
                modifier = Modifier.size(18.dp),
            )
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Column(
                Modifier.fillMaxWidth()
                    .clip(shape)
                    .background(Brand.surface2)
                    .border(1.dp, Brand.line.copy(alpha = 0.6f), shape)
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                PassiveModeComparisonBlock(
                    title = stringResource(R.string.setup_mode_compare_phone_title),
                    pros = listOf(
                        stringResource(R.string.setup_mode_compare_phone_pro_1),
                        stringResource(R.string.setup_mode_compare_phone_pro_2),
                        stringResource(R.string.setup_mode_compare_phone_pro_3),
                    ),
                    cons = listOf(
                        stringResource(R.string.setup_mode_compare_phone_con_1),
                    ),
                )
                StudioDivider()
                PassiveModeComparisonBlock(
                    title = stringResource(R.string.setup_mode_compare_car_title),
                    pros = listOf(
                        stringResource(R.string.setup_mode_compare_car_pro_1),
                        stringResource(R.string.setup_mode_compare_car_pro_2),
                    ),
                    cons = listOf(
                        stringResource(R.string.setup_mode_compare_car_con_1),
                        stringResource(R.string.setup_mode_compare_car_con_2),
                    ),
                )
                StudioDivider()
                Text(
                    stringResource(R.string.setup_mode_compare_zones_note),
                    color = Brand.muted,
                    fontSize = 12.sp,
                )
            }
        }
    }
}

@Composable
private fun PassiveModeComparisonBlock(title: String, pros: List<String>, cons: List<String>) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, color = Brand.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        pros.forEach { item ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Top) {
                Text("+", color = Brand.good, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                Text(item, color = Brand.muted, fontSize = 12.sp, modifier = Modifier.weight(1f))
            }
        }
        cons.forEach { item ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Top) {
                Text("−", color = Brand.energy, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                Text(item, color = Brand.muted, fontSize = 12.sp, modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun BluetoothEntryPanel(report: BluetoothEntryReport?, connected: Boolean) {
    StudioCard(spacing = 8.dp) {
        val time = report?.let {
            android.text.format.DateFormat.format("HH:mm:ss", it.receivedAtMs)
        }
        StudioCardTitle(stringResource(R.string.setup_ble_report),
            hint = if (time != null) stringResource(R.string.setup_ble_received, time)
            else stringResource(if (connected) R.string.setup_ble_waiting else R.string.setup_ble_disconnected))
        if (report != null) {
            // Switches are settings. A physical lock reading expires much sooner.
            val lock = report.lock
            var locked by remember(lock) { mutableStateOf(lock?.takeIf { it.freshAt(System.currentTimeMillis()) }?.locked) }
            LaunchedEffect(lock) {
                if (lock == null || locked == null) return@LaunchedEffect
                delay(lock.reportedAtMs + BluetoothLockReading.MAX_AGE_MS + 1L - System.currentTimeMillis())
                locked = null
            }
            StudioRow(stringResource(R.string.vehicle_stat_central_lock)) {
                Text(stringResource(when (locked) {
                    true -> R.string.vehicle_status_locked
                    false -> R.string.vehicle_status_unlocked
                    null -> R.string.vehicle_status_unknown
                }), color = if (locked == null) Brand.muted else Brand.text, fontWeight = FontWeight.SemiBold)
            }
            BluetoothEntryRow(stringResource(R.string.setup_ble_approach), report.approachSwitch,
                report.automaticUnlock, report.approachActive)
            BluetoothEntryRow(stringResource(R.string.setup_ble_walkaway), report.walkAwaySwitch,
                report.automaticLock, report.walkAwayActive)
        }
    }
}

@Composable
private fun BluetoothEntryRow(label: String, switch: Boolean, automatic: Boolean, active: Boolean) {
    val on = stringResource(R.string.vehicle_state_on)
    val off = stringResource(R.string.sec_off)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f)) {
            Text(label, color = Brand.text, fontWeight = FontWeight.Medium)
            Text(stringResource(R.string.setup_ble_flags, if (switch) on else off, if (automatic) on else off),
                fontSize = 13.sp, color = Brand.muted)
        }
        Text(if (active) on else off, color = if (active) Brand.accent else Brand.muted,
            fontWeight = FontWeight.SemiBold)
    }
}

// The editable switch and the combined passive-entry status can differ.
private fun BluetoothEntryReport.switchFor(setting: PassiveSetting) = when (setting) {
    PassiveSetting.APPROACH -> approachSwitch
    PassiveSetting.WALK_AWAY -> walkAwaySwitch
}

@Composable
internal fun CarSidePassiveEntry(
    target: PassiveKeyTarget?,
    enabled: Boolean,
    connected: Boolean,
    connecting: Boolean,
    onConnect: () -> Unit,
    currentTarget: () -> PassiveKeyTarget?,
    read: suspend (PassiveKeyTarget) -> PassiveSettings,
    send: suspend (PassiveKeyTarget, PassiveSetting, Boolean) -> Boolean,
    activate: ((PassiveKeyTarget, PassiveSettings?) -> Boolean)? = null,
    bluetoothReport: BluetoothEntryReport? = null,
) {
    key(target) {
        var reading by remember { mutableStateOf(PassiveSettings()) }
        // Each row can show its own source, but activation needs a complete report.
        val editedAt = remember { mutableStateMapOf<PassiveSetting, Long>() }
        fun bluetoothSwitch(setting: PassiveSetting) = bluetoothReport
            ?.takeIf { connected && it.receivedAtMs > (editedAt[setting] ?: Long.MIN_VALUE) }
            ?.switchFor(setting)
        var refreshing by remember { mutableStateOf(target != null) }
        var pending by remember { mutableStateOf<Pair<PassiveSetting, Boolean>?>(null) }
        var awaitingReading by remember { mutableStateOf<Pair<PassiveSetting, Boolean>?>(null) }
        var message by remember { mutableStateOf<Int?>(null) }
        val scope = rememberCoroutineScope()
        suspend fun refresh(confirm: Boolean = false) {
            if (target == null || pending != null) return
            refreshing = true
            message = null
            try {
                val report = withTimeoutOrNull(8_000L) { read(target) }
                if (currentTarget() != target) return
                reading = report ?: PassiveSettings()
                message = when {
                    report == null -> R.string.setup_carside_timeout
                    !confirm -> null
                    !report.bothEnabled -> R.string.setup_mode_not_ready
                    activate?.invoke(target, report) != true -> R.string.setup_mode_key_changed
                    else -> null
                }
            } finally {
                refreshing = false
            }
        }
        LaunchedEffect(target) { refresh() }

        val latestReport by rememberUpdatedState(bluetoothReport)
        val idle = enabled && !refreshing && pending == null
        val latest = bluetoothReport?.takeIf { report ->
            connected && editedAt.values.all { report.receivedAtMs > it }
        }
        // Expire the button once while this sheet is open. Never poll the car.
        var checkedAt by remember(latest) { mutableStateOf(System.currentTimeMillis()) }
        LaunchedEffect(latest) {
            if (latest == null) return@LaunchedEffect
            delay(latest.validForMs(System.currentTimeMillis()))
            checkedAt = System.currentTimeMillis()
        }
        val readiness = reading.carControlStatus(latest, checkedAt)
        val controls: @Composable () -> Unit = {
            if (target == null) {
                Text(stringResource(R.string.setup_carside_key_needed), color = Brand.muted)
            } else {
                for (setting in PassiveSetting.entries) {
                    val canChange = idle && connected
                    CarSideSettingRow(
                        setting, reading[setting], bluetoothSwitch(setting), canChange, refreshing,
                        pending?.takeIf { it.first == setting }?.second,
                    ) { desired ->
                        if (!canChange || refreshing || pending != null || target != currentTarget()) return@CarSideSettingRow
                        pending = setting to desired
                        awaitingReading = null
                        message = null
                        scope.launch {
                            try {
                                val startedAt = System.currentTimeMillis()
                                var lastCloud = PassiveSettings()
                                val change = changePassiveSetting(setting, desired,
                                    stillSelected = { target == currentTarget() },
                                    send = { send(target, setting, desired) },
                                    read = {
                                        val cloud = read(target)
                                        lastCloud = cloud
                                        val freshBle = latestReport?.takeIf { it.receivedAtMs > startedAt }
                                        if (cloud[setting] != null || freshBle == null) cloud
                                        else when (setting) {
                                            PassiveSetting.APPROACH -> cloud.copy(approach = freshBle.approachSwitch)
                                            PassiveSetting.WALK_AWAY -> cloud.copy(walkAway = freshBle.walkAwaySwitch)
                                        }
                                    })
                                if (target != currentTarget()) return@launch
                                if (change.result != PassiveChangeResult.SEND_FAILED) editedAt[setting] = startedAt
                                reading = PassiveChange(change.result, lastCloud).updated(reading, setting)
                                when (change.result) {
                                    PassiveChangeResult.CONFIRMED -> Unit
                                    PassiveChangeResult.UNCONFIRMED -> awaitingReading = setting to desired
                                    PassiveChangeResult.SEND_FAILED -> message = R.string.setup_carside_send_failed
                                }
                            } finally {
                                pending = null
                            }
                        }
                    }
                }
                val changeHint = awaitingReading?.let { (setting, desired) ->
                    val current = reading[setting] ?: bluetoothSwitch(setting)
                    when (current) {
                        desired -> {
                            // A later disconnect must not bring back a resolved warning.
                            LaunchedEffect(setting, desired) { awaitingReading = null }
                            null
                        }
                        null -> R.string.setup_carside_no_confirmation
                        else -> R.string.setup_carside_mismatch
                    }
                }
                val activationHint = if (activate == null || !connected || !idle) null else when (readiness) {
                    CarControlStatus.CONFLICT -> R.string.setup_mode_conflict
                    CarControlStatus.EXPIRED -> R.string.setup_mode_expired
                    CarControlStatus.UNKNOWN -> R.string.setup_mode_unknown
                    CarControlStatus.OFF -> R.string.setup_mode_not_ready
                    else -> null
                }
                val error = message?.takeUnless {
                    readiness == CarControlStatus.BLUETOOTH &&
                        (it == R.string.setup_carside_timeout || it == R.string.setup_mode_not_ready)
                }
                (error ?: changeHint ?: activationHint)?.let { Text(stringResource(it), color = Brand.muted) }
                if (!connected && pending == null) {
                    Text(stringResource(R.string.setup_carside_connect), color = Brand.muted, fontSize = 13.sp)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (!connected && pending == null) {
                        StudioButton(
                            stringResource(if (connecting) R.string.setup_status_connecting else R.string.setup_cd_connect),
                            Modifier.weight(1f), enabled = enabled && !connecting, onClick = onConnect,
                        )
                    }
                    StudioButton(
                        stringResource(if (refreshing) R.string.setup_carside_checking else R.string.setup_carside_refresh),
                        Modifier.weight(1f), StudioButtonStyle.Outline, enabled = idle || refreshing, busy = refreshing,
                    ) { if (!refreshing && pending == null) scope.launch { refresh() } }
                }
            }
        }
        if (Brand.isStudio) {
            StudioCarSideCard(controls)
        } else {
            controls()
            Text(stringResource(R.string.setup_carside_zone_warning), color = Brand.muted, fontSize = 12.sp)
        }
        if (activate != null && target != null) {
            val ready = readiness == CarControlStatus.BLUETOOTH || readiness == CarControlStatus.CLOUD
            StudioButton(stringResource(R.string.setup_mode_activate), Modifier.fillMaxWidth(),
                enabled = idle && connected && ready) {
                if (idle && connected && pending == null && !refreshing && target == currentTarget()) {
                    when (readiness) {
                        CarControlStatus.BLUETOOTH -> {
                            // The session will be checked again before the mode can change.
                            if (!activate(target, null)) message = R.string.setup_mode_key_changed
                        }
                        CarControlStatus.CLOUD -> scope.launch { refresh(confirm = true) }
                        else -> Unit
                    }
                }
            }
        }
    }
}

@Composable
private fun CarSideSettingRow(
    setting: PassiveSetting, value: Boolean?, bluetoothSwitch: Boolean?, enabled: Boolean, refreshing: Boolean,
    requested: Boolean?, onChange: (Boolean) -> Unit,
) {
    val label = stringResource(if (setting == PassiveSetting.APPROACH) R.string.setup_carside_approach_title
        else R.string.setup_carside_walkaway_title)
    val status = when {
        requested == true -> stringResource(R.string.setup_carside_turning_on)
        requested == false -> stringResource(R.string.setup_carside_turning_off)
        value != null -> stringResource(R.string.setup_carside_cloud_value,
            stringResource(if (value) R.string.vehicle_state_on else R.string.sec_off))
        bluetoothSwitch != null -> stringResource(R.string.setup_carside_bluetooth_value,
            stringResource(if (bluetoothSwitch) R.string.vehicle_state_on else R.string.sec_off))
        refreshing -> stringResource(R.string.setup_carside_checking)
        else -> stringResource(R.string.setup_carside_unconfirmed)
    }
    val toggle = if (value == null || requested != null) Modifier else Modifier.toggleable(
        value, enabled = enabled, role = androidx.compose.ui.semantics.Role.Switch, onValueChange = onChange)
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).then(toggle), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, fontWeight = FontWeight.SemiBold)
            Text(status, color = Brand.muted, fontSize = 13.sp)
        }
        if (requested != null) {
            CircularProgressIndicator(Modifier.size(22.dp), color = Brand.accent, strokeWidth = 2.dp)
        } else if (value != null) {
            Switch(checked = value, onCheckedChange = null, enabled = enabled, colors = brandSwitchColors())
        } else if (enabled) {
            // A missing reading has no safe toggle direction. Ask for an explicit choice.
            var choosing by remember { mutableStateOf(false) }
            val action = stringResource(R.string.setup_carside_choose)
            TextButton(onClick = { choosing = true }, modifier = Modifier.semantics {
                contentDescription = "$label, $action"
            }) { Text(action) }
            if (choosing) {
                StudioSheet({ choosing = false }, label, stringResource(R.string.setup_carside_unknown_hint)) {
                    for (desired in listOf(false, true)) {
                        val text = stringResource(if (desired) R.string.setup_carside_turn_on else R.string.setup_carside_turn_off)
                        StudioButton(text, Modifier.fillMaxWidth(), StudioButtonStyle.Tonal) {
                            choosing = false
                            onChange(desired)
                        }
                    }
                    StudioButton(stringResource(R.string.setup_cancel), Modifier.fillMaxWidth(), StudioButtonStyle.Outline) {
                        choosing = false
                    }
                }
            }
        }
    }
}

@Composable
private fun PassiveToggle(label: String, subtitle: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Brand.surface2).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            Text(subtitle, color = Brand.muted, fontSize = 11.5.sp)
        }
        Switch(
            checked = checked, onCheckedChange = onChange, enabled = enabled,
            colors = SwitchDefaults.colors(checkedThumbColor = Brand.energy, checkedTrackColor = Brand.energy.copy(alpha = 0.4f)),
        )
    }
}

/** The distance presets of approach-unlock and walk-away lock, nearest first: the stored value and its label. */
internal val PROXIMITY_DISTANCES = listOf(
    "veryclose" to R.string.setup_sens_veryclose,
    "close" to R.string.setup_sens_close,
    "far" to R.string.setup_sens_far,
)

/** Where one provisioning step stands. */
internal enum class ProvStepMark { DONE, ACTIVE, TODO }

/** How the step [self] stands while provisioning is at [current]. */
internal fun provStepMark(current: DkProvisioning.Step, self: DkProvisioning.Step): ProvStepMark {
    val ord = DkProvisioning.Step.values()
    return when {
        ord.indexOf(current) > ord.indexOf(self) || current == DkProvisioning.Step.DONE -> ProvStepMark.DONE
        current == self -> ProvStepMark.ACTIVE
        else -> ProvStepMark.TODO
    }
}

@Composable
private fun StepRow(label: String, current: DkProvisioning.Step, self: DkProvisioning.Step) {
    val mark = provStepMark(current, self)
    val done = mark == ProvStepMark.DONE
    val active = mark == ProvStepMark.ACTIVE
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
        when {
            done -> Icon(Icons.Filled.CheckCircle, null, tint = Brand.good, modifier = Modifier.size(17.dp))
            active -> CircularProgressIndicator(Modifier.size(15.dp), color = Brand.accent, strokeWidth = 2.dp)
            else -> Box(Modifier.size(15.dp).clip(CircleShape).border(1.5.dp, Brand.line, CircleShape))
        }
        Text(label, color = if (done || active) MaterialTheme.colorScheme.onSurface else Brand.muted, fontSize = 13.5.sp)
    }
}
