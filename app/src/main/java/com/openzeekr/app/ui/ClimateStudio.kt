package com.openzeekr.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import kotlin.math.roundToInt
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AcUnit
import androidx.compose.material.icons.filled.Air
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Whatshot
import androidx.compose.material3.Icon
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.ui.text.TextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openzeekr.app.R
import com.openzeekr.app.ui.theme.Brand

/*
 * The climate page in the Studio look. Layout only: the set-point debounce, the seat level logic and every
 * command stay in VehicleScreen's ClimateSheet, which feeds this the resolved state and takes back the taps.
 */

internal class StudioSeat(val label: String, val control: SeatControl, val showHeat: Boolean, val showCool: Boolean)

internal class StudioClimateState(
    /** Cabin and outside temperatures in the selected display unit, or null when the car reports none. */
    val cabinTemp: String?,
    val outsideTemp: String?,
    val acOn: Boolean?,
    val acHeating: Boolean = false,
    /** The set-point, already formatted. */
    val setTemp: String,
    /** Set-point in Celsius for the direct temperature slider. */
    val setTempC: Double = 22.0,
    val minTempC: Double = 16.0,
    val maxTempC: Double = 28.5,
    val stepTempC: Double = 0.5,
    val rapidCool: Boolean,
    val rapidHeat: Boolean,
    val ventOn: Boolean,
    val ventStatus: String,
    val defrostOn: Boolean,
    val wheelHeatOn: Boolean,
    val wheelHeatStatus: String,
    val showWheelHeat: Boolean,
    val seats: List<StudioSeat>,
    val rightHandDrive: Boolean = false,
    val canLower: Boolean, val canRaise: Boolean,
)

internal class StudioClimateActions(
    val onPower: () -> Unit,
    val onTempDown: () -> Unit,
    val onTempUp: () -> Unit,
    val onTempSet: (Double) -> Unit = {},
    val onRapidCool: () -> Unit,
    val onRapidHeat: () -> Unit,
    val onVent: () -> Unit,
    val onDefrost: () -> Unit,
    val onWheelHeat: () -> Unit,
)

internal fun climatePowerLabel(on: Boolean?): Int = when (on) {
    true -> R.string.vehicle_state_on
    false -> R.string.sec_off
    null -> R.string.vehicle_climate_unknown
}

@Composable
internal fun StudioClimate(s: StudioClimateState, a: StudioClimateActions) {
    val dash = stringResource(R.string.vehicle_dash)
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 12.dp).padding(bottom = 22.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.vehicle_climate), fontFamily = Brand.display, fontSize = 21.sp, fontWeight = FontWeight.Bold,
                color = Brand.text, modifier = Modifier.weight(1f))
            Text(stringResource(R.string.vehicle_climate_runs), fontSize = 12.5.sp, color = Brand.muted)
        }

        // Cabin temperature and the power button.
        val ambientAccent = if (s.acHeating) Brand.energy else Brand.accent
        val cabinBg by animateColorAsState(if (s.acOn == true) Brand.tint(ambientAccent) else Brand.surface, label = "cabinBg")
        val cabinEdge by animateColorAsState(
            if (s.acOn == true) ambientAccent.copy(alpha = 0.45f) else if (Brand.isDark) Color.Transparent else Brand.cardBorder,
            label = "cabinEdge",
        )
        val cabinShape = RoundedCornerShape(cardRadius)
        Row(
            Modifier.fillMaxWidth().clip(cabinShape).background(cabinBg).border(1.dp, cabinEdge, cabinShape).padding(20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.vehicle_cabin), fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold,
                    color = if (s.acOn == true) ambientAccent else Brand.muted)
                ProvideTextStyle(TextStyle(fontFamily = Brand.display, letterSpacing = (-1.5).sp)) {
                    AutoSizeText(s.cabinTemp ?: dash, color = Brand.text, maxFontSize = 62.sp, minFontSize = 22.sp,
                        fontWeight = FontWeight.Bold, textAlign = TextAlign.Start)
                }
                if (s.outsideTemp != null) Text(stringResource(R.string.vehicle_outside_fmt, s.outsideTemp), fontSize = 13.sp, color = Brand.muted)
            }
            if (s.acOn == null) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(R.string.vehicle_climate_unknown), color = Brand.muted, fontSize = 12.sp)
                    StudioButton(stringResource(R.string.ctrl_refresh), onClick = a.onPower)
                }
            } else {
                StudioPowerButton(s.acOn, stringResource(if (s.acOn) R.string.vehicle_climate_stop else R.string.vehicle_climate_start), a.onPower)
            }
        }

        // Set-point, direct temperature slider, and the two presets.
        val haptic = LocalHapticFeedback.current
        Column(Modifier.fillMaxWidth().cardSurface().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.vehicle_set_temperature), fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold,
                    color = Brand.text, modifier = Modifier.weight(1f))
                StepSquare(stringResource(R.string.vehicle_step_minus), stringResource(R.string.vehicle_temp_lower_cd), s.canLower, a.onTempDown)
                Text(s.setTemp, fontFamily = Brand.display, fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Brand.text,
                    textAlign = TextAlign.Center, maxLines = 1, modifier = Modifier.defaultMinSize(minWidth = 84.dp))
                StepSquare(stringResource(R.string.vehicle_step_plus), stringResource(R.string.vehicle_temp_raise_cd), s.canRaise, a.onTempUp)
            }
            val sliderSpan = (s.maxTempC - s.minTempC).coerceAtLeast(s.stepTempC)
            val totalSteps = (sliderSpan / s.stepTempC).roundToInt().coerceAtLeast(1)
            StudioSlider(
                value = s.setTempC.toFloat().coerceIn(s.minTempC.toFloat(), s.maxTempC.toFloat()),
                onValueChange = { raw ->
                    val snapped = (s.minTempC + ((raw - s.minTempC) / s.stepTempC).roundToInt() * s.stepTempC)
                        .coerceIn(s.minTempC, s.maxTempC)
                    if (kotlin.math.abs(snapped - s.setTempC) >= s.stepTempC / 2.0) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        a.onTempSet(snapped)
                    }
                },
                valueRange = s.minTempC.toFloat()..s.maxTempC.toFloat(),
                steps = (totalSteps - 1).coerceAtLeast(0),
                color = if (s.acHeating) Brand.energy else Brand.accent,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Preset(Icons.Filled.AcUnit, stringResource(R.string.vehicle_rapid_cool), s.rapidCool, Brand.accent, Brand.onAccent, Modifier.weight(1f), a.onRapidCool)
                Preset(Icons.Filled.Whatshot, stringResource(R.string.vehicle_rapid_heat), s.rapidHeat, Brand.energy, Brand.onEnergy, Modifier.weight(1f), a.onRapidHeat)
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ToggleTile(stringResource(R.string.vehicle_ventilate), s.ventOn, Modifier.weight(1f), a.onVent, s.ventStatus) { tint ->
                Icon(Icons.Filled.Air, null, tint = tint, modifier = Modifier.size(22.dp))
            }
            ToggleTile(stringResource(R.string.vehicle_defrost), s.defrostOn, Modifier.weight(1f), a.onDefrost) { tint ->
                Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_windscreen_defrost), null, tint = tint, modifier = Modifier.size(22.dp))
            }
            if (s.showWheelHeat) ToggleTile(stringResource(R.string.vehicle_wheel_heat), s.wheelHeatOn,
                Modifier.weight(1f), a.onWheelHeat, s.wheelHeatStatus) { tint ->
                Canvas(Modifier.size(22.dp)) {
                    val sw = 1.9.dp.toPx()
                    val r = size.minDimension / 2 - sw
                    drawCircle(tint, radius = r, style = Stroke(sw))
                    drawCircle(tint, radius = r * 0.30f, center = center)
                    drawLine(tint, Offset(center.x - r, center.y), Offset(center.x - r * 0.30f, center.y), sw)
                    drawLine(tint, Offset(center.x + r * 0.30f, center.y), Offset(center.x + r, center.y), sw)
                    drawLine(tint, Offset(center.x, center.y + r * 0.30f), Offset(center.x, center.y + r), sw)
                }
            }
        }

        val seats = s.seats.filter { it.showHeat || it.showCool }
        if (seats.isNotEmpty()) Column(Modifier.fillMaxWidth().cardSurface().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                Text(stringResource(R.string.vehicle_seats), fontFamily = Brand.display, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                    color = Brand.text, modifier = Modifier.weight(1f))
                Text(stringResource(R.string.vehicle_seats_hint), fontSize = 12.sp, color = Brand.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            val hasHeat = seats.any { it.showHeat }
            val hasVent = seats.any { it.showCool }
            val heatActive = seats.any { it.showHeat && (it.control.heat ?: 0) > 0 }
            val ventActive = seats.any { it.showCool && (it.control.cool ?: 0) > 0 }
            var ventSelected by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
            val vent = hasVent && (ventSelected || !hasHeat)
            if (hasHeat && hasVent) StudioSegmented(
                listOf(stringResource(R.string.vehicle_seat_heat), stringResource(R.string.vehicle_label_vent)),
                selected = if (vent) 1 else 0,
                indicatorColors = listOf(Brand.energy.takeIf { heatActive }, Brand.accent.takeIf { ventActive }),
                onSelect = { ventSelected = it == 1 },
            )
            // Visual top-down cabin chassis: dynamically shows only the rows this model supports (2, 4, or 6 seats)
            // with steering wheel positioned on the right (RHD) or left (LHD).
            val cabinShape = RoundedCornerShape(22.dp)
            val cabinFill = if (Brand.isDark) Brand.bg.copy(alpha = 0.65f) else Brand.surface2.copy(alpha = 0.55f)
            val windscreenTint = Brand.line
            val wheelTint = if (s.wheelHeatOn) Brand.energy else Brand.faint
            val direction = androidx.compose.ui.platform.LocalLayoutDirection.current
            Column(
                Modifier.fillMaxWidth()
                    .clip(cabinShape)
                    .background(cabinFill)
                    .border(1.dp, Brand.line.copy(alpha = 0.65f), cabinShape)
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // Windscreen arc + steering wheel indicator on driver's side
                Canvas(Modifier.fillMaxWidth().height(26.dp)) {
                    val w = size.width
                    val h = size.height
                    val arc = Path().apply {
                        moveTo(w * 0.08f, h * 0.72f)
                        quadraticTo(w * 0.50f, -h * 0.12f, w * 0.92f, h * 0.72f)
                    }
                    drawPath(arc, windscreenTint.copy(alpha = 0.75f), style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
                    val wheelX = if (s.rightHandDrive) w * 0.74f else w * 0.26f
                    val wheelY = h * 0.68f
                    val r = 6.5.dp.toPx()
                    val sw = 1.6.dp.toPx()
                    drawCircle(wheelTint, radius = r, center = Offset(wheelX, wheelY), style = Stroke(sw))
                    drawCircle(wheelTint, radius = r * 0.28f, center = Offset(wheelX, wheelY))
                    drawLine(wheelTint, Offset(wheelX - r, wheelY), Offset(wheelX - r * 0.28f, wheelY), sw)
                    drawLine(wheelTint, Offset(wheelX + r * 0.28f, wheelY), Offset(wheelX + r, wheelY), sw)
                    drawLine(wheelTint, Offset(wheelX, wheelY + r * 0.28f), Offset(wheelX, wheelY + r), sw)
                }

                s.seats.chunked(2).forEachIndexed { rowIndex, row ->
                    if (row.any { if (vent) it.showCool else it.showHeat }) {
                        androidx.compose.runtime.CompositionLocalProvider(
                            androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr
                        ) {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                row.forEachIndexed { side, seat ->
                                    if (side == 1) {
                                        if (rowIndex == 0) {
                                            Box(
                                                Modifier.width(8.dp).height(54.dp)
                                                    .clip(CircleShape)
                                                    .background(Brand.line.copy(alpha = 0.55f)),
                                            )
                                        } else {
                                            Spacer(Modifier.width(8.dp))
                                        }
                                    }
                                    if (if (vent) seat.showCool else seat.showHeat) {
                                        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides direction) {
                                            SeatTile(seat, vent, Modifier.weight(1f))
                                        }
                                    } else {
                                        Spacer(Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun StepSquare(symbol: String, description: String, enabled: Boolean, onClick: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    Box(
        Modifier.size(48.dp).clip(MaterialTheme.shapes.small).background(Brand.surface2)
            .clickable(enabled = enabled, role = Role.Button) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }.semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) { Text(symbol, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = if (enabled) Brand.text else Brand.faint) }
}

@Composable
private fun Preset(icon: ImageVector, label: String, active: Boolean, color: Color, onColor: Color, modifier: Modifier, onClick: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    val shape = MaterialTheme.shapes.small
    val bg by animateColorAsState(if (active) color else Color.Transparent, label = "presetBg")
    val tint by animateColorAsState(if (active) onColor else color, label = "presetTint")
    Row(
        modifier.heightIn(min = 48.dp).clip(shape).background(bg).border(1.5.dp, color, shape)
            .clickable(role = Role.Button) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }.padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(18.dp))
        Text(label, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** On/off tile: the strongest fill on the page when on. */
@Composable
private fun ToggleTile(
    label: String, active: Boolean, modifier: Modifier, onClick: () -> Unit, status: String? = null,
    glyph: @Composable (Color) -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val shape = MaterialTheme.shapes.medium
    val tint by animateColorAsState(if (active) Brand.accent else Brand.text, label = "toggleTint")
    val bg by animateColorAsState(if (active) Brand.tint(Brand.accent) else Brand.surface, label = "toggleBg")
    val edge by animateColorAsState(if (active) Brand.accent else Brand.cardBorder, label = "toggleEdge")
    Column(
        modifier.heightIn(min = 72.dp).clip(shape).background(bg)
            .border(1.dp, edge, shape)
            .toggleable(value = active, role = Role.Switch) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }
            .semantics { if (status != null) stateDescription = status }
            .padding(horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
    ) {
        glyph(tint)
        AutoSizeText(label, color = tint, maxFontSize = 12.5.sp, minFontSize = 9.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.fillMaxWidth())
        if (status != null) AutoSizeText(status, color = Brand.muted, maxFontSize = 11.sp, minFontSize = 9.sp, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun SeatTile(seat: StudioSeat, vent: Boolean, modifier: Modifier) {
    val haptic = LocalHapticFeedback.current
    val level = if (vent) seat.control.cool else seat.control.heat
    val requested = if (vent) seat.control.coolRequested else seat.control.heatRequested
    val onClick = if (vent) seat.control.cycleCool else seat.control.cycleHeat
    val color = if (vent) Brand.accent else Brand.energy
    val icon = if (vent) Icons.Filled.Air else Icons.Filled.Whatshot
    val active = (level ?: 0) > 0
    val shape = RoundedCornerShape(14.dp)
    val bg by animateColorAsState(if (active) Brand.tint(color) else Brand.surface, label = "seatTileBg")
    val edge by animateColorAsState(
        if (active) color.copy(alpha = 0.50f) else Brand.line.copy(alpha = 0.55f),
        label = "seatTileEdge",
    )
    val headBar by animateColorAsState(if (active) color.copy(alpha = 0.85f) else Brand.line, label = "seatHeadBar")
    val tint by animateColorAsState(if (active) color else Brand.muted, label = "seatTint")
    val levelText = climateLevelLabel(level, requested)

    Column(
        modifier
            .heightIn(min = 76.dp)
            .clip(shape)
            .background(bg)
            .border(1.dp, edge, shape)
            .clickable(role = Role.Button) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }
            .semantics(mergeDescendants = true) { stateDescription = levelText }
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        // Sculpted headrest bar along the seat back
        Box(
            Modifier.align(Alignment.CenterHorizontally)
                .width(28.dp).height(3.dp)
                .clip(CircleShape)
                .background(headBar),
        )
        Text(
            seat.label, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold,
            color = if (active) Brand.text else Brand.text.copy(alpha = 0.90f),
            maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(icon, null, tint = tint, modifier = Modifier.size(16.dp))
            Spacer(Modifier.weight(1f))
            if (requested) {
                androidx.compose.material3.CircularProgressIndicator(Modifier.size(15.dp), color = color, strokeWidth = 2.dp)
            } else if (level == null) {
                Text(stringResource(R.string.vehicle_dash), color = Brand.muted, fontSize = 12.sp)
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    repeat(3) { i ->
                        Box(
                            Modifier.size(width = 14.dp, height = 5.dp)
                                .clip(RoundedCornerShape(2.5.dp))
                                .background(if (i < level) color else Brand.surface3),
                        )
                    }
                }
            }
        }
    }
}
