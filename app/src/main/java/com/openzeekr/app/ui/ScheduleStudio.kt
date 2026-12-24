package com.openzeekr.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openzeekr.app.R
import com.openzeekr.app.net.model.BookingTravelSetting
import com.openzeekr.app.ui.theme.Brand
import java.time.LocalTime

/*
 * The Schedule tab in the Studio look. Layout only: ScheduleScreen owns the state, the loading and every
 * command for both looks and hands them in here.
 */

internal class StudioScheduleState(
    val chargeLoading: Boolean,
    val chargeAvailable: Boolean,
    val chargeEnabled: Boolean,
    /** "HH:mm". */
    val chargeStart: String,
    val chargeEnd: String,
    val keepCharging: Boolean,
    val chargeSaving: Boolean,
    val chargePending: Boolean,
    val departuresLoading: Boolean,
    val departuresSaving: Boolean,
    val departureLimitReached: Boolean,
    val departures: List<BookingTravelSetting>,
    val showDepartures: Boolean,
)

internal class StudioScheduleActions(
    val onPickStart: () -> Unit,
    val onPickEnd: () -> Unit,
    val onChargeEnabled: (Boolean) -> Unit,
    val onKeepCharging: (Boolean) -> Unit,
    val onSaveCharge: () -> Unit,
    val onCancelCharge: () -> Unit,
    val onRetryCharge: () -> Unit,
    val onToggleDeparture: (BookingTravelSetting, Boolean) -> Unit,
    val onAddDeparture: () -> Unit,
    val onEditDeparture: (BookingTravelSetting) -> Unit,
)

@Composable
internal fun StudioSchedule(
    s: StudioScheduleState, a: StudioScheduleActions, modifier: Modifier, pendingNotice: @Composable () -> Unit,
) {
    var editingCharge by rememberSaveable { mutableStateOf(false) }
    StudioPage(modifier) {
        StudioPageHeader(stringResource(R.string.nav_tab_schedule))

        // Departure plans: one block per plan, then the way to add one.
        if (s.showDepartures) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            StudioCardTitle(stringResource(R.string.sched_departure_header))
            when {
                s.departuresLoading -> StudioCard { StudioLoadingRow() }
                s.departures.isEmpty() -> StudioCard {
                    Text(stringResource(R.string.sched_no_departures), fontSize = 13.sp, color = Brand.muted)
                }
                else -> StudioCard(padding = PaddingValues(horizontal = 14.dp, vertical = 4.dp), spacing = 4.dp) {
                    s.departures.forEachIndexed { idx, d ->
                        if (idx > 0) StudioDivider()
                        StudioDeparture(
                            departureView(d), enabled = !s.departuresSaving,
                            onToggle = { on -> a.onToggleDeparture(d, on) },
                            onEdit = { a.onEditDeparture(d) },
                        )
                    }
                }
            }
            pendingNotice()
            if (s.departureLimitReached) Text(stringResource(R.string.sched_departure_limit), color = Brand.muted, fontSize = 12.sp)
            StudioButton(
                stringResource(R.string.sched_add_departure), Modifier.fillMaxWidth(), StudioButtonStyle.Tonal, icon = Icons.Filled.Add,
                enabled = !s.departuresLoading && !s.departuresSaving && !s.departureLimitReached, onClick = a.onAddDeparture,
            )
        }

        // The overview stays compact until the charging editor is opened.
        StudioCard {
            StudioCardTitle(
                stringResource(R.string.sched_charging_header),
                if (editingCharge) stringResource(R.string.sched_charge_desc) else null,
            ) {
                if (!s.chargeLoading && s.chargeAvailable) StudioPill(
                    stringResource(if (s.chargeEnabled) R.string.vehicle_state_on else R.string.sec_off),
                    if (s.chargeEnabled) Brand.good else Brand.muted,
                )
            }
            if (s.chargeLoading) {
                StudioLoadingRow()
            } else if (!s.chargeAvailable) {
                ChargePlanRetry(a.onRetryCharge)
            } else {
                ChargingTimeline(s.chargeStart, s.chargeEnd, s.chargeEnabled)
                AnimatedVisibility(
                    visible = editingCharge,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut(),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TimeTile(stringResource(R.string.journey_csv_start), s.chargeStart.take(5), s.chargeEnabled, Modifier.weight(1f), !s.chargeSaving, a.onPickStart)
                            Icon(Icons.AutoMirrored.Filled.ArrowForward, null, tint = Brand.faint, modifier = Modifier.size(20.dp))
                            TimeTile(stringResource(R.string.journey_csv_end), s.chargeEnd.take(5), s.chargeEnabled, Modifier.weight(1f), !s.chargeSaving, a.onPickEnd)
                        }
                        StudioSwitchRow(stringResource(R.string.sched_studio_charge_switch), s.chargeEnabled,
                            enabled = !s.chargeSaving, onCheckedChange = a.onChargeEnabled)
                        StudioSwitchRow(stringResource(R.string.sched_keep_charging), s.keepCharging,
                            subtitle = stringResource(R.string.sched_keep_charging_desc),
                            enabled = !s.chargeSaving, onCheckedChange = a.onKeepCharging)
                        if (s.chargePending) ChargePlanPendingNote()
                        StudioButton(
                            stringResource(chargingScheduleAction(s.chargeSaving, s.chargePending)),
                            Modifier.fillMaxWidth(), busy = s.chargeSaving, onClick = a.onSaveCharge,
                        )
                        StudioButton(stringResource(R.string.sched_cancel), Modifier.fillMaxWidth(),
                            StudioButtonStyle.Outline, enabled = !s.chargeSaving) {
                            a.onCancelCharge()
                            editingCharge = false
                        }
                    }
                }
                if (!editingCharge) {
                    StudioDivider()
                    StudioNavRow(
                        stringResource(R.string.design_edit_charge_schedule),
                        subtitle = stringResource(R.string.design_charge_window, s.chargeStart.take(5), s.chargeEnd.take(5)),
                        onClick = { editingCharge = true },
                    )
                    if (s.chargePending) ChargePlanPendingNote()
                }
            }
        }

        Text(stringResource(R.string.design_schedule_vehicle_storage), color = Brand.muted, fontSize = 14.sp)
    }
}

/** The edit target and enable switch have independent touch targets. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StudioDeparture(v: DepartureView, enabled: Boolean, onToggle: (Boolean) -> Unit, onEdit: () -> Unit) {
    val warmUp = listOfNotNull(
        stringResource(R.string.vehicle_climate).takeIf { v.climate },
        stringResource(R.string.sched_seat_ventilation).takeIf { v.ventilation },
        stringResource(R.string.sched_seat_heating).takeIf { v.heating },
        stringResource(R.string.vehicle_wheel_heat).takeIf { v.steeringHeat },
        stringResource(R.string.sched_battery_maintenance).takeIf { v.batteryPreheat },
    ).joinToString(stringResource(R.string.sched_join_dot))
    val switchLabel = stringResource(R.string.design_enable_departure, v.name)
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier.weight(1f).heightIn(min = 68.dp).clip(MaterialTheme.shapes.small)
                .clickable(enabled = enabled, role = Role.Button, onClick = onEdit).padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            DisplayFigure(v.time, if (v.enabled) Brand.text else Brand.muted, 24.sp, 14.sp, Modifier.weight(0.62f))
            Column(Modifier.weight(1.38f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(v.name, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, color = Brand.text)
                if (v.days.isEmpty()) {
                    Text(
                        stringResource(if (v.recurring) R.string.sched_cycle else R.string.sched_once),
                        fontSize = 12.sp,
                        color = Brand.muted,
                    )
                } else {
                    val chipShape = RoundedCornerShape(6.dp)
                    val chipBg = if (v.enabled) Brand.tint(Brand.accent) else Brand.surface2
                    val chipText = if (v.enabled) Brand.accent else Brand.muted
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        v.days.forEach { day ->
                            Text(
                                day,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = chipText,
                                maxLines = 1,
                                modifier = Modifier.clip(chipShape).background(chipBg).padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
                if (warmUp.isNotEmpty()) Text(warmUp, fontSize = 12.sp, color = Brand.muted)
            }
        }
        Switch(
            checked = v.enabled, onCheckedChange = onToggle, enabled = enabled, colors = brandSwitchColors(),
            modifier = Modifier.semantics { contentDescription = switchLabel },
        )

    }
}

/** The highlighted portions are the selected daily charging window, including the midnight wrap, with a current-time marker. */
@Composable
private fun ChargingTimeline(start: String, end: String, enabled: Boolean) {
    val from = chargingDayFraction(start) ?: return
    val to = chargingDayFraction(end) ?: return
    val nowFraction = LocalTime.now().toSecondOfDay() / 86_400f
    val track = Brand.surface3
    val tickColor = Brand.line
    val nowColor = Brand.text
    val fillBrush = if (enabled) {
        Brush.horizontalGradient(listOf(Brand.accent, Brand.good))
    } else {
        Brush.horizontalGradient(listOf(Brand.muted, Brand.muted))
    }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.clearAndSetSemantics {}) {
            Canvas(Modifier.fillMaxWidth().height(12.dp)) {
                val barH = 8.dp.toPx()
                val y = (size.height - barH) / 2f
                val radius = CornerRadius(barH / 2f)
                drawRoundRect(track, Offset(0f, y), Size(size.width, barH), radius)
                // Quarter-day divider ticks (06, 12, 18)
                listOf(0.25f, 0.50f, 0.75f).forEach { q ->
                    val x = size.width * q
                    drawLine(tickColor.copy(alpha = 0.55f), Offset(x, y), Offset(x, y + barH), strokeWidth = 1.dp.toPx())
                }
                fun drawWindow(first: Float, last: Float) {
                    if (last > first) drawRoundRect(fillBrush, Offset(first * size.width, y),
                        Size((last - first) * size.width, barH), radius)
                }
                if (to < from) {
                    drawWindow(0f, to)
                    drawWindow(from, 1f)
                } else {
                    drawWindow(from, to)
                }
                // Live current-time marker
                val nx = (size.width * nowFraction).coerceIn(3.dp.toPx(), size.width - 3.dp.toPx())
                drawCircle(Brand.bg, radius = 4.5.dp.toPx(), center = Offset(nx, size.height / 2f))
                drawCircle(nowColor, radius = 3.dp.toPx(), center = Offset(nx, size.height / 2f))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                listOf("00", "06", "12", "18", "24").forEach { Text(it, fontSize = 11.sp, color = Brand.muted) }
            }
        }
    }
}

private fun chargingDayFraction(time: String): Float? =
    runCatching { LocalTime.parse(time).toSecondOfDay() / 86_400f }.getOrNull()

/** A tappable time: a small label over the time in the display face. Opens the time picker. */
@Composable
private fun TimeTile(label: String, time: String, lit: Boolean, modifier: Modifier, enabled: Boolean, onClick: () -> Unit) {
    Column(
        modifier.heightIn(min = 76.dp).clip(MaterialTheme.shapes.small).background(Brand.surface2)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
    ) {
        Text(label, fontSize = 12.sp, color = Brand.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        DisplayFigure(time, if (lit) Brand.text else Brand.muted, 30.sp, 16.sp, Modifier.fillMaxWidth())
    }
}

/** A single-line figure in the display face that shrinks to the width it is given. */
@Composable
private fun DisplayFigure(text: String, color: Color, maxFontSize: TextUnit, minFontSize: TextUnit, modifier: Modifier = Modifier) {
    CompositionLocalProvider(LocalTextStyle provides LocalTextStyle.current.copy(fontFamily = Brand.display, lineHeight = TextUnit.Unspecified)) {
        AutoSizeText(text, color, maxFontSize, modifier, minFontSize, FontWeight.Bold, TextAlign.Start)
    }
}

@Composable
private fun StudioLoadingRow() {
    Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(Modifier.size(22.dp), color = Brand.accent, strokeWidth = 2.dp)
    }
}

// ------------------------------------------------------------------------------------- new departure

/** Studio layout for the shared departure editor. */
@Composable
internal fun StudioDepartureSheet(
    title: String, saveLabel: String,
    name: String, onName: (String) -> Unit,
    /** "HH:mm". */
    time: String, onPickTime: () -> Unit,
    cycle: Boolean, onCycle: (Boolean) -> Unit,
    /** Indexed by day - 1 (day 1 = Monday). */
    dayLabels: List<String>, days: List<Int>, onToggleDay: (Int) -> Unit,
    comfortFields: @Composable () -> Unit, deleteButton: @Composable () -> Unit,
    canSave: Boolean, onSave: () -> Unit, onDismiss: () -> Unit,
) {
    StudioSheet(onDismiss, title) {
        StudioTextField(name, onName, stringResource(R.string.sched_name))
        StudioRow(stringResource(R.string.sched_departure_time), onClick = onPickTime) {
            Text(time, fontFamily = Brand.display, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Brand.accent)
        }
        DepartureRepeatPicker(cycle, onCycle, dayLabels, days, onToggleDay)
        comfortFields()
        StudioButton(saveLabel, Modifier.fillMaxWidth(), enabled = canSave, onClick = onSave)
        StudioButton(stringResource(R.string.sched_cancel), Modifier.fillMaxWidth(), StudioButtonStyle.Outline, onClick = onDismiss)
        deleteButton()
    }
}

/** Both layouts share the Once/Cycle selector and the weekday picker. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DepartureRepeatPicker(
    cycle: Boolean,
    onCycle: (Boolean) -> Unit,
    dayLabels: List<String>,
    days: List<Int>,
    onToggleDay: (Int) -> Unit,
) {
    StudioSegmented(
        listOf(stringResource(R.string.sched_once), stringResource(R.string.sched_cycle)),
        selected = if (cycle) 1 else 0,
        onSelect = { onCycle(it == 1) },
    )
    if (cycle) {
        Text(stringResource(R.string.sched_repeat_on), fontSize = 12.5.sp, color = Brand.muted)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (day in 1..7) DayToggle(dayLabels[day - 1], day in days) { onToggleDay(day) }
        }
    }
}

/** One weekday of the repeat picker. On = an accent tint with its edge. */
@Composable
private fun DayToggle(label: String, on: Boolean, onToggle: () -> Unit) {
    val shape = MaterialTheme.shapes.small
    Box(
        Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp).clip(shape)
            .background(if (on) Brand.tint(Brand.accent) else Brand.surface2)
            .border(1.dp, if (on) Brand.accent else Color.Transparent, shape)
            .toggleable(value = on, role = Role.Checkbox, onValueChange = { onToggle() }).padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = if (on) Brand.accent else Brand.muted, maxLines = 1)
    }
}
