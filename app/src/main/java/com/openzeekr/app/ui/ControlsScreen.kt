package com.openzeekr.app.ui

import com.openzeekr.app.widget.WidgetVehicle
import com.openzeekr.app.net.model.anyReportedOpen
import com.openzeekr.app.net.model.reportedPanelOpen
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.openzeekr.app.config.Units
import com.openzeekr.app.Deps
import com.openzeekr.app.R
import com.openzeekr.app.config.SecretsConfig
import com.openzeekr.app.ble.DkBleManager
import com.openzeekr.app.ble.ProximityController
import com.openzeekr.app.ble.ProximityService
import com.openzeekr.app.net.model.VehicleInfo
import com.openzeekr.app.net.model.VehicleStatusBean
import com.openzeekr.app.remote.CallResult
import com.openzeekr.app.remote.Category
import com.openzeekr.app.remote.Command
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ControlsScreen(deps: Deps, snackbar: (String) -> Unit, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val bleState by deps.ble.state.collectAsState()
    val bleReady = bleState == DkBleManager.State.SESSION_READY

    fun fire(cmd: Command, params: List<com.openzeekr.app.net.model.ServiceParameter> = emptyList()) {
        val selection = com.openzeekr.app.widget.WidgetSelection.from(deps.config.current()) ?: return
        scope.launch {
            val result = if (bleReady && (cmd == Command.LOCK || cmd == Command.UNLOCK)) {
                val confirmed = runCatching { if (cmd == Command.LOCK) deps.lock.lock() else deps.lock.unlock() }.getOrDefault(false)
                if (confirmed) CallResult.Ok(if (cmd == Command.LOCK) R.string.result_car_locked else R.string.result_car_unlocked)
                else runVehicleAction(context, deps, selection, cmd, cloudOnly = true)
            } else runVehicleAction(context, deps, selection, cmd, params, cloudOnly = true)
            if (com.openzeekr.app.widget.WidgetSelection.from(deps.config.current()) != selection) return@launch
            when (result) {
                is CallResult.Ok -> {
                    if (cmd == Command.LOCK && result.value == R.string.result_car_locked) {
                        deps.sentryAutoArm.armIfLockedOutsideZones("manual lock")
                    }
                    snackbar(context.getString(result.value))
                }
                is CallResult.Err -> snackbar(result.message)
            }
        }
    }

    // The grid shows cloud commands; Lock/Unlock live only in the unified quick
    // actions above, so drop them here to avoid duplicate BLE/API buttons.
    val cfg by deps.config.config.collectAsState()
    val snapshot by deps.capabilities.state.collectAsState()
    val caps = snapshot.forVehicle(cfg.vin)
    val selection = com.openzeekr.app.widget.WidgetSelection.from(cfg)
    val findModes = WidgetVehicle.findCarModes(context, selection, caps)
    var info by remember(selection) { mutableStateOf<VehicleInfo?>(null) }
    LaunchedEffect(selection) {
        if (selection != null) deps.capabilities.ensureLoaded()
    }
    LaunchedEffect(selection, cfg.countryCode, caps.sunroof) {
        if (selection != null && caps.sunroof && cfg.countryCode.equals("SG", ignoreCase = true)) {
            info = (deps.control.vehicleInfo() as? CallResult.Ok)?.value
        }
    }
    val glass = caps.canMoveRoofGlass(cfg.countryCode, cfg.vin, info)
    var pinFor by remember(selection, cfg.isOwner) { mutableStateOf<Command?>(null) }
    var locate by remember(selection) { mutableStateOf(false) }
    if (locate) FindCarSheet(findModes, { locate = false }) { cmd -> locate = false; fire(cmd) }
    val byCategory = remember(glass, caps, cfg.isOwner, findModes) {
        Command.entries.filter { command ->
            when (command) {
                Command.FLASH, Command.FLASH_HORN, Command.HONK -> findModes.any { it.command == command }
                Command.LOCK, Command.UNLOCK -> false
                Command.WINDOW_OPEN, Command.WINDOW_CLOSE -> caps.windowControls.openClose
                Command.WINDOW_VENT -> caps.windowControls.vent
                Command.SUNROOF_OPEN, Command.SUNROOF_CLOSE -> glass
                Command.SUNSHADE_OPEN, Command.SUNSHADE_CLOSE -> caps.sunshade
                else -> command.securityControl?.available(caps, cfg.isOwner) ?: true
            }
        }.groupBy { it.category }
    }

    pinFor?.let { cmd ->
        if (byCategory[cmd.category]?.contains(cmd) == true) {
            SecurityPinDialog(cmd, onDismiss = { pinFor = null }) { params ->
                pinFor = null
                fire(cmd, params)
            }
        } else LaunchedEffect(cmd) { pinFor = null }
    }
    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item { SectionHeader(stringResource(R.string.ctrl_quick_actions)) }
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                QuickAction(stringResource(R.string.ctrl_unlock), Icons.Filled.LockOpen, Modifier.weight(1f),
                    accent = MaterialTheme.colorScheme.primary) { fire(Command.UNLOCK) }
                QuickAction(stringResource(R.string.ctrl_lock), Icons.Filled.Lock, Modifier.weight(1f)) { fire(Command.LOCK) }
                QuickAction(stringResource(R.string.ctrl_climate), Icons.Filled.Thermostat, Modifier.weight(1f)) { fire(Command.AC_ON) }
                if (findModes.isNotEmpty()) QuickAction(stringResource(R.string.ctrl_locate), Icons.Filled.Campaign, Modifier.weight(1f)) { locate = true }
            }
        }

        item { VehicleStatusCard(deps) }

        item { ProximityCard(deps) }

        byCategory.forEach { (cat, cmds) ->
            item { SectionHeader(cat.name.lowercase().replaceFirstChar { it.uppercase() }) }
            item {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    cmds.forEach { cmd ->
                        CommandTile(cmd.title, iconFor(cmd), onClick = { if (cmd.pinParameter != null) pinFor = cmd else fire(cmd) })
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickAction(
    label: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    accent: Color = MaterialTheme.colorScheme.surfaceVariant,
    onClick: () -> Unit,
) {
    val onAccent = if (accent == MaterialTheme.colorScheme.primary)
        MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.large,
        color = if (accent == MaterialTheme.colorScheme.primary) accent else MaterialTheme.colorScheme.surfaceVariant,
        modifier = modifier,
    ) {
        Column(
            Modifier.padding(vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(icon, contentDescription = label, tint = onAccent, modifier = Modifier.size(24.dp))
            Text(label, style = MaterialTheme.typography.labelMedium, color = onAccent)
        }
    }
}

/** Live vehicle status from the cloud (lock / SOC / range / odometer / doors / climate). */
@Composable
private fun VehicleStatusCard(deps: Deps) {
    val config by deps.config.config.collectAsState()
    val locale = LocalConfiguration.current.locales[0]
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<VehicleStatusBean?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun refresh() {
        if (busy) return
        busy = true; error = null
        scope.launch {
            when (val r = deps.control.status()) {
                is CallResult.Ok -> { status = r.value; error = null }
                is CallResult.Err -> error = r.message
            }
            busy = false
        }
    }

    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.ctrl_vehicle_status), fontWeight = FontWeight.SemiBold)
                androidx.compose.material3.TextButton(onClick = { refresh() }, enabled = !busy) {
                    Text(if (busy) stringResource(R.string.ctrl_busy) else stringResource(R.string.ctrl_refresh))
                }
            }

            val safety = status?.additionalVehicleStatus?.drivingSafetyStatus
            val electric = status?.additionalVehicleStatus?.electricVehicleStatus
            val climate = status?.additionalVehicleStatus?.climateStatus
            val maint = status?.additionalVehicleStatus?.maintenanceStatus

            when {
                error != null -> Text(stringResource(R.string.ctrl_error_fmt, error ?: ""), color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall)
                status == null -> Text(stringResource(R.string.ctrl_status_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                else -> {
                    // Lock: 1 = locked, 0 = unlocked (Geely convention).
                    StatusRow(stringResource(R.string.ctrl_central_lock), when (safety?.centralLockingStatus) {
                        "1" -> stringResource(R.string.ctrl_locked); "0" -> stringResource(R.string.ctrl_unlocked); null, "" -> null
                        else -> safety?.centralLockingStatus
                    })
                    // SOC: this car leaves stateOfCharge blank and reports % in chargeLevel.
                    val soc = electric?.stateOfCharge?.takeIf { it.isNotBlank() }
                        ?: electric?.chargeLevel?.takeIf { it.isNotBlank() }
                    StatusRow(stringResource(R.string.ctrl_soc), soc?.let { stringResource(R.string.ctrl_percent_fmt, it) })
                    StatusRow(stringResource(R.string.ctrl_ev_range), (electric?.distanceToEmptyOnBatteryOnly?.takeIf { it.isNotBlank() && it != "0" }
                        ?: status?.basicVehicleStatus?.distanceToEmpty?.takeIf { it.isNotBlank() && it != "0" })
                        ?.let { stringResource(R.string.ctrl_km_fmt, it) })
                    // isCharging is buggy (false while charging) - derive from live power.
                    StatusRow(stringResource(R.string.ctrl_charging), electric?.let {
                        if (it.chargingActive)
                            it.chargePowerW?.takeIf { w -> w > 0 }?.let { w -> stringResource(R.string.ctrl_charging_yes_kw, w / 1000) } ?: stringResource(R.string.ctrl_yes)
                        else stringResource(R.string.ctrl_no)
                    })
                    // Only while charging, and only when the car reports an estimate (hidden otherwise).
                    StatusRow(stringResource(R.string.ctrl_time_to_full), electric?.timeToFullLabel)
                    StatusRow(stringResource(R.string.ctrl_odometer), maint?.odometer?.let { stringResource(R.string.ctrl_km_fmt, it) })
                    StatusRow(stringResource(R.string.ctrl_interior_temp), Units.temp(climate?.interiorTemp, config.tempUnit, locale))
                    StatusRow(stringResource(R.string.ctrl_exterior_temp), Units.temp(climate?.exteriorTemp, config.tempUnit, locale))
                    val doors = listOf(
                        stringResource(R.string.ctrl_door_driver) to safety?.doorOpenStatusDriver,
                        stringResource(R.string.ctrl_door_passenger) to safety?.doorOpenStatusPassenger,
                        stringResource(R.string.ctrl_door_driver_rear) to safety?.doorOpenStatusDriverRear,
                        stringResource(R.string.ctrl_door_passenger_rear) to safety?.doorOpenStatusPassengerRear,
                        stringResource(R.string.ctrl_door_trunk) to safety?.trunkOpenStatus,
                    )
                    val readings = doors.map { (name, raw) -> name to reportedPanelOpen(raw) }
                    StatusRow(stringResource(R.string.ctrl_doors_trunk), when (anyReportedOpen(readings.map { it.second })) {
                        true -> stringResource(R.string.ctrl_open_fmt, readings.filter { it.second == true }.joinToString(", ") { it.first })
                        false -> stringResource(R.string.ctrl_all_closed)
                        null -> stringResource(R.string.ctrl_status_incomplete)
                    })
                    status?.updateTime?.let {
                        Text(stringResource(R.string.ctrl_updated_fmt, java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
                            .format(java.util.Date(it))),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusRow(label: String, value: String?) {
    if (value.isNullOrBlank()) return
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
    }
}

/** Approach-unlock / walk-away-lock: live RSSI, zone, tunable thresholds. */
@Composable
private fun ProximityCard(deps: Deps) {
    val context = LocalContext.current
    val prox by deps.proximity.state.collectAsState()
    val cfg by deps.config.config.collectAsState()

    // BLE perms gate the scan; POST_NOTIFICATIONS is also requested for the
    // foreground-service notice (not required for the scan to run).
    fun blePerms(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    fun requestPerms(): Array<String> {
        // ADVERTISE is requested (for the in-cabin positioning beacon) but deliberately NOT part of the
        // hasBlePerms() gate: the core scan/connect/lock path must still run if the user denies it.
        var p = blePerms()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) p += Manifest.permission.BLUETOOTH_ADVERTISE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) p += Manifest.permission.POST_NOTIFICATIONS
        return p
    }

    fun hasBlePerms(): Boolean = blePerms().all {
        context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
    }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ -> if (hasBlePerms()) ProximityService.start(context) }

    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(
                        Modifier.size(36.dp).clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)),
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Filled.Bolt, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp)) }
                    Column {
                        Text(stringResource(R.string.ctrl_proximity_unlock), fontWeight = FontWeight.SemiBold)
                        Text(
                            if (cfg.isProximityCalibrated) stringResource(R.string.ctrl_rssi_approach)
                            else stringResource(R.string.setup_calibration_recommended),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Switch(
                    checked = cfg.proximityEnabled,
                    onCheckedChange = { on ->
                        deps.config.update { it.copy(proximityEnabled = on) }
                        if (on) {
                            if (hasBlePerms()) ProximityService.start(context) else permLauncher.launch(requestPerms())
                        }
                    },
                )
            }

            AnimatedVisibility(visible = prox.running) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val zone = when (prox.zone) {
                        ProximityController.Zone.NEAR -> stringResource(R.string.ctrl_zone_near)
                        ProximityController.Zone.FAR -> stringResource(R.string.ctrl_zone_far)
                        ProximityController.Zone.UNKNOWN -> stringResource(R.string.ctrl_zone_unknown)
                    }
                    val phase = when (prox.phase) {
                        ProximityController.Phase.PASSIVE -> stringResource(R.string.ctrl_phase_passive)
                        ProximityController.Phase.CONNECTING -> stringResource(R.string.ctrl_phase_connecting)
                        ProximityController.Phase.MONITORING -> stringResource(R.string.ctrl_phase_monitoring)
                    }
                    RssiMeter(prox.smoothedRssi, cfg.effectiveLockRssi, cfg.effectiveUnlockRssi)
                    Text(stringResource(R.string.ctrl_rssi_line_fmt, prox.smoothedRssi?.toString() ?: stringResource(R.string.ctrl_rssi_none), zone),
                        style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text(phase, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (prox.lastAction.isNotBlank())
                        Text(stringResource(R.string.ctrl_last_fmt, prox.lastAction), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    prox.error?.let { Text(stringResource(R.string.ctrl_error_fmt, it), color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall) }
                }
            }

            // Unlock threshold, floored at -65 dBm (can't be set weaker). The walk-away LOCK distance is a
            // separate preset (Setup > Proximity, issue #44); it is clamped to stay below unlock so the two
            // bands never overlap.
            Text(stringResource(R.string.ctrl_threshold_fmt, cfg.effectiveUnlockRssi, cfg.effectiveLockRssi),
                style = MaterialTheme.typography.bodySmall)
            Slider(
                value = cfg.effectiveUnlockRssi.toFloat(),
                onValueChange = { v -> deps.config.update { it.copy(unlockRssi = v.toInt()) } },
                // Floor at -65 (weakest allowed) up to -40 (very close). Stronger = closer.
                valueRange = SecretsConfig.UNLOCK_RSSI_FLOOR.toFloat()..-40f,
            )
            OutlinedTextField(
                value = cfg.proximityDeviceMac,
                onValueChange = { v -> deps.config.update { it.copy(proximityDeviceMac = v) } },
                label = { Text(stringResource(R.string.ctrl_ble_mac_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            BatteryOptimizationRow(context)
        }
    }
}

/** Shows whether the app is exempt from battery optimization and lets the user fix it. */
@Composable
private fun BatteryOptimizationRow(context: android.content.Context) {
    val pm = context.getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager
    // Recomputed on each recomposition (e.g. after returning from Settings).
    val exempt = pm.isIgnoringBatteryOptimizations(context.packageName)

    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            if (exempt) stringResource(R.string.ctrl_bg_unrestricted) else stringResource(R.string.ctrl_bg_restricted),
            style = MaterialTheme.typography.bodySmall,
            color = if (exempt) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
        )
        if (!exempt) {
            androidx.compose.material3.TextButton(onClick = {
                @Suppress("BatteryLife")
                val intent = android.content.Intent(
                    android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    android.net.Uri.parse("package:${context.packageName}"),
                ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(intent) }
            }) { Text(stringResource(R.string.ctrl_allow)) }
        }
    }
}

/** A slim bar showing where the current RSSI sits on the −100…−30 dBm range. */
@Composable
private fun RssiMeter(rssi: Int?, lock: Int, unlock: Int) {
    val frac = if (rssi == null) 0f else ((rssi + 100f) / 70f).coerceIn(0f, 1f)
    Box(
        Modifier.fillMaxWidth().height(8.dp).clip(CircleShape)
            .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
    ) {
        Box(
            Modifier.fillMaxWidth(frac).height(8.dp).clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary)
        )
    }
}
