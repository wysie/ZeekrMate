package com.openzeekr.app.ui

import com.openzeekr.app.net.model.ChargeAction
import com.openzeekr.app.net.model.RoofShadeState
import com.openzeekr.app.net.model.WindowControls
import com.openzeekr.app.net.model.WindowState
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AcUnit
import androidx.compose.material.icons.filled.Air
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openzeekr.app.R
import com.openzeekr.app.remote.Command
import com.openzeekr.app.ui.theme.Brand
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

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

// -------------------------------------------------------------------------------------------- openings (windows & trunk)

/**
 * Top-down vehicle visual stage shared by the Windows and Trunk Studio sheets. Uses the exact model's
 * overhead render (or symmetric schematic) tinted in the vehicle's paint colour, with subtle live status
 * highlights on the side windows, roof glass, or tailgate.
 */
@Composable
internal fun StudioOverheadCarStage(
    modelKey: String?,
    paint: Color,
    windowHighlight: Color? = null,
    roofHighlight: Color? = null,
    trunkHighlight: Color? = null,
) {
    val context = LocalContext.current
    var overhead by remember(context, modelKey, paint) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(context, modelKey, paint) {
        if (modelKey != null) overhead = Hero3dAssets.overhead(context, modelKey, paint)
    }
    val glowColor = windowHighlight ?: roofHighlight ?: trunkHighlight ?: paint
    val trim = Brand.faint
    val stageShape = RoundedCornerShape(18.dp)
    val stageBg = if (Brand.isDark) Brand.surface else Brand.surface
    val stageBorder = if (Brand.isDark) Brand.line.copy(alpha = 0.55f) else Brand.cardBorder

    Box(
        Modifier.fillMaxWidth()
            .height(168.dp)
            .clip(stageShape)
            .background(stageBg)
            .border(1.dp, stageBorder, stageShape),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val cx = size.width / 2f
            val cy = size.height / 2f
            val glowR = minOf(size.width, size.height) * 0.65f
            if (glowR > 0f && Brand.isDark) {
                drawCircle(
                    brush = Brush.radialGradient(
                        0f to glowColor.copy(alpha = 0.16f),
                        0.65f to glowColor.copy(alpha = 0.04f),
                        1f to Color.Transparent,
                        center = Offset(cx, cy),
                        radius = glowR,
                    ),
                    radius = glowR,
                    center = Offset(cx, cy),
                )
            }
        }
        Canvas(Modifier.size(width = 96.dp, height = 152.dp)) {
            val padX = 10.dp.toPx()
            val carW = size.width - padX * 2f
            val h = size.height
            val image = overhead
            if (image != null) {
                val scale = minOf(carW / image.width, h / image.height)
                val dw = (image.width * scale).roundToInt()
                val dh = (image.height * scale).roundToInt()
                drawImage(
                    image,
                    dstOffset = IntOffset(((size.width - dw) / 2).roundToInt(), ((h - dh) / 2).roundToInt()),
                    dstSize = IntSize(dw, dh),
                )
            } else {
                inset(horizontal = padX, vertical = 0f) {
                    drawTyreSchematic(modelKey, paint, trim)
                }
            }
            windowHighlight?.let { c ->
                val barW = 3.5.dp.toPx()
                val barR = CornerRadius(barW / 2f)
                drawRoundRect(c, Offset(padX - barW - 3.dp.toPx(), h * 0.27f), Size(barW, h * 0.44f), barR)
                drawRoundRect(c, Offset(padX + carW + 3.dp.toPx(), h * 0.27f), Size(barW, h * 0.44f), barR)
            }
            roofHighlight?.let { c ->
                drawRoundRect(
                    c.copy(alpha = 0.32f),
                    Offset(padX + carW * 0.22f, h * 0.33f),
                    Size(carW * 0.56f, h * 0.28f),
                    CornerRadius(6.dp.toPx()),
                )
                drawRoundRect(
                    c,
                    Offset(padX + carW * 0.22f, h * 0.33f),
                    Size(carW * 0.56f, h * 0.28f),
                    CornerRadius(6.dp.toPx()),
                    style = Stroke(1.5.dp.toPx()),
                )
            }
            trunkHighlight?.let { c ->
                val barH = 4.dp.toPx()
                drawRoundRect(
                    c,
                    Offset(padX + carW * 0.16f, h - barH - 1.dp.toPx()),
                    Size(carW * 0.68f, barH),
                    CornerRadius(barH / 2f),
                )
            }
        }
    }
}

@Composable
internal fun StudioTrunkSheet(
    modelKey: String?,
    paint: Color,
    trunkOpen: Boolean,
    trunkAttention: Boolean,
    trunkStatus: String,
    trunkPowered: Boolean,
    actionLabel: String,
    onAction: () -> Unit,
    onDismiss: () -> Unit,
) {
    val highlight = if (trunkAttention) Brand.energy else Brand.good
    StudioSheet(
        onDismiss = onDismiss,
        title = stringResource(R.string.vehicle_trunk),
        trailing = { StudioPill(trunkStatus, highlight) },
    ) {
        StudioOverheadCarStage(
            modelKey = modelKey,
            paint = paint,
            trunkHighlight = highlight,
        )
        if (trunkOpen && !trunkPowered) {
            StudioButton(stringResource(android.R.string.ok), Modifier.fillMaxWidth(), StudioButtonStyle.Tonal, onClick = onDismiss)
        } else {
            StudioButton(
                actionLabel,
                Modifier.fillMaxWidth(),
                style = if (trunkAttention) StudioButtonStyle.Primary else StudioButtonStyle.Tonal,
                onClick = onAction,
            )
        }
    }
}

@Composable
internal fun StudioWindowsSheet(
    windows: WindowControls, sunroof: Boolean, sunshade: Boolean,
    windowState: WindowState, sunroofOpen: Boolean?, shadeState: RoofShadeState,
    onCmd: (Command, String) -> Unit, onDismiss: () -> Unit,
    modelKey: String? = null, paint: Color = Brand.accent,
) {
    val ctx = LocalContext.current
    val winColor = when {
        windowState == WindowState.VENTING -> Brand.accent
        windowState == WindowState.OPEN -> Brand.energy
        windowState == WindowState.CLOSED -> Brand.good
        else -> null
    }
    StudioSheet(onDismiss, stringResource(R.string.vehicle_label_windows), trailing = {
        StudioPill(
            stringResource(windowState.label),
            winColor ?: Brand.muted,
        )
    }) {
        StudioOverheadCarStage(
            modelKey = modelKey,
            paint = paint,
            windowHighlight = if (windowState == WindowState.OPEN || windowState == WindowState.VENTING) winColor else null,
            roofHighlight = if (sunroofOpen == true) Brand.energy else null,
        )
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
    targetLabel: String, rangeLabel: String,
    heatingSelected: Boolean,
    targetTempC: Double,
    currentTempC: Double?,
    rangeStartC: Double,
    rangeEndC: Double,
    busy: Boolean,
    showThermostat: Boolean, canDecrease: Boolean, canIncrease: Boolean,
    onSelectMode: (Boolean) -> Unit,
    onSetTemp: (Double) -> Unit,
    onMinus: () -> Unit, onPlus: () -> Unit, onConstTemp: (Boolean) -> Unit, onPower: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val modeAccent = if (heatingSelected) Brand.energy else Brand.accent
    val fridgeBg by animateColorAsState(if (on == true) Brand.tint(modeAccent) else Brand.surface, label = "fridgeBg")
    val fridgeEdge by animateColorAsState(
        if (on == true) modeAccent.copy(alpha = 0.45f) else if (Brand.isDark) Brand.line.copy(alpha = 0.55f) else Brand.cardBorder,
        label = "fridgeEdge",
    )
    val fridgeShape = RoundedCornerShape(cardRadius)
    val span = (rangeEndC - rangeStartC).coerceAtLeast(1.0)
    val targetFraction by animateFloatAsState(
        ((targetTempC - rangeStartC) / span).toFloat().coerceIn(0f, 1f),
        tween(350),
        label = "fridgeArcProgress",
    )
    val currentFraction = currentTempC
        ?.takeIf { it in rangeStartC..rangeEndC }
        ?.let { ((it - rangeStartC) / span).toFloat().coerceIn(0f, 1f) }
    val trackColor = if (Brand.isDark) Brand.surface3 else Brand.surface2

    // Thermal arc gauge hero card
    Column(
        Modifier.fillMaxWidth().clip(fridgeShape).background(fridgeBg).border(1.dp, fridgeEdge, fridgeShape)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(144.dp), contentAlignment = Alignment.Center) {
                    Canvas(Modifier.fillMaxSize()) {
                        val stroke = 8.dp.toPx()
                        val pad = stroke / 2f + 4.dp.toPx()
                        val arcSize = Size(size.width - pad * 2f, size.height - pad * 2f)
                        val topLeft = Offset(pad, pad)
                        val startAngle = 150f
                        val sweepTotal = 240f
                        drawArc(
                            color = trackColor,
                            startAngle = startAngle,
                            sweepAngle = sweepTotal,
                            useCenter = false,
                            topLeft = topLeft,
                            size = arcSize,
                            style = Stroke(stroke, cap = StrokeCap.Round),
                        )
                        drawArc(
                            color = if (on == true) modeAccent else modeAccent.copy(alpha = 0.55f),
                            startAngle = startAngle,
                            sweepAngle = (sweepTotal * targetFraction).coerceAtLeast(6f),
                            useCenter = false,
                            topLeft = topLeft,
                            size = arcSize,
                            style = Stroke(stroke, cap = StrokeCap.Round),
                        )
                        // Target knob marker on the arc
                        val angleDeg = startAngle + sweepTotal * targetFraction
                        val rad = Math.toRadians(angleDeg.toDouble())
                        val r = arcSize.width / 2f
                        val cx = size.width / 2f + (cos(rad) * r).toFloat()
                        val cy = size.height / 2f + (sin(rad) * r).toFloat()
                        drawCircle(color = Brand.text, radius = 5.dp.toPx(), center = Offset(cx, cy))
                        // Optional live current-temp indicator dot on the arc
                        currentFraction?.let { cf ->
                            val cRad = Math.toRadians((startAngle + sweepTotal * cf).toDouble())
                            val mx = size.width / 2f + (cos(cRad) * r).toFloat()
                            val my = size.height / 2f + (sin(cRad) * r).toFloat()
                            drawCircle(color = Brand.good, radius = 3.5.dp.toPx(), center = Offset(mx, my))
                        }
                    }
                    Column(
                        Modifier.padding(horizontal = 20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        AutoSizeText(
                            displayTemperature,
                            color = Brand.text,
                            maxFontSize = 34.sp,
                            minFontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        AutoSizeText(
                            stringResource(
                                if (on == null) R.string.vehicle_status_unknown
                                else if (on) (if (constTemp) R.string.vehicle_fridge_holding else R.string.vehicle_fridge_running)
                                else R.string.vehicle_fridge_off,
                            ),
                            color = if (on == true) modeAccent else Brand.muted,
                            maxFontSize = 12.sp,
                            minFontSize = 9.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                Text(
                    temperatureLabel,
                    fontSize = 12.sp,
                    color = Brand.muted,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                )
            }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                StudioPowerButton(on == true, stringResource(when {
                    refreshPower -> R.string.nav_retry_rename
                    on == true -> R.string.vehicle_climate_stop
                    else -> R.string.vehicle_climate_start
                }), onPower)
            }
        }
    }

    StudioCard {
        StudioSegmented(
            options = listOf(stringResource(R.string.vehicle_fridge_cooling), stringResource(R.string.vehicle_fridge_heating)),
            selected = if (heatingSelected) 1 else 0,
            enabled = !busy,
            indicatorColors = listOf(Brand.accent, Brand.energy),
            onSelect = { onSelectMode(it == 1) },
        )
        Text(rangeLabel, fontSize = 13.sp, color = Brand.muted)
        StudioSlider(
            value = targetTempC.toFloat().coerceIn(rangeStartC.toFloat(), rangeEndC.toFloat()),
            onValueChange = { raw ->
                val snapped = raw.roundToInt().toDouble().coerceIn(rangeStartC, rangeEndC)
                if (snapped != targetTempC) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onSetTemp(snapped)
                }
            },
            valueRange = rangeStartC.toFloat()..rangeEndC.toFloat(),
            steps = (span.roundToInt() - 1).coerceAtLeast(0),
            enabled = !busy,
            color = modeAccent,
        )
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
