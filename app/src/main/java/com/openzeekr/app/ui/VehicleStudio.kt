package com.openzeekr.app.ui

import com.openzeekr.app.net.model.FindCarMode
import com.openzeekr.app.net.model.WindowState
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Kitchen
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.ui.res.vectorResource
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openzeekr.app.R
import com.openzeekr.app.config.Units
import com.openzeekr.app.ui.theme.Brand
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/*
 * The Vehicle tab in the Studio look (redesign "E"): hero panel with the rendered car, slide-to-lock, two rows
 * of large control tiles, a row of small one-tap tiles, and one health card.
 *
 * It is layout only. Every value arrives resolved in [StudioHomeState] and every tap goes out through
 * [StudioHomeActions]; VehicleScreen owns the data, the commands and the sheets for both looks, so the two
 * can never drift apart in what they do.
 */

/** Everything the Studio home draws, already resolved from the live status by VehicleScreen. */
internal class StudioHomeState(
    val model: CarModel,
    val paint: PaintColor,
    /** True until the car's identity (model, colour) has loaded. */
    val loading: Boolean,
    /** Key of the selected asset pack, driven by [heroStatus] and [heroFx]. */
    val heroPack: String?,
    val heroStatus: Hero3dStatus,
    val heroFx: Hero3dFx,
    val soc: Float?,
    /** Range, already in the user's unit, or null when the car reports none. */
    val range: String?,
    val avgConsumption: String?,
    val hasDriveStatus: Boolean,
    val statusLine: String,
    val detailedStatus: String,
    val charging: Boolean,
    val plugged: Boolean?,
    val powerKw: Double?,
    val phases: Int?,
    val timeToFullMin: Int?,
    /** Charging current in whole amps and voltage in whole volts, where the car reports them. */
    val chargeAmps: Int?,
    val chargeVolts: Int?,
    val chargeLimitPct: Float?,
    val pendingChargeLimit: Int?,
    val driving: Boolean,
    val speed: Int?,
    val speedUnit: String,
    val acOn: Boolean?,
    val acHeating: Boolean,
    val climateBusy: Boolean = false,
    val canToggleClimate: Boolean = false,
    val cabinTemp: String?,
    val windowState: WindowState,
    val trunkOpen: Boolean,
    val trunkAttention: Boolean = trunkOpen,
    val trunkStatus: String,
    val findCarModes: Set<FindCarMode>,
    val showFindTiles: Boolean = true,
    val hasFrunk: Boolean,
    val hasFridge: Boolean,
    val fridgeOn: Boolean?,
    /** kPa as reported, in the order front-left, front-right, rear-left, rear-right. */
    val tyresKpa: List<String?>,
    val pressureUnit: String,
    val odometer: String?,
    val lowVoltage: Double?,
    val serviceDistance: String?,
    val serviceTime: String?,
)

internal class StudioHomeActions(
    val onRefresh: () -> Unit,
    val onClimate: () -> Unit,
    val onClimateToggle: (() -> Unit)? = null,
    val onCharge: () -> Unit,
    val onWindows: () -> Unit,
    val onTrunk: () -> Unit,
    val onFindMode: (FindCarMode) -> Unit,
    val onFrunk: () -> Unit,
    val onFridge: () -> Unit,
    /** The charge-limit handle on the state-of-charge bar was dropped at this percentage. */
    val onChargeLimit: (Int) -> Unit,
)

@Composable
internal fun StudioHome(s: StudioHomeState, a: StudioHomeActions, shortcuts: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StudioHeroCard(s, a.onChargeLimit, a.onCharge, a.onRefresh)
        shortcuts()

        val climateActive = s.acOn == true
        val climateColor = if (!climateActive) Brand.muted else if (s.acHeating) Brand.energy else Brand.accent
        val chargeStatus = when {
            s.charging -> R.string.vehicle_charging
            s.plugged == true -> R.string.vehicle_status_plugged_in
            s.plugged == false -> R.string.vehicle_status_unplugged
            else -> R.string.vehicle_status_unknown
        }
        val dot = stringResource(R.string.vehicle_join_dot)
        val chargeSubtitle = listOfNotNull(
            stringResource(chargeStatus),
            s.chargeLimitPct?.let { chargeLimitLabel(it) },
        ).joinToString(dot)
        val windowsAttention = s.windowState == WindowState.OPEN || s.windowState == WindowState.VENTING
        val drawerShape = RoundedCornerShape(20.dp)
        val drawerBorder = if (Brand.isDark) Brand.line.copy(alpha = 0.55f) else Brand.cardBorder

        Column(
            Modifier.fillMaxWidth()
                .clip(drawerShape)
                .background(Brand.surface)
                .border(1.dp, drawerBorder, drawerShape)
                .padding(horizontal = 14.dp, vertical = 6.dp),
        ) {
            val haptic = LocalHapticFeedback.current
            StudioControlRow(
                title = stringResource(R.string.vehicle_climate),
                subtitle = listOfNotNull(s.cabinTemp, stringResource(climatePowerLabel(s.acOn))).joinToString(dot),
                icon = ImageVector.vectorResource(if (climateActive) R.drawable.ic_widget_climate else R.drawable.ic_widget_climate_off),
                badgeColor = if (climateActive) climateColor else Brand.accent,
                badgeHighlighted = climateActive,
                subtitleColor = climateColor,
                onClick = a.onClimate,
                trailing = if (s.canToggleClimate && s.acOn != null && a.onClimateToggle != null) {
                    {
                        val toggleColor = if (climateActive) climateColor else Brand.accent
                        val toggleBg by animateColorAsState(
                            if (climateActive) Brand.tint(toggleColor) else Brand.surface2,
                            label = "climateToggleBg",
                        )
                        val toggleEdge by animateColorAsState(
                            if (climateActive) toggleColor.copy(alpha = 0.45f) else Brand.line.copy(alpha = 0.7f),
                            label = "climateToggleEdge",
                        )
                        val toggleCd = stringResource(if (climateActive) R.string.vehicle_climate_stop else R.string.vehicle_climate_start)
                        Box(
                            Modifier.size(48.dp).clip(CircleShape)
                                .clickable(enabled = !s.climateBusy, role = Role.Button) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    a.onClimateToggle.invoke()
                                }
                                .semantics { contentDescription = toggleCd },
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                Modifier.size(34.dp).clip(CircleShape)
                                    .background(toggleBg)
                                    .border(1.dp, toggleEdge, CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (s.climateBusy) {
                                    CircularProgressIndicator(Modifier.size(16.dp), color = toggleColor, strokeWidth = 2.dp)
                                } else {
                                    Icon(Icons.Filled.PowerSettingsNew, null, tint = toggleColor, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                } else null,
            )
            StudioDivider()
            StudioControlRow(
                title = stringResource(R.string.vehicle_charging),
                subtitle = chargeSubtitle,
                icon = Icons.Filled.Bolt,
                badgeColor = if (s.charging) Brand.good else Brand.accent,
                badgeHighlighted = s.charging || s.plugged == true,
                subtitleColor = when {
                    s.charging -> Brand.good
                    s.plugged == true -> Brand.accent
                    else -> Brand.muted
                },
                onClick = a.onCharge,
            )
            StudioDivider()
            StudioControlRow(
                title = stringResource(R.string.vehicle_label_windows),
                subtitle = stringResource(s.windowState.label),
                icon = OzIcons.CarWindow,
                badgeColor = Brand.energy,
                badgeHighlighted = windowsAttention,
                subtitleColor = if (windowsAttention) Brand.energy else Brand.muted,
                onClick = a.onWindows,
            )
            StudioDivider()
            StudioControlRow(
                title = stringResource(R.string.vehicle_trunk),
                subtitle = s.trunkStatus,
                icon = ImageVector.vectorResource(if (s.trunkOpen) R.drawable.ic_widget_trunk_open else R.drawable.ic_widget_trunk),
                badgeColor = Brand.energy,
                badgeHighlighted = s.trunkAttention,
                subtitleColor = if (s.trunkAttention) Brand.energy else Brand.muted,
                onClick = a.onTrunk,
            )
            if (s.hasFridge) {
                StudioDivider()
                val fridgeActive = s.fridgeOn == true
                StudioControlRow(
                    title = stringResource(R.string.vehicle_fridge),
                    subtitle = stringResource(when (s.fridgeOn) {
                        true -> R.string.vehicle_state_on
                        false -> R.string.vehicle_fridge_off
                        null -> R.string.vehicle_status_unknown
                    }),
                    icon = Icons.Filled.Kitchen,
                    badgeColor = Brand.accent,
                    badgeHighlighted = fridgeActive,
                    subtitleColor = if (fridgeActive) Brand.accent else Brand.muted,
                    onClick = a.onFridge,
                )
            }
        }

        s.avgConsumption?.let {
            Text(stringResource(R.string.vehicle_avg_consumption_fmt, it), color = Brand.muted, fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 4.dp))
        }

        // One-tap actions, only the ones this car supports. They always fill the row: two tiles share it in
        // halves, three in thirds, four in quarters, and more than four split into even rows (5 = 3 + 2).
        val small = buildList<@Composable (Modifier, Boolean) -> Unit> {
            if (s.showFindTiles) {
                for (mode in s.findCarModes) {
                    add { m, wide -> SmallTile(mode.icon, stringResource(mode.label), false, wide, m) { a.onFindMode(mode) } }
                }
            }
            if (s.hasFrunk) add { m, wide -> SmallTile(Icons.Filled.Inventory2, stringResource(R.string.vehicle_frunk), false, wide, m, a.onFrunk) }
        }
        if (small.isNotEmpty()) {
            val rows = (small.size + 3) / 4
            val perRow = (small.size + rows - 1) / rows
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                small.chunked(perRow).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { it(Modifier.weight(1f), row.size <= 2) }
                    }
                }
            }
        }

        StudioHealthCard(s)
    }
}

@Composable
private fun StudioControlRow(
    title: String,
    subtitle: String,
    icon: ImageVector,
    badgeColor: Color,
    badgeHighlighted: Boolean,
    subtitleColor: Color,
    onClick: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
) {
    val badgeShape = RoundedCornerShape(11.dp)
    val badgeFill by animateColorAsState(
        if (badgeHighlighted) Brand.tint(badgeColor) else Brand.surface2,
        label = "ctrlBadgeFill",
    )
    val badgeEdge by animateColorAsState(
        if (badgeHighlighted) badgeColor.copy(alpha = 0.34f) else Color.Transparent,
        label = "ctrlBadgeEdge",
    )
    val iconTint by animateColorAsState(
        if (badgeHighlighted) badgeColor else Brand.text,
        label = "ctrlBadgeTint",
    )
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 58.dp)
            .clip(MaterialTheme.shapes.small)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier.size(36.dp).clip(badgeShape).background(badgeFill).border(1.dp, badgeEdge, badgeShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, tint = iconTint, modifier = Modifier.size(20.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Brand.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = subtitleColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        trailing?.invoke()
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Brand.faint, modifier = Modifier.size(20.dp))
    }
}

// ---------------------------------------------------------------------------------------------- hero

@Composable
internal fun VehicleReportRow(label: String, onRefresh: () -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), color = Brand.muted, fontSize = 13.sp)
        VehicleReadButton(onRefresh)
    }
}

@Composable
internal fun VehicleReadButton(onRefresh: () -> Unit, enabled: Boolean = true) {
    IconButton(onClick = onRefresh, enabled = enabled) {
        Icon(Icons.Filled.Refresh, stringResource(R.string.ctrl_refresh), Modifier.size(18.dp), tint = Brand.muted)
    }
}

@Composable
private fun StudioHeroCard(s: StudioHomeState, onChargeLimit: (Int) -> Unit, onCharge: () -> Unit, onRefresh: () -> Unit) {
    val dash = stringResource(R.string.vehicle_dash)
    var previewLimit by remember { mutableStateOf<Int?>(null) }
    var rotated by rememberSaveable(s.heroPack) { mutableStateOf(false) }
    val ambientTarget = when {
        s.charging -> Brand.neon
        s.acOn == true && s.acHeating -> Brand.energy
        s.acOn == true -> Brand.accent
        else -> lerp(Color(0xFF96ACC4), s.paint.color, 0.55f)
    }
    val ambientGlow by animateColorAsState(ambientTarget, tween(600), label = "studioStageGlow")

    Column(Modifier.fillMaxWidth()) {
        val motionStatus = when {
            s.charging -> stringResource(R.string.vehicle_charging)
            s.driving -> stringResource(R.string.vehicle_driving)
            s.hasDriveStatus -> stringResource(R.string.vehicle_state_parked)
            else -> null
        }
        var expanded by rememberSaveable(s.heroPack) { mutableStateOf(false) }
        val battery = s.soc?.let { stringResource(R.string.vehicle_pct, fmt(it)) } ?: dash
        val range = s.range ?: dash
        val summary = stringResource(R.string.design_energy_summary, battery, range)
        val dot = stringResource(R.string.vehicle_join_dot)
        val reportText = listOfNotNull(motionStatus, if (expanded) s.detailedStatus else s.statusLine).joinToString(dot)

        Column(
            Modifier.fillMaxWidth()
                .clip(MaterialTheme.shapes.small)
                .clickable(
                    role = Role.Button,
                    onClickLabel = stringResource(R.string.vehicle_charge_limit_target),
                ) { expanded = !expanded },
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(
                    Modifier.weight(1f)
                        .heightIn(min = 48.dp)
                        .semantics(mergeDescendants = true) { contentDescription = summary }
                        .padding(vertical = 2.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        BatteryGlyph(s.soc, if (s.charging) Brand.good else Brand.muted)
                        Text(battery, color = Brand.text, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                        Text(range, color = Brand.muted, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Icon(
                            if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                            null, tint = Brand.faint, modifier = Modifier.size(18.dp),
                        )
                    }
                    if (reportText.isNotBlank()) {
                        Text(
                            reportText, color = Brand.muted, fontSize = 12.5.sp,
                            maxLines = if (expanded) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                VehicleReadButton(onRefresh)
            }

            AnimatedVisibility(
                visible = !expanded && s.pendingChargeLimit == null && s.soc != null,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                SlimSocBar(
                    soc = s.soc,
                    limitPct = s.chargeLimitPct,
                    charging = s.charging,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 2.dp),
                )
            }
        }

        AnimatedVisibility(
            visible = expanded || s.pendingChargeLimit != null,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            val limitLabel = s.pendingChargeLimit?.let { stringResource(R.string.vehicle_charge_limit_pending, it) }
                ?: chargeLimitLabel(previewLimit?.toFloat() ?: s.chargeLimitPct)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                ChargeLimitBar(
                    s.soc, s.chargeLimitPct, s.charging, Modifier.weight(1f),
                    enabled = s.pendingChargeLimit == null, onPreview = { previewLimit = it },
                    compact = true, onLimit = onChargeLimit,
                )
                Row(
                    Modifier.weight(0.48f).heightIn(min = 48.dp).clip(MaterialTheme.shapes.small)
                        .clickable(role = Role.Button, onClick = onCharge).padding(start = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp, Alignment.End),
                ) {
                    Text(limitLabel, fontSize = 12.5.sp, textAlign = TextAlign.End, modifier = Modifier.weight(1f, fill = false),
                        color = if (previewLimit != null) Brand.accent else Brand.muted)
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Brand.muted, modifier = Modifier.size(16.dp))
                }
            }
        }

        Box(Modifier.fillMaxWidth()) {
            if (Brand.isDark) {
                Canvas(Modifier.matchParentSize()) {
                    val rx = size.width * 0.52f
                    val ry = size.height * 0.56f
                    val cx = size.width * 0.5f
                    val cy = size.height * 0.52f
                    if (rx > 0f && ry > 0f) {
                        drawCircle(
                            brush = Brush.radialGradient(
                                0f to ambientGlow.copy(alpha = 0.14f),
                                0.55f to ambientGlow.copy(alpha = 0.05f),
                                1f to Color.Transparent,
                                center = Offset(cx, cy),
                                radius = maxOf(rx, ry),
                            ),
                            radius = maxOf(rx, ry),
                            center = Offset(cx, cy),
                        )
                    }
                }
            }
            when {
                s.loading -> Box(Modifier.fillMaxWidth().aspectRatio(2f), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(30.dp), color = Brand.muted, strokeWidth = 3.dp)
                }
                s.heroPack != null -> Hero3d(
                    s.heroPack, s.paint.color, s.heroStatus, s.heroFx,
                    showRotationHint = !rotated, onRotate = { rotated = true },
                    displayScale = if (s.model.key == "009" && !s.heroPack.endsWith("/orbit")) 1.10f else 1f,
                    ambientColor = ambientGlow,
                )
                else -> {
                    StaticVehicleArtwork(s.model, Modifier.fillMaxWidth().padding(horizontal = 6.dp).aspectRatio(2f))
                }
            }
            if (s.driving) HeroSpeedBadge(s.speed, s.speedUnit, Modifier.align(Alignment.TopEnd).padding(end = 16.dp))
        }

        if (s.charging) {
            ChargingStrip(s.powerKw, s.phases, s.chargeAmps, s.chargeVolts, s.timeToFullMin, s.chargeLimitPct)
        }
    }
}

@Composable
private fun SlimSocBar(soc: Float?, limitPct: Float?, charging: Boolean, modifier: Modifier = Modifier) {
    val track = if (Brand.isDark) Brand.line.copy(alpha = 0.65f) else Brand.surface2
    val startColor = if (charging) Brand.good else Brand.accent
    val endColor = if (charging) Brand.neon else Brand.good
    val tickColor = Brand.text.copy(alpha = 0.85f)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Canvas(modifier.height(10.dp)) {
        val barH = 4.5.dp.toPx()
        val y = (size.height - barH) / 2f
        val r = CornerRadius(barH / 2f)
        drawRoundRect(track, topLeft = Offset(0f, y), size = Size(size.width, barH), cornerRadius = r)
        val f = ((soc ?: 0f) / 100f).coerceIn(0f, 1f)
        if (f > 0f) {
            val fillW = size.width * f
            val left = if (rtl) size.width - fillW else 0f
            val brush = Brush.horizontalGradient(
                colors = if (rtl) listOf(endColor, startColor) else listOf(startColor, endColor),
                startX = left, endX = left + fillW,
            )
            drawRoundRect(brush, topLeft = Offset(left, y), size = Size(fillW, barH), cornerRadius = r)
        }
        if (limitPct != null) {
            val lf = (limitPct / 100f).coerceIn(0f, 1f)
            val tickW = 2.dp.toPx()
            val tx = (if (rtl) size.width * (1f - lf) else size.width * lf)
                .coerceIn(tickW / 2f, size.width - tickW / 2f)
            drawRoundRect(
                tickColor,
                topLeft = Offset(tx - tickW / 2f, 0f),
                size = Size(tickW, size.height),
                cornerRadius = CornerRadius(tickW / 2f),
            )
        }
    }
}

@Composable
private fun BatteryGlyph(percent: Float?, color: Color) {
    Canvas(Modifier.size(width = 24.dp, height = 13.dp)) {
        val edge = 1.4.dp.toPx()
        val width = size.width - 3.dp.toPx()
        val radius = CornerRadius(2.dp.toPx())
        drawRoundRect(color, Offset(edge / 2, edge / 2), Size(width - edge, size.height - edge),
            radius, style = Stroke(edge))
        drawRoundRect(color, Offset(width, size.height * .32f), Size(2.dp.toPx(), size.height * .36f), radius)
        val inset = 2.5.dp.toPx()
        val fraction = (percent ?: 0f).coerceIn(0f, 100f) / 100f
        if (fraction > 0f) drawRoundRect(color, Offset(inset, inset),
            Size((width - 2 * inset) * fraction, size.height - 2 * inset), CornerRadius(1.dp.toPx()))
    }
}

/**
 * Live charging figures: power (with the phase count), current and voltage, and the time left. Each cell shows
 * only when the car reports that figure, and the cells share the width evenly.
 */
@Composable
internal fun ChargingStrip(
    powerKw: Double?, phaseCount: Int?, chargeAmps: Int?, chargeVolts: Int?, timeToFullMin: Int?, limitPct: Float?,
    modifier: Modifier = Modifier,
) {
    val power = powerKw?.takeIf { it > 0.0 }?.let { stringResource(R.string.vehicle_charge_power_kw, fmt1(it)) }
    val phases = phaseCount?.let { stringResource(R.string.vehicle_charge_phases, it) }
    val amps = chargeAmps?.let { stringResource(R.string.vehicle_amps, it) }
    val volts = chargeVolts?.let { stringResource(R.string.vehicle_volts, it.toString()) }
    val left = chargeCountdown(timeToFullMin)
    val powerLabel = stringResource(R.string.vehicle_charge_stat_power)
    val currentLabel = stringResource(R.string.vehicle_charge_stat_current)
    val leftLabel = stringResource(R.string.vehicle_charge_stat_full_in)
    val limit = limitPct?.let { chargeLimitLabel(it) }
    val cells = buildList<Triple<String, String, String?>> {
        if (power != null) add(Triple(powerLabel, power, phases))
        if (amps != null || volts != null) add(Triple(currentLabel, amps ?: volts!!, volts.takeIf { amps != null }))
        if (left != null) add(Triple(leftLabel, left, limit))
    }
    if (cells.isEmpty()) return
    val shape = MaterialTheme.shapes.small
    Row(
        modifier.fillMaxWidth().height(IntrinsicSize.Min).clip(shape).background(Brand.tint(Brand.energy)).border(1.dp, Brand.energy.copy(alpha = 0.55f), shape)
            .semantics(mergeDescendants = true) {}.padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        cells.forEachIndexed { i, (label, value, sub) ->
            if (i > 0) Box(Modifier.width(1.dp).fillMaxHeight().padding(vertical = 4.dp).background(Brand.energy.copy(alpha = 0.35f)))
            Column(Modifier.weight(1f).padding(horizontal = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    if (i == 0) Icon(Icons.Filled.Bolt, null, tint = Brand.energy, modifier = Modifier.size(13.dp))
                    Text(label, fontSize = 11.5.sp, color = Brand.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                AutoSizeText(value, color = Brand.text, maxFontSize = 19.sp, minFontSize = 12.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.fillMaxWidth())
                if (sub != null) AutoSizeText(sub, color = Brand.muted, maxFontSize = 11.5.sp, minFontSize = 9.sp, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun chargeLimitLabel(percent: Float?): String =
    stringResource(R.string.vehicle_charge_limit_reported, chargeLimitValue(percent))

/** Lowest charge limit the car accepts, and the step the handle snaps to. */
private const val LIMIT_MIN = 50
private const val LIMIT_STEP = 5

/**
 * The state-of-charge bar with the charge limit as a handle on it. Dragging the handle moves the limit between
 * 50 % and 100 % in steps of 5; [onLimit] fires once, when it is let go at a new value. A drag only starts on
 * the handle, so a swipe elsewhere on the bar does nothing. Screen readers get it as a slider.
 */
@Composable
internal fun ChargeLimitBar(
    soc: Float?, limitPct: Float?, charging: Boolean, modifier: Modifier = Modifier,
    enabled: Boolean = true, onPreview: (Int?) -> Unit = {}, compact: Boolean = false, onLimit: (Int) -> Unit,
) {
    var dragPct by remember { mutableStateOf<Int?>(null) }
    val shown = dragPct?.toFloat() ?: limitPct
    val current by rememberUpdatedState(limitPct)
    val preview by rememberUpdatedState(onPreview)
    val commit by rememberUpdatedState(onLimit)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val insetPx = with(density) { 10.dp.toPx() }            // half the handle, so it stays inside at 100 %
    var widthPx by remember { mutableIntStateOf(0) }
    fun xOf(pct: Float): Float {
        val span = (widthPx - 2 * insetPx).coerceAtLeast(1f)
        val f = (pct / 100f).coerceIn(0f, 1f)
        return insetPx + span * (if (rtl) 1f - f else f)
    }
    fun pctAt(x: Float): Int {
        val span = (widthPx - 2 * insetPx).coerceAtLeast(1f)
        val f = ((x - insetPx) / span).coerceIn(0f, 1f).let { if (rtl) 1f - it else it }
        return ((f * 100f / LIMIT_STEP).roundToInt() * LIMIT_STEP).coerceIn(LIMIT_MIN, 100)
    }
    val label = stringResource(R.string.vehicle_charge_limit_target)
    val valueText = chargeLimitValue(shown)
    val fill = if (charging) Brand.neon else Brand.text
    val track = if (compact || Brand.isDark) Brand.line else Brand.surface
    val handle = if (compact) Brand.text else Brand.accent
    val handleEdge = Brand.heroCard
    val floor = Brand.faint
    val dragging = dragPct != null

    Box(
        modifier.fillMaxWidth().height(48.dp).onSizeChanged { widthPx = it.width }
            .semantics {
                contentDescription = label
                stateDescription = valueText
                if (shown != null) {
                    progressBarRangeInfo = ProgressBarRangeInfo(shown, 0f..100f)
                }
                if (enabled) setProgress { v ->
                    val p = ((v / LIMIT_STEP).roundToInt() * LIMIT_STEP).coerceIn(LIMIT_MIN, 100)
                    commit(p)
                    true
                }
            }
            .pointerInput(rtl, enabled) {
                if (!enabled) return@pointerInput
                var active = false
                detectHorizontalDragGestures(
                    onDragStart = { at ->
                        val confirmed = current
                        active = confirmed == null || kotlin.math.abs(at.x - xOf(confirmed)) <= 36.dp.toPx()
                        if (active) {
                            val target = confirmed?.let { pctAt(xOf(it)) } ?: pctAt(at.x)
                            dragPct = target
                            preview(target)
                        }
                    },
                    onDragEnd = {
                        val p = dragPct
                        if (active && p != null) commit(p)
                        active = false; dragPct = null; preview(null)
                    },
                    onDragCancel = { active = false; dragPct = null; preview(null) },
                ) { change, _ ->
                    if (active) {
                        change.consume()
                        val p = pctAt(change.position.x)
                        if (p != dragPct) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        dragPct = p
                        preview(p)
                    }
                }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val h = (if (compact) 5.dp else 8.dp).toPx()
            val y = (size.height - h) / 2f
            val r = CornerRadius(h / 2f)
            val left = insetPx
            val span = size.width - 2 * insetPx
            drawRoundRect(track, topLeft = Offset(left, y), size = Size(span, h), cornerRadius = r)
            val f = ((soc ?: 0f) / 100f).coerceIn(0f, 1f)
            if (f > 0f) drawRoundRect(fill, topLeft = Offset(if (rtl) left + span * (1f - f) else left, y), size = Size(span * f, h), cornerRadius = r)
            // The lowest limit that can be set.
            if (!compact) {
                drawCircle(floor, radius = 1.5.dp.toPx(), center = Offset(xOf(LIMIT_MIN.toFloat()), y + h + 5.dp.toPx()))
            }
            // The handle: a pill standing across the bar, a little larger while it is held.
            val hw = (when {
                dragging -> 16.dp
                compact -> 4.dp
                else -> 12.dp
            }).toPx()
            val hh = (when {
                dragging -> 30.dp
                compact -> 16.dp
                else -> 24.dp
            }).toPx()
            if (shown != null) {
                val cx = xOf(shown)
                val edge = 2.5.dp.toPx()
                drawRoundRect(handleEdge, topLeft = Offset(cx - hw / 2 - edge, (size.height - hh) / 2 - edge),
                    size = Size(hw + 2 * edge, hh + 2 * edge), cornerRadius = CornerRadius((hw + 2 * edge) / 2))
                drawRoundRect(handle, topLeft = Offset(cx - hw / 2, (size.height - hh) / 2), size = Size(hw, hh), cornerRadius = CornerRadius(hw / 2))
            }
        }
        if (dragging && shown != null) {
            // The value rides above the handle while it is held.
            val bubble = with(density) { 52.dp.toPx() }
            Box(
                Modifier.offset { IntOffset((xOf(shown) - bubble / 2).roundToInt().coerceIn(0, (widthPx - bubble.toInt()).coerceAtLeast(0)), (-26).dp.roundToPx()) }
                    .size(width = 52.dp, height = 26.dp).clip(RoundedCornerShape(13.dp)).background(Brand.accent),
                contentAlignment = Alignment.Center,
            ) { Text(valueText, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Brand.onAccent, maxLines = 1) }
        }
    }
}

// ------------------------------------------------------------------------------------------ slide to lock

/**
 * Lock / unlock by dragging the thumb to the far end, so a stray tap in a pocket cannot open the car. The thumb
 * shows a spinner from the moment the command goes out until the car reports the new state (or a timeout).
 * Screen readers get it as a switch with a normal activate action.
 */
@Composable
internal fun SlideToLock(locked: Boolean, busy: Boolean, onToggle: () -> Unit) {
    val commandOut by rememberUpdatedState(busy)
    val shape = MaterialTheme.shapes.small
    val track = if (locked) Brand.surface2 else Brand.tint(Brand.energy)
    val on = Brand.text
    val edge = if (locked) Color.Transparent else Brand.energy
    val thumb = if (locked) Brand.lockThumb else Brand.energy
    val onThumb = if (locked) Brand.onLockThumb else Brand.onEnergy
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val thumbPx = with(density) { 46.dp.toPx() }
    val padPx = with(density) { 5.dp.toPx() }
    var widthPx by remember { mutableIntStateOf(0) }
    val travel = (widthPx - thumbPx - 2 * padPx).coerceAtLeast(1f)
    val drag = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    LaunchedEffect(locked) { drag.snapTo(0f) }
    val cd = stringResource(if (locked) R.string.vehicle_lock_slider_cd_locked else R.string.vehicle_lock_slider_cd_unlocked)
    val actionLabel = stringResource(if (locked) R.string.vehicle_unlock else R.string.vehicle_lock)

    Box(
        Modifier.fillMaxWidth().height(56.dp).clip(shape).background(track)
            .border(1.dp, edge, shape)
            .onSizeChanged { widthPx = it.width }
            .semantics(mergeDescendants = true) {
                role = Role.Switch
                contentDescription = cd
                onClick(actionLabel) { if (!commandOut) onToggle(); true }
            }
            .pointerInput(locked, travel, rtl) {
                detectHorizontalDragGestures(
                    onDragEnd = {
                        if (drag.value >= travel * 0.72f && !commandOut) {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onToggle()
                        }
                        scope.launch { drag.animateTo(0f) }
                    },
                    onDragCancel = { scope.launch { drag.animateTo(0f) } },
                ) { change, dx ->
                    change.consume()
                    val d = if (rtl) -dx else dx
                    scope.launch { drag.snapTo((drag.value + d).coerceIn(0f, travel)) }
                }
            },
    ) {
        val progress = (drag.value / travel).coerceIn(0f, 1f)
        Row(
            Modifier.fillMaxSize().padding(start = 63.dp, end = 14.dp).alpha(1f - progress * 0.85f),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(stringResource(if (locked) R.string.vehicle_status_locked else R.string.vehicle_status_unlocked),
                fontFamily = Brand.display, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = on, maxLines = 1, softWrap = false)
            // The hint takes what is left and gives way first when space is short.
            Text(stringResource(if (locked) R.string.vehicle_slide_to_unlock else R.string.vehicle_slide_to_lock),
                fontSize = 13.sp, color = on.copy(alpha = 0.72f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.End, modifier = Modifier.weight(1f))
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Brand.muted,
                modifier = Modifier.size(18.dp))
        }
        Box(
            Modifier.align(Alignment.CenterStart).padding(horizontal = 5.dp)
                .offset { IntOffset((if (rtl) -drag.value else drag.value).roundToInt(), 0) }
                .size(46.dp).clip(shape).background(thumb),
            contentAlignment = Alignment.Center,
        ) {
            if (busy) CircularProgressIndicator(Modifier.size(22.dp), color = onThumb, strokeWidth = 2.5.dp)
            else Icon(if (locked) Icons.Filled.Lock else Icons.Filled.LockOpen, null, tint = onThumb, modifier = Modifier.size(24.dp))
        }
    }
}

// ------------------------------------------------------------------------------------------------ tiles

@Composable
private fun SmallTile(icon: ImageVector, label: String, active: Boolean, wide: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = MaterialTheme.shapes.small
    val tint = if (active) Brand.accent else Brand.text
    if (wide) {
        // Half the row or more to itself: icon and label side by side.
        Row(
            modifier.heightIn(min = 60.dp)
                .cardSurface(fill = if (active) Brand.tint(Brand.accent) else Brand.surface)
                .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(icon, null, tint = tint, modifier = Modifier.size(20.dp))
            AutoSizeText(label, color = tint, maxFontSize = 14.sp, minFontSize = 10.sp, fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Start, modifier = Modifier.weight(1f))
        }
        return
    }
    Column(
        modifier.heightIn(min = 64.dp)
            .cardSurface(fill = if (active) Brand.tint(Brand.accent) else Brand.surface)
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically),
    ) {
        Icon(icon, null, tint = if (active) Brand.accent else Brand.text, modifier = Modifier.size(20.dp))
        AutoSizeText(label, color = if (active) Brand.accent else Brand.text, maxFontSize = 11.5.sp, minFontSize = 9.sp,
            fontWeight = FontWeight.SemiBold, modifier = Modifier.fillMaxWidth())
    }
}

// ------------------------------------------------------------------------------------------- health card

@Composable
private fun StudioHealthCard(s: StudioHomeState) {
    val dash = stringResource(R.string.vehicle_dash)
    StudioCard(spacing = 16.dp) {
        Text(stringResource(R.string.vehicle_tyre_pressure, Units.pressureSuffix(s.pressureUnit)), fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold, color = Brand.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        TyreDiagram(s)
        StudioDivider()
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Fact(stringResource(R.string.vehicle_stat_odometer), s.odometer ?: dash, Brand.text, Modifier.weight(1f))
            // 12 V rests around 12.4-12.8 V; under about 11.9 V a weak auxiliary battery can leave the car unable to wake.
            Fact(stringResource(R.string.vehicle_stat_12v),
                s.lowVoltage?.let { stringResource(R.string.vehicle_volts, "%.1f".format(it)) } ?: dash,
                when { s.lowVoltage == null -> Brand.text; s.lowVoltage < 11.9 -> Brand.energy; else -> Brand.good }, Modifier.weight(1f))
            Fact(stringResource(R.string.vehicle_stat_service_in), s.serviceDistance ?: s.serviceTime ?: dash, Brand.text, Modifier.weight(1f),
                sub = s.serviceTime.takeIf { s.serviceDistance != null })
        }
    }
}

@Composable
private fun Fact(label: String, value: String, color: Color, modifier: Modifier = Modifier, sub: String? = null) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(label, fontSize = 12.sp, color = Brand.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        AutoSizeText(value, color = color, maxFontSize = 16.sp, minFontSize = 11.sp, fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Start, modifier = Modifier.fillMaxWidth())
        if (sub != null) Text(sub, fontSize = 12.sp, color = Brand.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * The car from above with a pressure beside each wheel. Left and right belong to the car, so the picture is
 * laid out left-to-right in every language.
 */
@Composable
private fun TyreDiagram(s: StudioHomeState) {
    fun low(i: Int) = s.tyresKpa.getOrNull(i)?.toDoubleOrNull()?.let { it < 220.0 } ?: false      // under about 2.2 bar
    val warns = List(4) { low(it) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val modelKey = s.model.key.takeUnless { s.loading }
    val paint = s.paint.color
    var overhead by remember(context, modelKey, paint) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(context, modelKey, paint) {
        if (modelKey != null) overhead = Hero3dAssets.overhead(context, modelKey, paint)
    }
    val trim = Brand.faint
    val lowColor = Brand.energy
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            Column(Modifier.weight(1f).fillMaxHeight().padding(vertical = 12.dp), verticalArrangement = Arrangement.SpaceBetween) {
                TyreValue(s, 0, stringResource(R.string.vehicle_pos_front_l), TextAlign.Right)
                TyreValue(s, 2, stringResource(R.string.vehicle_pos_rear_l), TextAlign.Right)
            }
            Canvas(Modifier.size(width = 78.dp, height = 156.dp)) {
                val w = size.width
                val h = size.height
                val image = overhead
                if (image != null) {
                    val scale = minOf(w / image.width, h / image.height)
                    val width = (image.width * scale).roundToInt()
                    val height = (image.height * scale).roundToInt()
                    drawImage(image, dstOffset = IntOffset(((w - width) / 2).roundToInt(), ((h - height) / 2).roundToInt()),
                        dstSize = IntSize(width, height))
                } else {
                    drawTyreSchematic(modelKey, paint, trim)
                }
                val mark = 3.dp.toPx()
                warns.forEachIndexed { index, warn ->
                    if (warn) drawRoundRect(lowColor,
                        topLeft = Offset(if (index % 2 == 0) 0f else w - mark, h * if (index < 2) .16f else .71f),
                        size = Size(mark, h * .13f), cornerRadius = CornerRadius(mark / 2))
                }
            }
            Column(Modifier.weight(1f).fillMaxHeight().padding(vertical = 12.dp), verticalArrangement = Arrangement.SpaceBetween) {
                TyreValue(s, 1, stringResource(R.string.vehicle_pos_front_r), TextAlign.Left)
                TyreValue(s, 3, stringResource(R.string.vehicle_pos_rear_r), TextAlign.Left)
            }
        }
    }
}

/** A symmetric plan view for cars whose image pack has no roof render. */
internal fun DrawScope.drawTyreSchematic(model: String?, paint: Color, trim: Color) {
    val longRoof = model == "001" || model == "7GT"
    val w = size.width
    val h = size.height
    val shoulder = when (model) {
        "X" -> .10f
        "9X" -> .08f
        else -> .12f
    }
    val nose = if (longRoof) .12f else .07f
    val windscreen = if (longRoof) .25f else .18f
    val rearGlass = if (longRoof) .73f else .80f
    val shell = Path().apply {
        moveTo(.5f * w, .025f * h)
        cubicTo(.75f * w, .025f * h, (1 - shoulder) * w, nose * h, (1 - shoulder) * w, .25f * h)
        lineTo((1 - shoulder) * w, .82f * h)
        cubicTo((1 - shoulder) * w, .95f * h, .78f * w, .975f * h, .5f * w, .975f * h)
        cubicTo(.22f * w, .975f * h, shoulder * w, .95f * h, shoulder * w, .82f * h)
        lineTo(shoulder * w, .25f * h)
        cubicTo(shoulder * w, nose * h, .25f * w, .025f * h, .5f * w, .025f * h)
        close()
    }
    val shoulderLight = lerp(paint, Color.White, .23f)
    val flank = lerp(paint, Color.Black, .30f)
    val glass = Color(0xff26323a)
    val mirrorWidth = .10f * w
    for (x in listOf((shoulder - .055f) * w, (1 - shoulder + .055f) * w - mirrorWidth)) {
        drawRoundRect(shoulderLight, Offset(x, (windscreen + .10f) * h),
            Size(mirrorWidth, .038f * h), CornerRadius(.017f * h))
    }
    drawPath(shell, Brush.horizontalGradient(listOf(flank, shoulderLight, paint, shoulderLight, flank)))
    drawPath(shell, trim.copy(alpha = .65f), style = Stroke(.7.dp.toPx()))
    fun glazing(top: Float, bottom: Float, inset: Float): Path = Path().apply {
        moveTo(inset * w, (top + .018f) * h)
        quadraticTo(.5f * w, (top - .024f) * h, (1 - inset) * w, (top + .018f) * h)
        lineTo(.77f * w, bottom * h)
        quadraticTo(.5f * w, (bottom - .016f) * h, .23f * w, bottom * h)
        close()
    }
    drawPath(glazing(windscreen, windscreen + .13f, shoulder + .035f), glass)
    drawRoundRect(lerp(glass, Color.Black, .33f), Offset(.23f * w, (windscreen + .15f) * h),
        Size(.54f * w,(rearGlass - windscreen - .18f) * h), CornerRadius(.035f * w))
    drawPath(glazing(rearGlass, .89f, .21f), glass)
}

/** One wheel: its pressure as a bare number (the heading of the card carries the unit) over its position. */
@Composable
private fun TyreValue(s: StudioHomeState, i: Int, label: String, align: TextAlign) {
    val kpa = s.tyresKpa.getOrNull(i)?.toDoubleOrNull()
    val isLow = kpa != null && kpa < 220.0
    val number = kpa?.let {
        val v = Units.pressureValue(it, s.pressureUnit)
        if (s.pressureUnit.lowercase() in setOf("psi", "kpa")) "%.0f".format(v) else "%.1f".format(v)
    } ?: stringResource(R.string.vehicle_dash)
    Column(Modifier.fillMaxWidth()) {
        AutoSizeText(number, color = if (isLow) Brand.energy else Brand.text, maxFontSize = 22.sp, minFontSize = 13.sp,
            fontWeight = FontWeight.SemiBold, textAlign = align, modifier = Modifier.fillMaxWidth())
        Text(label, fontSize = 12.sp, color = if (isLow) Brand.energy else Brand.muted, textAlign = align, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth())
    }
}
