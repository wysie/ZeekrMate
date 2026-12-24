package com.openzeekr.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.material.icons.filled.Refresh
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.openzeekr.app.net.model.SecurityControl
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.material3.IconButton
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.openzeekr.app.widget.QuickActionWidget
import com.openzeekr.app.widget.WidgetSelection
import com.openzeekr.app.widget.WidgetVehicle
import com.openzeekr.app.Deps
import com.openzeekr.app.R
import com.openzeekr.app.remote.CallResult
import com.openzeekr.app.remote.VehicleReading
import com.openzeekr.app.remote.Command
import com.openzeekr.app.net.model.ServiceParameter
import com.openzeekr.app.ui.theme.Brand
import kotlinx.coroutines.launch

@Composable
fun SecurityScreen(
    deps: Deps, snackbar: (String) -> Unit, modifier: Modifier = Modifier,
    onOpenLock: () -> Unit, onOpenDigitalKey: () -> Unit, onOpenLocations: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val cfg by deps.config.config.collectAsState()
    val selection = WidgetSelection.from(cfg)
    val owner = cfg.isOwner
    val snapshot by deps.capabilities.state.collectAsState()
    val equipment = snapshot.forVehicle(cfg.vin)
    var states by remember(selection, owner) { mutableStateOf(emptyMap<String, String>()) }
    var sending by remember(selection, owner) { mutableStateOf(false) }
    var refresh by remember(selection) { mutableIntStateOf(0) }
    var pinFor by remember(selection, owner) { mutableStateOf<Command?>(null) }
    var showJourney by remember(selection, owner) { mutableStateOf(false) }
    var showShare by remember(selection, owner) { mutableStateOf(false) }

    if (showJourney && owner) {
        JourneyScreen(deps, onBack = { showJourney = false }, snackbar = snackbar, modifier = modifier)
        return
    }
    if (showShare && owner) {
        CarShareScreen(deps, onBack = { showShare = false }, snackbar = snackbar, modifier = modifier)
        return
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(selection, owner, lifecycle, sending, refresh) {
        if (selection == null || sending) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            deps.vehicleState.foregroundRefresh.observe(VehicleReading.SECURITY) {
                deps.capabilities.ensureLoaded()
                val reply = deps.control.controlState(selection.vin)
                if (WidgetSelection.from(deps.config.current()) != selection) return@observe
                states = (reply as? CallResult.Ok)?.value.orEmpty()
                val previous = WidgetVehicle.sentry(context, selection)
                WidgetVehicle.rememberControlState(context, selection, states)
                if (previous != WidgetVehicle.sentry(context, selection)) QuickActionWidget.refreshAll(context)
            }
        }
    }

    fun fire(cmd: Command, extra: List<ServiceParameter> = emptyList()) {
        val selected = selection ?: return
        val feature = cmd.securityControl ?: return
        val current = deps.config.current()
        if (sending || WidgetSelection.from(current) != selected || !feature.available(equipment, current.isOwner)) return
        if (feature.reportedState(states) == null) return
        sending = true
        scope.launch {
            try {
                val result = runVehicleAction(context, deps, selected, cmd, extra, cloudOnly = true)
                if (WidgetSelection.from(deps.config.current()) != selected) return@launch
                when (result) {
                    is CallResult.Err -> snackbar(result.message)
                    is CallResult.Ok -> snackbar(context.getString(result.value))
                }
            } finally {
                sending = false
            }
        }
    }

    val protection: @Composable () -> Unit = {
        val showSentry = SecurityControl.SENTRY.available(equipment, owner)
        val showGlovebox = SecurityControl.GLOVEBOX.available(equipment, owner)
        val showVisitor = SecurityControl.VISITOR.available(equipment, owner)
        val onAutoArm: (Boolean) -> Unit = { on -> deps.config.update { it.copy(autoSentryOnLock = on) } }
        if (Brand.isStudio) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (showSentry || showGlovebox || showVisitor || !equipment.known) {
                    StudioCardTitle(stringResource(R.string.design_protection))
                }
                StudioCard(padding = PaddingValues(horizontal = 14.dp, vertical = 6.dp), spacing = 4.dp) {
                    var hasRow = false
                    if (!equipment.known && selection != null) {
                        SecurityStatusRow(stringResource(R.string.sec_equipment_status), stringResource(R.string.vehicle_status_unknown)) { refresh++ }
                        hasRow = true
                    }
                    if (showSentry) {
                        if (hasRow) StudioDivider()
                        SecuritySwitch(Icons.Filled.Shield, R.string.sec_sentry_guard, SecurityControl.SENTRY.reportedState(states),
                            R.string.sec_armed, R.string.sec_off, sending, { refresh++ }, activeColor = Brand.good) { on ->
                            fire(if (on) Command.SENTINEL_ON else Command.SENTINEL_OFF)
                        }
                        StudioDivider()
                        StudioSwitchRow(
                            stringResource(R.string.sec_auto_sentry_title), cfg.autoSentryOnLock,
                            subtitle = stringResource(R.string.sec_auto_sentry_sub),
                            icon = Icons.Filled.Shield, iconTint = Brand.good, onCheckedChange = onAutoArm,
                        )
                        hasRow = true
                    }
                    if (hasRow) StudioDivider()
                    SavedLocationsLink(cfg.savedLocations.size, onOpenLocations)
                    hasRow = true
                    if (showGlovebox) {
                        StudioDivider()
                        SecuritySwitch(Icons.Filled.Inventory2, R.string.sec_glovebox_lock, SecurityControl.GLOVEBOX.reportedState(states),
                            R.string.sec_glovebox_locked_sub, R.string.sec_glovebox_unlocked_sub, sending, { refresh++ }) { lock ->
                            pinFor = if (lock) Command.GLOVEBOX_LOCK else Command.GLOVEBOX_UNLOCK
                        }
                    }
                    if (showVisitor) {
                        StudioDivider()
                        SecuritySwitch(Icons.Filled.Person, R.string.sec_visitor_mode, SecurityControl.VISITOR.reportedState(states),
                            R.string.vehicle_state_on, R.string.sec_off, sending, { refresh++ }, activeColor = Brand.energy) { on ->
                            pinFor = if (on) Command.VISITOR_ON else Command.VISITOR_OFF
                        }
                    }
                }
            }
        } else {
            if (!equipment.known && selection != null) {
                SecurityStatusRow(stringResource(R.string.sec_equipment_status), stringResource(R.string.vehicle_status_unknown)) { refresh++ }
            }
            if (showSentry) {
                SecuritySwitch(Icons.Filled.Shield, R.string.sec_sentry_guard, SecurityControl.SENTRY.reportedState(states),
                    R.string.sec_armed, R.string.sec_off, sending, { refresh++ }) { on ->
                    fire(if (on) Command.SENTINEL_ON else Command.SENTINEL_OFF)
                }
                SecRow(Icons.Filled.Shield, stringResource(R.string.sec_auto_sentry_title), stringResource(R.string.sec_auto_sentry_sub)) {
                    Switch(cfg.autoSentryOnLock, onCheckedChange = onAutoArm, colors = brandSwitchColors(Brand.good))
                }
            }
            SavedLocationsLink(cfg.savedLocations.size, onOpenLocations)
            if (showGlovebox) {
                SecuritySwitch(Icons.Filled.Inventory2, R.string.sec_glovebox_lock, SecurityControl.GLOVEBOX.reportedState(states),
                    R.string.sec_glovebox_locked_sub, R.string.sec_glovebox_unlocked_sub, sending, { refresh++ }) { lock ->
                    pinFor = if (lock) Command.GLOVEBOX_LOCK else Command.GLOVEBOX_UNLOCK
                }
            }
            if (showVisitor) {
                SecuritySwitch(Icons.Filled.Person, R.string.sec_visitor_mode, SecurityControl.VISITOR.reportedState(states),
                    R.string.vehicle_state_on, R.string.sec_off, sending, { refresh++ }) { on ->
                    pinFor = if (on) Command.VISITOR_ON else Command.VISITOR_OFF
                }
            }
        }
    }

    if (Brand.isStudio) {
        val reading by deps.vehicleState.snapshot.collectAsState()
        StudioSecurity(onOpenLock = onOpenLock, locked = reading?.takeIf { it.vin == cfg.vin }?.locked, owner = owner,
            onJourney = { showJourney = true }, onCarSharing = { showShare = true }, onDigitalKey = onOpenDigitalKey,
            modifier = modifier, protection = protection)
    } else Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
        Label(stringResource(R.string.sec_header))
        Column(Modifier.padding(horizontal = 20.dp)) {
            SecRow(Icons.Filled.VpnKey, stringResource(R.string.setup_digital_key), stringResource(R.string.sec_digital_key_sub),
                onClick = onOpenDigitalKey) { Chevron() }
            protection()
            if (owner) {
                SecRow(Icons.Filled.Timeline, stringResource(R.string.sec_journey_log), stringResource(R.string.sec_journey_sub),
                    onClick = { showJourney = true }) { Chevron() }
                SecRow(Icons.Filled.Group, stringResource(R.string.sec_car_sharing), stringResource(R.string.sec_car_sharing_sub),
                    onClick = { showShare = true }) { Chevron() }
            }
        }
    }
    pinFor?.let { cmd ->
        val feature = cmd.securityControl
        if (feature != null && feature.available(equipment, owner) && feature.reportedState(states) != null) {
            SecurityPinDialog(cmd, onDismiss = { pinFor = null }) { params ->
                pinFor = null
                fire(cmd, params)
            }
        } else LaunchedEffect(cmd) { pinFor = null }
    }
}

@Composable
private fun SecurityStatusRow(title: String, subtitle: String, icon: ImageVector = Icons.Filled.Shield, refresh: () -> Unit) {
    val retry: @Composable () -> Unit = {
        IconButton(onClick = refresh) { Icon(Icons.Filled.Refresh, stringResource(R.string.ctrl_refresh)) }
    }
    if (Brand.isStudio) StudioRow(title, subtitle = subtitle, icon = icon) { retry() }
    else SecRow(icon, title, subtitle) { retry() }
}

@Composable
private fun SecuritySwitch(
    icon: ImageVector, titleId: Int, state: Boolean?, onLabel: Int, offLabel: Int,
    sending: Boolean, refresh: () -> Unit, activeColor: Color = Brand.accent, toggle: (Boolean) -> Unit,
) {
    val title = stringResource(titleId)
    if (state == null) {
        SecurityStatusRow(title, stringResource(R.string.sec_state_unavailable), icon, refresh)
        return
    }
    val subtitle = stringResource(if (state) onLabel else offLabel)
    if (Brand.isStudio) StudioSwitchRow(title, state, subtitle = subtitle, icon = icon, enabled = !sending,
        iconTint = if (state) activeColor else Brand.text, onCheckedChange = toggle)
    else SecRow(icon, title, subtitle) {
        Switch(checked = state, onCheckedChange = toggle, enabled = !sending, colors = brandSwitchColors(Brand.good))
    }
}

@Composable
internal fun SecurityPinDialog(cmd: Command, onDismiss: () -> Unit, onConfirm: (List<ServiceParameter>) -> Unit) {
    val key = requireNotNull(cmd.pinParameter)
    val title = when (cmd) {
        Command.GLOVEBOX_LOCK -> R.string.sec_glovebox_lock_title
        Command.GLOVEBOX_UNLOCK -> R.string.sec_glovebox_unlock_title
        Command.VISITOR_ON -> R.string.sec_visitor_set_pin_title
        Command.VISITOR_OFF -> R.string.sec_visitor_enter_pin_title
        else -> R.string.sec_enter_pin
    }
    PinDialog(stringResource(title), onDismiss) { pin -> onConfirm(listOf(ServiceParameter(key, pin))) }
}

@Composable
private fun PinDialog(title: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var pin by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = dialogContainerColor(),
        title = { Text(title) },
        text = {
            DialogField(
                value = pin,
                onValueChange = { if (it.length <= 6 && it.all { digit -> digit in '0'..'9' }) pin = it },
                label = stringResource(R.string.sec_pin),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                visualTransformation = PasswordVisualTransformation(),
            )
        },
        confirmButton = { TextButton(enabled = pin.length >= 4, onClick = { onConfirm(pin) }) { Text(stringResource(R.string.sec_confirm)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.sec_cancel)) } },
    )
}

@Composable
private fun DialogField(
    value: String, onValueChange: (String) -> Unit, label: String, modifier: Modifier = Modifier,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
) {
    if (Brand.isStudio) StudioTextField(value, onValueChange, label, modifier, keyboardOptions = keyboardOptions,
        visualTransformation = visualTransformation)
    else OutlinedTextField(
        value = value, onValueChange = onValueChange, label = { Text(label) }, singleLine = true,
        keyboardOptions = keyboardOptions, visualTransformation = visualTransformation, modifier = modifier,
    )
}

/**
 * The ground of this screen's dialogs. Studio: the card colour, so the filled Studio fields stand out on it
 * (Material's default dialog colour is the very colour those fields are filled with). Classic: Material's default.
 */
@Composable
private fun dialogContainerColor(): Color = if (Brand.isStudio) Brand.surface else AlertDialogDefaults.containerColor

@Composable
private fun SecRow(icon: ImageVector, title: String, subtitle: String, onClick: (() -> Unit)? = null, trailing: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().let { if (onClick != null) it.clickable(onClick = onClick) else it }.padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)).background(Brand.surface2), contentAlignment = Alignment.Center) {
            Icon(icon, title, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(18.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(subtitle, color = Brand.muted, fontSize = 11.5.sp)
        }
        trailing()
    }
}

@Composable
private fun Chevron() = Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null,
    tint = Brand.faint, modifier = Modifier.size(20.dp))   // mirrors in right-to-left languages

@Composable
private fun Label(text: String) =
    Text(text, color = Brand.faint, fontSize = 11.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(start = 22.dp, top = 20.dp, bottom = 6.dp))
