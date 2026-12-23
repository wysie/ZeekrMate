package com.openzeekr.app.ui

import com.openzeekr.app.net.model.ChargeAction
import com.openzeekr.app.net.model.RoofShadeState
import com.openzeekr.app.net.model.WindowControls
import com.openzeekr.app.net.model.WindowState
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AcUnit
import androidx.compose.material.icons.filled.Air
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openzeekr.app.R
import com.openzeekr.app.remote.Command
import com.openzeekr.app.ui.theme.Brand

/*
 * The Charging, Windows and Refrigerator sheets in the Studio look. Layout only: the sheets in VehicleScreen
 * own the state and the commands for both looks and hand them in here.
 */

// ------------------------------------------------------------------------------------------- charging

internal class StudioChargeState(
    val soc: Float?,
    /** Range in the user's unit, or null when the car reports none. */
    val range: String?,
    val charging: Boolean,
    val powerKw: Double?,
    val phases: Int?,
    val amps: Int?,
    val volts: Int?,
    val timeToFullMin: Int?,
    val limitPct: Float?,
    val pendingLimit: Int?,
    val limitError: String?,
    val batteryConditioning: Boolean, val preheatOn: Boolean?,
    val portOpen: Boolean?,
    val action: ChargeAction?,
    val portSupported: Boolean,
    /** Developer mode: show the AC charge-current control. */
    val currentRange: IntRange?,
    /** "Car reports: 16 A" or "not set yet", ready to show. */
    val carAmpsLine: String,
    val setAmps: Int,
)

internal class StudioChargeActions(
    val onLimit: (Int) -> Unit,
    val onPreheat: (Boolean) -> Unit,
    val onPortOpen: () -> Unit,
    val onPortClose: () -> Unit,
    val onRefresh: () -> Unit,
    val onAmpsDown: () -> Unit,
    val onAmpsUp: () -> Unit,
    val onSetAmps: () -> Unit,
    val onStart: () -> Unit,
    val onStop: () -> Unit,
)

@Composable
internal fun ColumnScope.StudioChargeBody(s: StudioChargeState, a: StudioChargeActions) {
    val dash = stringResource(R.string.vehicle_dash)
    var previewLimit by remember { mutableStateOf<Int?>(null) }

    // Charge level, range, and the limit as a handle on the bar.
    val chargeBg by animateColorAsState(if (s.charging) Brand.tint(Brand.good) else Brand.surface, label = "chargeBg")
    val chargeEdge by animateColorAsState(
        if (s.charging) Brand.good.copy(alpha = 0.45f) else if (Brand.isDark) Color.Transparent else Brand.cardBorder,
        label = "chargeEdge",
    )
    val chargeShape = RoundedCornerShape(cardRadius)
    Column(
        Modifier.fillMaxWidth().clip(chargeShape).background(chargeBg).border(1.dp, chargeEdge, chargeShape)
            .padding(top = 18.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(s.soc?.let { fmt(it) } ?: dash, fontFamily = Brand.display, fontSize = 52.sp, lineHeight = 54.sp,
                    fontWeight = FontWeight.Bold, letterSpacing = (-1.5).sp, color = Brand.text, maxLines = 1, softWrap = false)
                if (s.soc != null) Text(stringResource(R.string.vehicle_percent_sign), fontFamily = Brand.display, fontSize = 24.sp,
                    fontWeight = FontWeight.SemiBold, color = Brand.text, modifier = Modifier.padding(start = 2.dp, bottom = 7.dp))
            }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(1.dp)) {
                AutoSizeText(stringResource(R.string.vehicle_stat_range), color = Brand.muted, maxFontSize = 12.5.sp, minFontSize = 10.sp,
                    textAlign = TextAlign.End, modifier = Modifier.fillMaxWidth())
                AutoSizeText(s.range ?: dash, color = Brand.text, maxFontSize = 22.sp, minFontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.End, modifier = Modifier.fillMaxWidth())
            }
        }
        ChargeLimitBar(s.soc, s.limitPct, s.charging, Modifier.padding(horizontal = 14.dp),
            enabled = s.pendingLimit == null, onPreview = { previewLimit = it }, onLimit = a.onLimit)
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(R.string.vehicle_charge_limit_target), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Brand.text)
                val hint = s.pendingLimit?.let { stringResource(R.string.vehicle_charge_limit_pending, it) }
                    ?: stringResource(R.string.vehicle_charge_limit_drag_hint)
                Text(hint, fontSize = 12.5.sp, color = Brand.muted)
            }
            Text(chargeLimitValue(previewLimit?.toFloat() ?: s.limitPct), fontFamily = Brand.display, fontSize = 24.sp,
                fontWeight = FontWeight.Bold, color = if (previewLimit != null) Brand.accent else Brand.text, maxLines = 1, softWrap = false)
        }
    }

    s.limitError?.let { Text(it, color = Brand.crit) }
    if (s.charging) ChargingStrip(s.powerKw, s.phases, s.amps, s.volts, s.timeToFullMin, s.limitPct)

    if (s.batteryConditioning) StudioCard {
        if (s.preheatOn == null) Text(stringResource(R.string.battery_temp_unknown))
        else StudioSwitchRow(stringResource(R.string.vehicle_batt_temp_title), s.preheatOn,
            subtitle = stringResource(R.string.vehicle_batt_temp_subtitle), onCheckedChange = a.onPreheat)
    }

    if (s.portSupported) StudioCard {
        StudioCardTitle(stringResource(R.string.vehicle_charge_port)) {
            VehicleReadButton(a.onRefresh)
            StudioPill(stringResource(when (s.portOpen) { true -> R.string.vehicle_label_open; false -> R.string.vehicle_label_closed; null -> R.string.vehicle_status_unknown }),
                when (s.portOpen) { true -> Brand.energy; false -> Brand.good; null -> Brand.muted })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StudioButton(stringResource(R.string.vehicle_open_port), Modifier.weight(1f), StudioButtonStyle.Tonal, enabled = s.action == ChargeAction.OPEN_PORT, onClick = a.onPortOpen)
            StudioButton(stringResource(R.string.vehicle_close_port), Modifier.weight(1f), StudioButtonStyle.Tonal, enabled = s.action == ChargeAction.CLOSE_PORT, onClick = a.onPortClose)
        }
    }

    // AC charge current: developer mode only (the car refuses it on most markets).
    if (s.currentRange != null) StudioCard {
        StudioCardTitle(stringResource(R.string.vehicle_ac_current_title), s.carAmpsLine) {
            StudioPill(stringResource(R.string.settings_dev_badge), Brand.energy)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            StudioStepper(
                stringResource(R.string.vehicle_amps, s.setAmps),
                stringResource(R.string.vehicle_step_minus), stringResource(R.string.vehicle_step_plus),
                stringResource(R.string.vehicle_amps_lower_cd), stringResource(R.string.vehicle_amps_raise_cd),
                minusEnabled = s.setAmps > s.currentRange.first, plusEnabled = s.setAmps < s.currentRange.last, onMinus = a.onAmpsDown, onPlus = a.onAmpsUp,
            )
        }
        StudioButton(stringResource(R.string.vehicle_set_charge_current, s.setAmps), Modifier.fillMaxWidth(), StudioButtonStyle.Tonal, onClick = a.onSetAmps)
    }

    when (s.action) {
        ChargeAction.STOP -> StudioButton(stringResource(R.string.vehicle_stop_charging), Modifier.fillMaxWidth(), StudioButtonStyle.Danger, onClick = a.onStop)
        ChargeAction.START -> StudioButton(stringResource(R.string.vehicle_start_charging), Modifier.fillMaxWidth(), onClick = a.onStart)
        null -> StudioButton(stringResource(R.string.ctrl_refresh), Modifier.fillMaxWidth(), StudioButtonStyle.Tonal, onClick = a.onRefresh)
        else -> Unit
    }
}

// -------------------------------------------------------------------------------------------- windows

@Composable
internal fun StudioWindowsSheet(
    windows: WindowControls, sunroof: Boolean, sunshade: Boolean,
    windowState: WindowState, sunroofOpen: Boolean?, shadeState: RoofShadeState,
    onCmd: (Command, String) -> Unit, onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    StudioSheet(onDismiss, stringResource(R.string.vehicle_label_windows), trailing = {
        StudioPill(
            stringResource(windowState.label),
            when { windowState == WindowState.VENTING -> Brand.accent; windowState == WindowState.OPEN -> Brand.energy; windowState == WindowState.CLOSED -> Brand.good; else -> Brand.muted },
        )
    }) {
        if (windows.openClose || windows.vent) StudioCard {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (windows.openClose) StudioChoiceTile(Icons.Filled.KeyboardArrowDown, stringResource(R.string.vehicle_label_open), windowState == WindowState.OPEN,
                    Modifier.weight(1f), Brand.energy) { onCmd(Command.WINDOW_OPEN, ctx.getString(R.string.vehicle_cmd_windows_open)) }
                if (windows.vent) StudioChoiceTile(Icons.Filled.Air, stringResource(R.string.vehicle_label_vent), windowState == WindowState.VENTING,
                    Modifier.weight(1f), Brand.accent) { onCmd(Command.WINDOW_VENT, ctx.getString(R.string.vehicle_cmd_windows_vent)) }
                if (windows.openClose) StudioChoiceTile(Icons.Filled.KeyboardArrowUp, stringResource(R.string.vehicle_label_close), windowState == WindowState.CLOSED,
                    Modifier.weight(1f), Brand.good) { onCmd(Command.WINDOW_CLOSE, ctx.getString(R.string.vehicle_cmd_windows_close)) }
            }
        }
        if (sunroof) StudioCard {
            StudioCardTitle(stringResource(R.string.vehicle_sunroof)) {
                StudioPill(stringResource(when (sunroofOpen) { true -> R.string.vehicle_label_open; false -> R.string.vehicle_label_closed; null -> R.string.vehicle_status_unknown }),
                    when (sunroofOpen) { true -> Brand.energy; false -> Brand.good; null -> Brand.muted })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StudioChoiceTile(Icons.Filled.KeyboardArrowDown, stringResource(R.string.vehicle_label_open), sunroofOpen == true,
                    Modifier.weight(1f), Brand.energy) { onCmd(Command.SUNROOF_OPEN, ctx.getString(R.string.vehicle_cmd_sunroof_open)) }
                StudioChoiceTile(Icons.Filled.KeyboardArrowUp, stringResource(R.string.vehicle_label_close), sunroofOpen == false,
                    Modifier.weight(1f), Brand.good) { onCmd(Command.SUNROOF_CLOSE, ctx.getString(R.string.vehicle_cmd_sunroof_close)) }
            }
        }
        if (sunshade) StudioCard {
            StudioCardTitle(stringResource(R.string.vehicle_sunshade)) {
                StudioPill(stringResource(shadeState.label), Brand.muted)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StudioButton(stringResource(R.string.vehicle_label_open), Modifier.weight(1f), StudioButtonStyle.Tonal) {
                    onCmd(Command.SUNSHADE_OPEN, ctx.getString(R.string.vehicle_cmd_sunshade_open))
                }
                StudioButton(stringResource(R.string.vehicle_label_close), Modifier.weight(1f), StudioButtonStyle.Tonal) {
                    onCmd(Command.SUNSHADE_CLOSE, ctx.getString(R.string.vehicle_cmd_sunshade_close))
                }
            }
        }
    }
}

// --------------------------------------------------------------------------------------- refrigerator

@Composable
internal fun ColumnScope.StudioFridgeBody(
    on: Boolean?, refreshPower: Boolean, constTemp: Boolean,
    displayTemperature: String, temperatureLabel: String,
    targetLabel: String, rangeLabel: String, modePicker: @Composable () -> Unit,
    showThermostat: Boolean, canDecrease: Boolean, canIncrease: Boolean,
    onMinus: () -> Unit, onPlus: () -> Unit, onConstTemp: (Boolean) -> Unit, onPower: () -> Unit,
) {
    // Temperature display and the power button.
    val fridgeBg by animateColorAsState(if (on == true) Brand.tint(Brand.accent) else Brand.surface, label = "fridgeBg")
    val fridgeEdge by animateColorAsState(
        if (on == true) Brand.accent.copy(alpha = 0.45f) else if (Brand.isDark) Color.Transparent else Brand.cardBorder,
        label = "fridgeEdge",
    )
    val fridgeShape = RoundedCornerShape(cardRadius)
    Column(
        Modifier.fillMaxWidth().clip(fridgeShape).background(fridgeBg).border(1.dp, fridgeEdge, fridgeShape)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(if (on == null) R.string.vehicle_status_unknown else if (on) (if (constTemp) R.string.vehicle_fridge_holding else R.string.vehicle_fridge_running) else R.string.vehicle_fridge_off),
                    fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = if (on == true) Brand.accent else Brand.muted)
                Text(temperatureLabel, fontSize = 12.5.sp, color = Brand.muted)
                Text(displayTemperature, fontFamily = Brand.display, fontSize = 56.sp, lineHeight = 60.sp,
                    fontWeight = FontWeight.Bold, letterSpacing = (-1.5).sp, color = Brand.text, maxLines = 1, softWrap = false)
            }
            StudioPowerButton(on == true, stringResource(when {
                refreshPower -> R.string.nav_retry_rename
                on == true -> R.string.vehicle_climate_stop
                else -> R.string.vehicle_climate_start
            }), onPower)
        }
    }
    StudioCard {
        modePicker()
        Text(rangeLabel, fontSize = 13.sp, color = Brand.muted)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            StudioStepper(
                targetLabel,
                stringResource(R.string.vehicle_step_minus), stringResource(R.string.vehicle_step_plus),
                stringResource(R.string.vehicle_temp_lower_cd), stringResource(R.string.vehicle_temp_raise_cd),
                minusEnabled = canDecrease, plusEnabled = canIncrease, onMinus = onMinus, onPlus = onPlus,
            )
        }
        if (showThermostat) {
            StudioDivider()
            StudioSwitchRow(stringResource(R.string.vehicle_const_temp), constTemp, icon = Icons.Filled.AcUnit, onCheckedChange = onConstTemp)
        }
    }
}

/**
 * The large round start / stop button of the climate and refrigerator pages. Running = green; idle = a raised
 * panel with an edge (ink on the light ground), so it never glares on the dark one.
 */
@Composable
internal fun StudioPowerButton(on: Boolean, label: String, onClick: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    val fill by animateColorAsState(when { on -> Brand.good; Brand.isDark -> Brand.surface3; else -> Brand.strong }, label = "pwrFill")
    val ink by animateColorAsState(when { on -> Brand.onGood; Brand.isDark -> Brand.text; else -> Brand.onStrong }, label = "pwrInk")
    val edge by animateColorAsState(if (!on && Brand.isDark) Brand.line else fill, label = "pwrEdge")
    Column(
        Modifier.size(92.dp).clip(CircleShape).background(fill).border(1.dp, edge, CircleShape)
            .clickable(role = Role.Button) {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onClick()
            }.padding(horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
    ) {
        Icon(Icons.Filled.PowerSettingsNew, null, tint = ink, modifier = Modifier.size(26.dp))
        AutoSizeText(label, color = ink, maxFontSize = 12.sp, minFontSize = 9.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.fillMaxWidth())
    }
}

internal val WindowState.label: Int get() = when (this) {
    WindowState.OPEN -> R.string.vehicle_label_open
    WindowState.VENTING -> R.string.vehicle_status_venting
    WindowState.CLOSED -> R.string.vehicle_label_closed
    WindowState.UNKNOWN -> R.string.vehicle_status_unknown
}
