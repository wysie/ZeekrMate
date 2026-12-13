package com.openzeekr.app.ui

import android.app.TimePickerDialog
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.TextButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openzeekr.app.config.Units
import com.openzeekr.app.Deps
import com.openzeekr.app.R
import com.openzeekr.app.net.model.BookingTravelSetting
import com.openzeekr.app.net.model.ChargingPlanV1
import com.openzeekr.app.net.model.ChargingPlanV1Request
import com.openzeekr.app.net.model.DepartureCapabilities
import com.openzeekr.app.net.model.DeparturePreset
import com.openzeekr.app.net.model.DepartureSeat
import com.openzeekr.app.net.model.departureComfort
import com.openzeekr.app.net.model.MAX_DEPARTURE_TEMPERATURE
import com.openzeekr.app.net.model.MIN_DEPARTURE_TEMPERATURE
import com.openzeekr.app.net.model.departureDays
import com.openzeekr.app.net.model.departureTime
import com.openzeekr.app.net.model.isCycleDeparture
import com.openzeekr.app.net.model.prepareDepartureForWrite
import com.openzeekr.app.net.model.saveDepartureSchedule
import com.openzeekr.app.remote.CallResult
import com.openzeekr.app.ui.theme.Brand
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalTime
import java.util.Locale

private const val MAX_DEPARTURES = 5

/**
 * Scheduled charging + departure ("booking travel") — both stored car-side on the TSP
 * `ms-charge-manage` service (see [com.openzeekr.app.remote.ScheduleRepository]).
 *
 *  - Charging schedule: off-peak charge windows (serviceId "ZAZ"). A single wholesale
 *    setting (priority-to-SOC + a list of start/end windows) you edit and save.
 *  - Departure schedule: precondition-by-departure-time plans (serviceId "ZAO", CRUD via
 *    start/edit/stop). Each has a name, a departure time, an optional cycle, and comfort settings.
 *
 * Self-contained: expose [ScheduleScreen] and wire a nav entry in AppRoot (owned by the parent).
 */
@Composable
fun ScheduleScreen(deps: Deps, snackbar: (String) -> Unit, modifier: Modifier = Modifier) {
    val config by deps.config.config.collectAsState()
    key(config.vin) { VehicleSchedule(deps, config.vin, config.tempUnit, snackbar, modifier) }
}

@Composable
private fun VehicleSchedule(deps: Deps, vin: String, tempUnit: String, snackbar: (String) -> Unit, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val snapshot by deps.capabilities.state.collectAsState()
    val equipment = snapshot.forVehicle(vin).departure

    // Charging window draft and the latest confirmed plan for this car.
    var chargeEnabled by remember(vin) { mutableStateOf(false) }
    var chargeStart by remember(vin) { mutableStateOf("22:00") }
    var chargeEnd by remember(vin) { mutableStateOf("06:00") }
    var keepCharging by remember(vin) { mutableStateOf(false) }
    var confirmedChargePlan by remember(vin) { mutableStateOf<ChargingPlanV1?>(null) }
    var pendingChargePlan by remember(vin) { mutableStateOf<ChargingPlanV1Request?>(null) }
    var chargeLoading by remember(vin) { mutableStateOf(true) }
    var chargeSaving by remember(vin) { mutableStateOf(false) }

    // ---- departure schedule state ----
    val departures = remember { mutableStateListOf<BookingTravelSetting>() }
    var depLoading by remember { mutableStateOf(true) }
    var refreshNumber by remember { mutableStateOf(0) }
    var awaitingDeparture by remember { mutableStateOf(false) }
    var checkingDeparture by remember { mutableStateOf(false) }
    var pendingDeletion by remember(vin) { mutableStateOf<BookingTravelSetting?>(null) }
    var depSaving by remember { mutableStateOf(false) }
    var showDepartureEditor by remember { mutableStateOf(false) }
    var showDeparturePresets by remember { mutableStateOf(false) }
    var departurePreset by remember { mutableStateOf(DeparturePreset.CUSTOM) }
    var editingDeparture by remember { mutableStateOf<BookingTravelSetting?>(null) }
    var editorError by remember { mutableStateOf<String?>(null) }
    val departureLimitReached = departures.size >= MAX_DEPARTURES

    fun applyChargePlan(plan: ChargingPlanV1) {
        // Disabled windows may have no times or target. Cancel must restore the
        // values originally displayed, including any defaults, never the edited draft.
        confirmedChargePlan = plan
        chargeEnabled = plan.command?.trim().equals("start", ignoreCase = true)
        chargeStart = plan.startTime?.trim().orEmpty().ifEmpty { "22:00" }
        chargeEnd = plan.endTime?.trim().orEmpty().ifEmpty { "06:00" }
        keepCharging = plan.target?.trim() == "1"
    }

    suspend fun reloadCharge() {
        chargeLoading = true
        val result = deps.schedule.chargePlan(vin)
        if (deps.config.current().vin != vin) return
        when (result) {
            is CallResult.Ok -> applyChargePlan(result.value)
            is CallResult.Err -> snackbar(ctx.getString(R.string.sched_charge_load_failed, result.message))
        }
        chargeLoading = false
    }

    fun requestDepartureRefresh() {
        depLoading = true
        refreshNumber++
    }

    LaunchedEffect(Unit) {
        deps.capabilities.ensureLoaded()
        reloadCharge()
    }
    LaunchedEffect(equipment.supported, refreshNumber) {
        if (!equipment.supported) return@LaunchedEffect
        awaitingDeparture = deps.schedule.hasPendingDeparture(vin)
        checkingDeparture = awaitingDeparture
        suspend fun readList(refreshSession: Boolean) {
            when (val result = deps.schedule.departures(vin, refreshSession)) {
                is CallResult.Ok -> {
                    departures.clear()
                    departures.addAll(result.value)
                }
                is CallResult.Err -> if (!awaitingDeparture) {
                    snackbar(ctx.getString(R.string.sched_departures_load_failed, result.message))
                }
            }
            awaitingDeparture = deps.schedule.hasPendingDeparture(vin)
        }

        readList(refreshSession = true)
        depLoading = false
        if (awaitingDeparture) {
            checkingDeparture = true
            // The POST reserves a slot. Only read until the car lists it, including after tab re-entry.
            withTimeoutOrNull(30_000L) {
                while (awaitingDeparture) {
                    delay(2_000L)
                    readList(refreshSession = false)
                }
            }
        }
        checkingDeparture = false
    }

    val pendingNotice: @Composable () -> Unit = {
        if (awaitingDeparture) {
            Text(stringResource(if (checkingDeparture) R.string.sched_departure_waiting else R.string.sched_departure_still_pending),
                color = Brand.muted, fontSize = 13.sp)
            if (!checkingDeparture) {
                GhostButton(stringResource(R.string.sched_charge_check_again), enabled = !depLoading && !depSaving) {
                    requestDepartureRefresh()
                }
            }
        }
    }

    // ---- the commands, shared by both looks ----
    fun editCharge(change: () -> Unit) {
        if (chargeSaving || deps.config.current().vin != vin) return
        change()
        pendingChargePlan = null
    }

    fun saveCharge() {
        val previous = confirmedChargePlan ?: return
        if (chargeSaving || chargeLoading || deps.config.current().vin != vin) return
        chargeSaving = true
        val pending = pendingChargePlan
        scope.launch {
            val result = try {
                if (pending == null) {
                    deps.schedule.setChargePlan(vin, chargeEnabled, chargeStart, chargeEnd, keepCharging, previous)
                } else {
                    deps.schedule.checkChargePlan(vin, pending)
                }
            } finally {
                chargeSaving = false
            }
            if (deps.config.current().vin != vin) return@launch
            when (result) {
                is CallResult.Ok -> {
                    val confirmation = result.value
                    val plan = confirmation.confirmedPlan
                    pendingChargePlan = confirmation.request.takeIf { plan == null }
                    if (plan != null) {
                        applyChargePlan(plan)
                        snackbar(ctx.getString(R.string.sched_charge_saved))
                    }
                }
                is CallResult.Err -> snackbar(ctx.getString(
                    if (pending == null) R.string.sched_save_failed else R.string.sched_charge_load_failed,
                    result.message,
                ))
            }
        }
    }

    val chargeAction = chargingScheduleAction(chargeSaving, pendingChargePlan != null)

    fun toggleDeparture(d: BookingTravelSetting, on: Boolean) {
        if (depLoading || depSaving || deps.config.current().vin != vin ||
            !deps.capabilities.state.value.forVehicle(vin).departure.supported
        ) return
        val updated = d.copy(sts = if (on) 1 else 0).prepareDepartureForWrite()
        depSaving = true
        scope.launch {
            try {
                when (val r = deps.schedule.updateDeparture(vin, updated)) {
                    is CallResult.Ok -> {
                        if (deps.config.current().vin != vin) return@launch
                        snackbar(ctx.getString(if (r.value) if (on) R.string.result_trip_enabled else R.string.result_trip_disabled else R.string.result_unconfirmed))
                        requestDepartureRefresh()
                    }
                    is CallResult.Err -> snackbar(ctx.getString(R.string.sched_update_failed, r.message))
                }
            } finally {
                depSaving = false
            }
        }
    }

    fun deleteDeparture(d: BookingTravelSetting) {
        if (depLoading || depSaving || deps.config.current().vin != vin ||
            !deps.capabilities.state.value.forVehicle(vin).departure.supported
        ) return
        depSaving = true
        scope.launch {
            try {
                when (val r = deps.schedule.deleteDeparture(vin, d.prepareDepartureForWrite())) {
                    is CallResult.Ok -> {
                        if (deps.config.current().vin != vin) return@launch
                        if (r.value) showDepartureEditor = false
                        snackbar(ctx.getString(if (r.value) R.string.result_trip_deleted else R.string.result_unconfirmed))
                        requestDepartureRefresh()
                    }
                    is CallResult.Err -> {
                        val reason = ctx.getString(R.string.sched_delete_failed, r.message)
                        if (showDepartureEditor) editorError = reason else snackbar(reason)
                    }
                }
            } finally {
                depSaving = false
            }
        }
    }

    fun openDepartureEditor(setting: BookingTravelSetting?, preset: DeparturePreset = DeparturePreset.CUSTOM) {
        editingDeparture = setting
        departurePreset = preset
        editorError = null
        showDepartureEditor = true
    }

    if (Brand.isStudio) {
        // The Studio look: same state, same commands, same dialog; only the layout is different.
        StudioSchedule(
            StudioScheduleState(
                chargeLoading = chargeLoading, chargeAvailable = confirmedChargePlan != null, chargeEnabled = chargeEnabled, chargeStart = chargeStart, chargeEnd = chargeEnd,
                keepCharging = keepCharging, chargeSaving = chargeSaving, chargePending = pendingChargePlan != null,
                departuresLoading = depLoading, departuresSaving = depSaving,
                departureLimitReached = departureLimitReached, departures = departures,
                showDepartures = equipment.supported,
            ),
            StudioScheduleActions(
                onPickStart = { pickTime(ctx, chargeStart, withSeconds = false) { time -> editCharge { chargeStart = time } } },
                onPickEnd = { pickTime(ctx, chargeEnd, withSeconds = false) { time -> editCharge { chargeEnd = time } } },
                onChargeEnabled = { enabled -> editCharge { chargeEnabled = enabled } },
                onKeepCharging = { keep -> editCharge { keepCharging = keep } },
                onRetryCharge = { scope.launch { reloadCharge() } },
                onSaveCharge = { saveCharge() },
                onCancelCharge = { if (pendingChargePlan == null) confirmedChargePlan?.let(::applyChargePlan) },
                onToggleDeparture = { d, on -> toggleDeparture(d, on) },
                onAddDeparture = { showDeparturePresets = true },
                onEditDeparture = { openDepartureEditor(it) },
            ),
            modifier, pendingNotice,
        )
    } else Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // ============================ CHARGING ============================
        SectionHeader(stringResource(R.string.sched_charging_header))
        CockpitCard {
            Text(
                stringResource(R.string.sched_charge_desc),
                color = Brand.muted, fontSize = 12.sp,
            )
            if (chargeLoading) {
                LoadingRow()
            } else if (confirmedChargePlan == null) {
                ChargePlanRetry { scope.launch { reloadCharge() } }
            } else {
                // The single window: start → end + an on/off switch.
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Brand.surface2).padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(Icons.Filled.Bolt, null, tint = Brand.accent, modifier = Modifier.size(20.dp))
                    TimeChip(chargeStart, enabled = !chargeSaving) {
                        pickTime(ctx, chargeStart, withSeconds = false) { time -> editCharge { chargeStart = time } }
                    }
                    Text(stringResource(R.string.sched_time_arrow), color = Brand.muted)
                    TimeChip(chargeEnd, enabled = !chargeSaving) {
                        pickTime(ctx, chargeEnd, withSeconds = false) { time -> editCharge { chargeEnd = time } }
                    }
                    Spacer(Modifier.weight(1f))
                    Switch(checked = chargeEnabled, enabled = !chargeSaving,
                        onCheckedChange = { enabled -> editCharge { chargeEnabled = enabled } }, colors = brandSwitchColors(Brand.good))
                }
                // "Keep charging past end time" — stock: "Charging will continue, if limit is not reached at end time."
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.sched_keep_charging), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text(stringResource(R.string.sched_keep_charging_desc), color = Brand.muted, fontSize = 11.5.sp)
                    }
                    Switch(checked = keepCharging, enabled = !chargeSaving,
                        onCheckedChange = { keep -> editCharge { keepCharging = keep } }, colors = brandSwitchColors())
                }
                if (pendingChargePlan != null) ChargePlanPendingNote()
                PrimaryButton(stringResource(chargeAction), Modifier.fillMaxWidth(), enabled = !chargeSaving) { saveCharge() }
            }
        }

        // ============================ DEPARTURE ============================
        if (equipment.supported) {
            SectionHeader(stringResource(R.string.sched_departure_header))
            CockpitCard {
                Text(
                    stringResource(R.string.sched_departure_desc),
                    color = Brand.muted, fontSize = 12.sp,
                )
                if (depLoading) {
                    LoadingRow()
                } else if (departures.isEmpty()) {
                    EmptyRow(stringResource(R.string.sched_no_departures))
                } else {
                    departures.forEach { d ->
                        DepartureRow(
                            setting = d,
                            enabled = !depSaving,
                            onToggle = { on -> toggleDeparture(d, on) },
                            onEdit = { openDepartureEditor(d) },
                        )
                    }
                }
                pendingNotice()
                if (departureLimitReached) {
                    Text(stringResource(R.string.sched_departure_limit), color = Brand.muted, fontSize = 12.sp)
                }
                PrimaryButton(
                    stringResource(R.string.sched_add_departure), Modifier.fillMaxWidth(),
                    enabled = !depLoading && !depSaving && !departureLimitReached,
                ) { showDeparturePresets = true }
            }
        }

        Text(
            stringResource(R.string.sched_awake_note),
            color = Brand.faint, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
        )
        Spacer(Modifier.size(8.dp))
    }

    if (showDeparturePresets && equipment.supported) {
        DeparturePresetPicker(equipment, onDismiss = { showDeparturePresets = false }) { preset ->
            showDeparturePresets = false
            openDepartureEditor(null, preset)
        }
    }

    if (showDepartureEditor && equipment.supported) {
        DepartureEditor(
            ctx = ctx,
            tempUnit = tempUnit,
            existing = editingDeparture,
            preset = departurePreset,
            equipment = equipment,
            saving = depSaving,
            error = editorError,
            onDelete = { target -> pendingDeletion = target },
            onDismiss = { if (!depSaving) showDepartureEditor = false },
            onSave = { setting ->
                val editing = editingDeparture != null
                if (!depLoading && !depSaving && (editing || departures.size < MAX_DEPARTURES) &&
                    deps.config.current().vin == vin && deps.capabilities.state.value.forVehicle(vin).departure == equipment
                ) {
                    editorError = null
                    depSaving = true
                    scope.launch {
                        try {
                            val result = if (editing) {
                                deps.schedule.updateDeparture(vin, setting)
                            } else {
                                deps.schedule.createDeparture(vin, setting)
                            }
                            when (result) {
                                is CallResult.Ok -> {
                                    showDepartureEditor = false
                                    if (deps.config.current().vin != vin) return@launch
                                    snackbar(ctx.getString(if (result.value) R.string.result_trip_saved else R.string.result_unconfirmed))
                                    requestDepartureRefresh()
                                }
                                is CallResult.Err -> editorError = ctx.getString(
                                    if (editing) R.string.sched_update_failed else R.string.sched_create_failed,
                                    result.message,
                                )
                            }
                        } finally {
                            depSaving = false
                        }
                    }
                }
            },
        )
    }

    pendingDeletion?.takeIf { equipment.supported && it in departures }?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDeletion = null },
            title = { Text(stringResource(R.string.design_delete_departure, target.name.ifBlank { stringResource(R.string.sched_departure_default) })) },
            text = { Text(stringResource(R.string.design_delete_departure_body)) },
            confirmButton = {
                TextButton(
                    enabled = !depLoading && !depSaving, onClick = { pendingDeletion = null; deleteDeparture(target) },
                    colors = ButtonDefaults.textButtonColors(contentColor = Brand.crit),
                ) { Text(stringResource(R.string.sched_delete_cd)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeletion = null }) { Text(stringResource(R.string.nav_cancel)) }
            },
        )
    }
}

// ---------------------------------------------------------------- departure rows

/** What a departure plan shows, worked out once for both looks. */
internal class DepartureView(
    /** The plan's name, or the default one when it has none. */
    val name: String,
    /** "HH:mm", or the "no time" placeholder. */
    val time: String,
    /** Labels of the weekdays it repeats on, Monday first. Empty for a one-off plan. */
    val days: List<String>,
    val recurring: Boolean,
    val batteryPreheat: Boolean,
    val climate: Boolean,
    val ventilation: Boolean,
    val heating: Boolean,
    val steeringHeat: Boolean,
    val enabled: Boolean,
)

@Composable
internal fun departureView(setting: BookingTravelSetting): DepartureView {
    val dayLabels = dayLabels()
    val defaultName = stringResource(R.string.sched_departure_default)
    val noTime = stringResource(R.string.sched_time_none)
    val activeTimes = setting.cycleTimes.filter { it.sts == 1 && it.day in 1..7 }
    val rawTime = activeTimes.firstOrNull()?.time
        ?: setting.temporaryTime.ifBlank { "" }
    val time = if (rawTime.isBlank()) noTime else hhmm(rawTime)
    return DepartureView(
        name = setting.name.ifBlank { defaultName },
        time = time.take(5),
        days = activeTimes.map { it.day }.toSortedSet().map { dayLabels[it - 1] },
        recurring = setting.isCycleDeparture,
        batteryPreheat = setting.preHeatSts == 1,
        climate = setting.csSetting?.sts == 1,
        ventilation = setting.ventiSettings.any { it.sts == 1 },
        heating = setting.heatSettings.any { it.sts == 1 },
        steeringHeat = setting.whlSetting?.sts == 1,
        enabled = setting.sts == 1,
    )
}

@Composable
private fun DepartureRow(
    setting: BookingTravelSetting,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    onEdit: () -> Unit,
) {
    val v = departureView(setting)
    val preheatTag = stringResource(R.string.sched_preheat_tag)
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Brand.surface2).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(Icons.Filled.Schedule, null, tint = Brand.accent, modifier = Modifier.size(20.dp))
        Column(Modifier.weight(1f)) {
            Text(v.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(
                listOfNotNull(
                    v.time,
                    if (v.days.isNotEmpty()) v.days.joinToString("")
                    else stringResource(if (v.recurring) R.string.sched_cycle else R.string.sched_once),
                    stringResource(R.string.vehicle_climate).takeIf { v.climate },
                    stringResource(R.string.sched_seat_ventilation).takeIf { v.ventilation },
                    stringResource(R.string.sched_seat_heating).takeIf { v.heating },
                    stringResource(R.string.vehicle_wheel_heat).takeIf { v.steeringHeat },
                    preheatTag.takeIf { v.batteryPreheat },
                ).joinToString(stringResource(R.string.sched_join_dot)),
                color = Brand.muted, fontSize = 11.5.sp,
            )
        }
        Switch(checked = v.enabled, onCheckedChange = onToggle, enabled = enabled, colors = brandSwitchColors(Brand.good))
        IconButton(onClick = onEdit, enabled = enabled) {
            Icon(Icons.Filled.Edit, stringResource(R.string.sched_edit_departure))
        }

    }
}

@Composable
private fun DepartureEditor(
    ctx: Context,
    tempUnit: String,
    existing: BookingTravelSetting?,
    onDelete: (BookingTravelSetting) -> Unit,
    preset: DeparturePreset,
    equipment: DepartureCapabilities,
    saving: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onSave: (BookingTravelSetting) -> Unit,
) {
    val defaultName = stringResource(if (preset == DeparturePreset.CUSTOM) R.string.sched_departure_default else preset.label)
    val dayLabels = dayLabels()
    var name by remember { mutableStateOf(existing?.name ?: defaultName) }
    var time by remember { mutableStateOf(existing?.departureTime?.toString() ?: "07:30") }
    var cycle by remember { mutableStateOf(existing?.isCycleDeparture == true) }
    val days = remember { mutableStateListOf<Int>().apply { addAll(existing?.departureDays.orEmpty()) } }
    var comfort by remember(equipment) {
        mutableStateOf(existing?.departureComfort(equipment) ?: preset.comfortFor(equipment))
    }

    val pickDepartureTime = { pickTime(ctx, time, withSeconds = true) { time = it } }
    val toggleDay: (Int) -> Unit = { d -> if (d in days) days.remove(d) else days.add(d) }
    val heatLocations = equipment.heatedSeats.map { it.location(equipment.rightHandDrive) }
    val ventLocations = equipment.ventilatedSeats.map { it.location(equipment.rightHandDrive) }
    val heating = comfort.heatingLevels.values.any { it > 0 } ||
        existing?.heatSettings.orEmpty().any { it.sts == 1 && it.location !in heatLocations }
    val ventilation = comfort.ventilationLevels.values.any { it > 0 } ||
        existing?.ventiSettings.orEmpty().any { it.sts == 1 && it.location !in ventLocations }
    val hasComfort = comfort.batteryMaintenance || comfort.climateEnabled || heating || ventilation ||
        comfort.steeringHeat || (!equipment.steeringHeat && existing?.whlSetting?.sts == 1) ||
        (!equipment.climate && existing?.csSetting?.sts == 1) || existing?.fragSetting?.sts == 1
    val canSave = !saving && hasComfort && (!cycle || days.isNotEmpty())
    val submit = {
        onSave(saveDepartureSchedule(
            existing, name.ifBlank { defaultName }, LocalTime.parse(time), if (cycle) days.toSet() else emptySet(),
            comfort, equipment,
        ))
    }
    val title = stringResource(if (existing == null) R.string.sched_new_departure else R.string.sched_edit_departure)
    val saveLabel = stringResource(when {
        saving -> R.string.sched_saving
        existing == null -> R.string.sched_create
        else -> R.string.sched_save
    })
    var confirmDiscard by remember { mutableStateOf(false) }
    var confirmSoon by remember { mutableStateOf(false) }
    val close = {
        val edited = name != (existing?.name ?: defaultName) ||
            LocalTime.parse(time) != (existing?.departureTime ?: LocalTime.of(7, 30)) ||
            cycle != (existing?.isCycleDeparture == true) ||
            (cycle && days.toSet() != existing?.departureDays.orEmpty()) ||
            comfort != (existing?.departureComfort(equipment) ?: preset.comfortFor(equipment))
        if (!saving) {
            if (edited) confirmDiscard = true else onDismiss()
        }
    }
    val save = {
        val now = java.time.LocalDateTime.now()
        val next = com.openzeekr.app.net.model.nextDepartureDate(
            if (cycle) days.toSet() else emptySet(), LocalTime.parse(time), now,
        )
        if (next.isBefore(now.plusMinutes(15))) confirmSoon = true else submit()
    }
    if (confirmDiscard || confirmSoon) {
        val dismiss = { confirmDiscard = false; confirmSoon = false }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = dismiss,
            title = { Text(stringResource(if (confirmDiscard) R.string.sched_discard_title else R.string.sched_short_notice)) },
            text = { if (confirmSoon) Text(stringResource(R.string.sched_short_notice_body)) },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    val discard = confirmDiscard
                    dismiss()
                    if (discard) onDismiss() else submit()
                }) { Text(stringResource(if (confirmDiscard) R.string.sched_discard else R.string.sched_save_anyway)) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = dismiss) { Text(stringResource(R.string.sched_keep_editing)) }
            },
        )
        return
    }
    val comfortFields: @Composable () -> Unit = {
        if (equipment.climate) {
            DepartureSwitch(stringResource(R.string.vehicle_climate), comfort.climateEnabled) {
                comfort = comfort.copy(climateEnabled = it)
            }
            if (comfort.climateEnabled) {
                val target = Units.temp(comfort.temperature.toDouble(), tempUnit, LocalConfiguration.current.locales[0])
                Text(stringResource(R.string.sched_target_temp, target), fontSize = 13.sp)
                Slider(
                    value = comfort.temperature, onValueChange = { comfort = comfort.copy(temperature = it) },
                    valueRange = MIN_DEPARTURE_TEMPERATURE..MAX_DEPARTURE_TEMPERATURE, steps = 23,
                )
            }
        }
        if (equipment.steeringHeat) {
            DepartureSwitch(stringResource(R.string.vehicle_wheel_heat), comfort.steeringHeat) {
                comfort = comfort.copy(steeringHeat = it)
            }
        }
        DepartureSeatLevels(
            title = stringResource(R.string.sched_seat_heating),
            levels = comfort.heatingLevels,
            blockedBy = stringResource(R.string.sched_disable_ventilation).takeIf { ventilation },
            saving = saving,
        ) { seat, level -> comfort = comfort.copy(heatingLevels = comfort.heatingLevels + (seat to level)) }
        DepartureSeatLevels(
            title = stringResource(R.string.sched_seat_ventilation),
            levels = comfort.ventilationLevels,
            blockedBy = stringResource(R.string.sched_disable_heating).takeIf { heating },
            saving = saving,
        ) { seat, level -> comfort = comfort.copy(ventilationLevels = comfort.ventilationLevels + (seat to level)) }
        DepartureSwitch(stringResource(R.string.sched_battery_maintenance), comfort.batteryMaintenance) {
            comfort = comfort.copy(batteryMaintenance = it)
        }
        if (!hasComfort) Text(stringResource(R.string.sched_pick_comfort), color = Brand.muted, fontSize = 12.sp)
        error?.let { Text(it, color = Brand.crit, fontSize = 13.sp) }
    }

    val deleteButton: @Composable () -> Unit = {
        if (existing != null) StudioButton(stringResource(R.string.sched_delete_cd), Modifier.fillMaxWidth(),
            StudioButtonStyle.Danger, enabled = !saving) { onDelete(existing) }
    }
    if (Brand.isStudio) {
        StudioDepartureSheet(
            title = title, saveLabel = saveLabel,
            name = name, onName = { name = it },
            time = time.take(5), onPickTime = pickDepartureTime,
            cycle = cycle, onCycle = { cycle = it }, dayLabels = dayLabels, days = days, onToggleDay = toggleDay,
            comfortFields = comfortFields, deleteButton = deleteButton,
            canSave = canSave, onSave = save, onDismiss = close,
        )
        return
    }

    androidx.compose.material3.AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                androidx.compose.material3.OutlinedTextField(
                    value = name, onValueChange = { name = it }, singleLine = true, label = { Text(stringResource(R.string.sched_name)) },
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.sched_departure_time), fontSize = 13.sp, modifier = Modifier.weight(1f))
                    TimeChip(time.take(5)) { pickDepartureTime() }
                }
                DepartureRepeatPicker(cycle, { cycle = it }, dayLabels, days, toggleDay)
                comfortFields()
            }
        },
        confirmButton = {
            Column(Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = close, enabled = !saving) { Text(stringResource(R.string.sched_cancel)) }
                    TextButton(enabled = canSave, onClick = save) { Text(saveLabel) }
                }
                deleteButton()
            }
        },
    )
}

private val DeparturePreset.label: Int
    get() = when (this) {
        DeparturePreset.SUMMER -> R.string.sched_summer_trip
        DeparturePreset.WINTER -> R.string.sched_winter_trip
        DeparturePreset.CUSTOM -> R.string.sched_custom_trip
    }

@Composable
private fun DeparturePresetPicker(
    equipment: DepartureCapabilities,
    onDismiss: () -> Unit,
    onChoice: (DeparturePreset) -> Unit,
) {
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.sched_add_departure)) },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (preset in DeparturePreset.entries.filter { it.availableOn(equipment) }) {
                    StudioRow(stringResource(preset.label), onClick = { onChoice(preset) })
                }
            }
        },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = onDismiss) { Text(stringResource(R.string.sched_cancel)) }
        },
    )
}

@Composable
private fun DepartureSeatLevels(
    title: String,
    levels: Map<DepartureSeat, Int>,
    blockedBy: String?,
    saving: Boolean,
    onLevel: (DepartureSeat, Int) -> Unit,
) {
    if (levels.isEmpty()) return
    Text(title, fontWeight = FontWeight.SemiBold)
    if (blockedBy != null) Text(blockedBy, color = Brand.muted, fontSize = 12.sp)
    val displayLevels = listOf(0, 3, 2, 1)
    val levelLabels = displayLevels.map {
        if (it == 0) stringResource(R.string.sched_seat_off) else stringResource(R.string.vehicle_seat_level, it)
    }
    for ((seat, level) in levels.toSortedMap()) {
        val label = when (seat) {
            DepartureSeat.DRIVER -> R.string.vehicle_pos_driver
            DepartureSeat.PASSENGER -> R.string.vehicle_pos_passenger
            DepartureSeat.REAR_LEFT -> R.string.sched_seat_rear_left
            DepartureSeat.REAR_RIGHT -> R.string.sched_seat_rear_right
            DepartureSeat.THIRD_LEFT -> R.string.sched_seat_third_left
            DepartureSeat.THIRD_RIGHT -> R.string.sched_seat_third_right
        }
        Text(stringResource(label), fontSize = 13.sp)
        StudioSegmented(
            levelLabels,
            selected = displayLevels.indexOf(level),
            enabled = !saving && (blockedBy == null || level > 0),
            onSelect = { index ->
                val selectedLevel = displayLevels[index]
                if (selectedLevel == 0 || blockedBy == null) onLevel(seat, selectedLevel)
            },
        )
    }
}

@Composable
private fun DepartureSwitch(label: String, enabled: Boolean, onChange: (Boolean) -> Unit) {
    if (Brand.isStudio) {
        StudioSwitchRow(label, enabled, onCheckedChange = onChange)
    } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, fontSize = 13.sp, modifier = Modifier.weight(1f))
            Switch(checked = enabled, onCheckedChange = onChange, colors = brandSwitchColors())
        }
    }
}

// ---------------------------------------------------------------- small shared bits

@Composable
private fun TimeChip(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(10.dp)).background(Brand.surface3)
            .border(1.dp, Brand.line, RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp),
    ) { Text(text, color = Brand.accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
}

@Composable
private fun LoadingRow() =
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.Center) {
        CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp, color = Brand.accent)
    }

@Composable
private fun EmptyRow(text: String) =
    Text(text, color = Brand.faint, fontSize = 12.sp, modifier = Modifier.padding(vertical = 6.dp))

/** Localized day labels indexed by (stock `CycleTime.day` - 1). `day` is 1-based on the wire (1..7),
 *  day 1 = Monday .. day 7 = Sunday, so dayLabels()[day-1] is the label. */
@Composable
private fun dayLabels(): List<String> = listOf(
    stringResource(R.string.sched_day_mon),
    stringResource(R.string.sched_day_tue),
    stringResource(R.string.sched_day_wed),
    stringResource(R.string.sched_day_thu),
    stringResource(R.string.sched_day_fri),
    stringResource(R.string.sched_day_sat),
    stringResource(R.string.sched_day_sun),
)

/** Extract "HH:mm" from either a CycleTime "HH:mm:ss" or a temporaryTime "yyyy:MM:dd:HH:mm:ss". */
private fun hhmm(raw: String): String {
    val p = raw.split(":")
    return when {
        p.size >= 6 -> "${p[3]}:${p[4]}"   // yyyy:MM:dd:HH:mm:ss
        p.size >= 2 -> "${p[0]}:${p[1]}"   // HH:mm[:ss]
        else -> raw.take(5)
    }
}

/** Fire the platform time picker; returns "HH:mm" (or "HH:mm:00" when [withSeconds]). */
private fun pickTime(ctx: Context, initial: String, withSeconds: Boolean, onPicked: (String) -> Unit) {
    val parts = initial.split(":")
    val h = parts.getOrNull(0)?.toIntOrNull()?.coerceIn(0, 23) ?: 8
    val m = parts.getOrNull(1)?.toIntOrNull()?.coerceIn(0, 59) ?: 0
    TimePickerDialog(
        ctx,
        { _, hh, mm -> onPicked(String.format(Locale.ROOT, "%02d:%02d", hh, mm) + if (withSeconds) ":00" else "") },
        h, m, true,
    ).show()
}

internal fun chargingScheduleAction(busy: Boolean, pending: Boolean): Int = when {
    busy && pending -> R.string.sched_charge_checking
    busy -> R.string.sched_charge_confirming
    pending -> R.string.sched_charge_check_again
    else -> R.string.sched_save
}

@Composable
internal fun ChargePlanRetry(onRetry: () -> Unit) {
    Text(stringResource(R.string.sched_charge_unavailable), color = Brand.muted)
    TextButton(onClick = onRetry) { Text(stringResource(R.string.nav_retry_rename)) }
}

@Composable
internal fun ChargePlanPendingNote() {
    Text(stringResource(R.string.sched_charge_unconfirmed), color = Brand.muted, fontSize = 12.5.sp)
}
