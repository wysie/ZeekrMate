package com.openzeekr.app.ui

import com.openzeekr.app.net.model.ChargeAction
import com.openzeekr.app.net.model.CabinSetpoint

import com.openzeekr.app.net.model.FindCarMode
import com.openzeekr.app.net.model.RoofShadeState
import com.openzeekr.app.net.model.roofShadeState
import com.openzeekr.app.net.model.WindowControls
import com.openzeekr.app.net.model.WindowState
import com.openzeekr.app.net.model.reportedPanelOpen
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.filled.Air
import androidx.compose.material.icons.filled.Kitchen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Whatshot
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.AcUnit
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Luggage
import androidx.compose.material.icons.filled.Power
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.openzeekr.app.Deps
import com.openzeekr.app.R
import com.openzeekr.app.net.model.trunkReading
import com.openzeekr.app.widget.QuickActionWidget
import com.openzeekr.app.widget.WidgetSelection
import com.openzeekr.app.widget.WidgetVehicle
import com.openzeekr.app.ble.DkBleManager
import com.openzeekr.app.config.Units
import com.openzeekr.app.net.model.ClimateCapabilities
import com.openzeekr.app.net.model.ClimateSeat
import com.openzeekr.app.net.model.ClimateStatusVo
import com.openzeekr.app.net.model.climateSeatLevel
import com.openzeekr.app.net.model.ElectricStatusVo
import com.openzeekr.app.net.model.FridgeProtocol
import com.openzeekr.app.remote.FridgeChange
import com.openzeekr.app.remote.FridgeStatus
import com.openzeekr.app.remote.FridgeTemperatureLimits
import com.openzeekr.app.net.model.GrilleFinish
import com.openzeekr.app.net.model.ServiceParameter
import com.openzeekr.app.net.model.VehicleCapabilities
import com.openzeekr.app.net.model.VehicleInfo
import com.openzeekr.app.net.model.VehicleStatusBean
import com.openzeekr.app.remote.CallResult
import com.openzeekr.app.remote.VehicleReading
import com.openzeekr.app.remote.Command
import com.openzeekr.app.remote.DEFAULT_FRIDGE_DURATION_MINUTES
import com.openzeekr.app.ui.theme.Brand
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Home ("Vehicle") screen. Vehicle reports via [Deps.vehicleState];
 * model/colour/render auto-detected from the vehicle-list. Charging & climate open
 * bottom-sheets wired to the reversed command catalog.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun VehicleScreen(deps: Deps, snackbar: (String) -> Unit, info: VehicleInfo?, modifier: Modifier = Modifier,
    widgetSheet: com.openzeekr.app.WidgetSheetRequest? = null, consumeWidgetSheet: () -> Unit = {}, onFind: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val dash = stringResource(R.string.vehicle_dash)
    val bleState by deps.ble.state.collectAsState()
    val cfg by deps.config.config.collectAsState()
    val selection = WidgetSelection.from(cfg)
    var targetTemp by remember(selection) { mutableStateOf(readTargetTemp(ctx, selection)) }
    val bleReady = bleState == DkBleManager.State.SESSION_READY && deps.vehicleControl.bleConnectedTo(cfg.vin)
    val statusReading by deps.vehicleState.snapshot.collectAsState()
    val snapshot = statusReading?.takeIf { it.vin == cfg.vin }
    val status = snapshot?.status
    val limitReading by deps.vehicleState.chargeLimit.collectAsState()
    val chargeLimit = limitReading?.takeIf { it.vin == cfg.vin }
    val chargeLimitPct = chargeLimit?.tenths?.div(10f)
    val pendingChargeLimit = chargeLimit?.pendingPercent
    var chargeLimitError by remember(cfg.vin) { mutableStateOf<String?>(null) }
    val capabilitySnapshot by deps.capabilities.state.collectAsState()
    val caps = capabilitySnapshot.forVehicle(cfg.vin)
    val checkedAt = snapshot?.checkedAt
    val reportTime = status?.updateTime?.takeIf { checkedAt != null && it in 1_000_000_000_000L..(checkedAt + 60_000L) }
    val freshness = when {
        reportTime != null -> stringResource(R.string.vehicle_status_reported_at, formatStatusTime(ctx, reportTime))
        checkedAt != null -> stringResource(R.string.vehicle_status_checked_at, formatStatusTime(ctx, checkedAt))
        else -> stringResource(R.string.vehicle_status_no_report)
    }
    val statusLine = if (snapshot?.error != null) {
        stringResource(R.string.vehicle_status_refresh_failed, freshness)
    } else freshness
    val compactStatus = if (reportTime != null && snapshot.error == null && Brand.isStudio) {
        var now by remember(reportTime) { mutableStateOf(System.currentTimeMillis()) }
        LaunchedEffect(reportTime) {
            while (true) {
                kotlinx.coroutines.delay(60_000)
                now = System.currentTimeMillis()
            }
        }
        val age = if (now - reportTime < 60_000L) stringResource(R.string.inbox_time_just_now)
        else android.text.format.DateUtils.getRelativeTimeSpanString(
            reportTime.coerceAtMost(now), now, android.text.format.DateUtils.MINUTE_IN_MILLIS,
            android.text.format.DateUtils.FORMAT_ABBREV_RELATIVE,
        )
        stringResource(R.string.ctrl_updated_fmt, age)
    } else statusLine
    // Read again when returning from another tab. Requests arriving during a read coalesce.
    LaunchedEffect(cfg.vin) {
        deps.capabilities.ensureLoaded()
        deps.vehicleState.foregroundRefresh.request(VehicleReading.STATUS)
    }
    val identifiedModel = remember(info) { CarCatalog.findModel(info?.model, info?.appModelCode, info?.appInnerCode) }
    val model = identifiedModel ?: CarCatalog.forModel(null)
    val savedPaint = cfg.vehiclePaintOverrides[cfg.vin]
    val paint = remember(info, model, savedPaint) {
        CarCatalog.colorFor(model, info?.colorName, info?.alternatePaintValues.orEmpty(), savedPaint)
    }

    val elec = status?.additionalVehicleStatus?.electricVehicleStatus
    val safety = status?.additionalVehicleStatus?.drivingSafetyStatus
    val maint = status?.additionalVehicleStatus?.maintenanceStatus
    val climate = status?.additionalVehicleStatus?.climateStatus

    // Driving vs idle: engineStatus "engine-off" = parked; anything else = the car is on/in use. A live
    // road speed (> 0) means it's actually moving. When driving we surface the current speed on the hero
    // instead of the parked paint label. (speed is car-native km/h; convert to the user's unit.)
    val basic = status?.basicVehicleStatus
    val engineOn = basic?.engineStatus?.let { it.isNotBlank() && !it.equals("engine-off", ignoreCase = true) } ?: false
    val speedKmh = basic?.speed?.takeIf { it > 0 }
    val driving = engineOn || speedKmh != null
    val heroSpeed = speedKmh?.let { Units.speedValue(it, cfg.distanceUnit) }
    val heroSpeedUnit = Units.speedUnitLabel(cfg.distanceUnit)

    // Home-screen climate glyph: while A/C runs, show whether it's cooling or heating the cabin —
    // compare interior temp to the target setpoint. Cooling → blue snowflake; heating → orange sun.
    // The car doesn't report the setpoint, so use our remembered [targetTemp] (prefer the car's
    // crSetTemp on the rare model that does report it).
    val acOn = climate?.preClimateActive
    val acTarget = climate?.crSetTemp?.toDoubleOrNull() ?: targetTemp
    val acHeating = acOn == true && run {
        val inside = climate?.interiorTemp?.toDoubleOrNull()
        inside != null && inside < acTarget
    }
    val climateIcon = if (acHeating) Icons.Filled.WbSunny else Icons.Filled.AcUnit
    val climateTint = if (acHeating) Brand.energy else Brand.accent

    // Windows quick-action tile reflects the car's real state (from winPos%): cracked → "Vent" (air
    // glyph, accent), fully down → "Open" (energy), all closed → "Windows" (idle).
    val windowState = climate?.windowState ?: WindowState.UNKNOWN
    val windowsVenting = windowState == WindowState.VENTING
    val windowsOpen = windowsVenting || windowState == WindowState.OPEN
    val windowIcon = if (windowsVenting) Icons.Filled.Air else OzIcons.CarWindow
    val windowLabel = when { windowsVenting -> stringResource(R.string.vehicle_label_vent); windowsOpen -> stringResource(R.string.vehicle_label_open); else -> stringResource(R.string.vehicle_label_windows) }
    val windowTint = if (windowsVenting) Brand.accent else Brand.energy

    val locked = snapshot?.locked
    val lockLabel = stringResource(when (locked) {
        true -> R.string.vehicle_status_locked
        false -> R.string.vehicle_status_unlocked
        null -> R.string.vehicle_status_unknown
    })
    val lockTint = when (locked) { true -> Brand.good; false -> Brand.energy; null -> Brand.muted }
    val charging = elec?.chargingActive == true
    val plugged = elec?.pluggedIn == true
    val socStr = elec?.stateOfCharge?.takeIf { it.isNotBlank() } ?: elec?.chargeLevel
    val soc = socStr?.toFloatOrNull()
    val rangeStr = elec?.distanceToEmptyOnBatteryOnly?.takeIf { it.isNotBlank() && it != "0" }
        ?: status?.basicVehicleStatus?.distanceToEmpty
    val powerKw = elec?.chargePowerW?.let { it / 1000.0 }
    val trunk = safety.trunkReading()
    val trunkOpen = trunk.open == true
    val trunkStatus = stringResource(trunk.status.label)
    val findModes = WidgetVehicle.findCarModes(ctx, selection, caps)
    val availableControls = rememberControls(selection, cfg.slideToUnlock)
    val controls = selectedControls(cfg, availableControls)
    var editingShortcuts by remember(selection) { mutableStateOf(false) }
    var showLock by remember(selection) { mutableStateOf(false) }
    var shortcutBusy by remember(selection) { mutableStateOf<VehicleShortcut?>(null) }
    var showTrunk by remember(cfg.vin) { mutableStateOf(false) }

    var showCharge by remember(cfg.vin) { mutableStateOf(false) }
    var showClimate by remember(selection) { mutableStateOf(false) }
    val sheetHost = remember(cfg.vin, showCharge, showClimate) { SnackbarHostState() }
    LaunchedEffect(cfg.vin, showCharge) {
        if (showCharge) {
            deps.vehicleState.foregroundRefresh.request(VehicleReading.STATUS)
            deps.vehicleState.refreshChargeLimit(cfg.vin)
        }
    }
    fun setChargeLimit(percent: Int) {
        if (pendingChargeLimit != null) return
        val vin = cfg.vin
        chargeLimitError = null
        scope.launch {
            val result = deps.vehicleState.setChargeLimit(vin, percent)
            if (deps.config.current().vin != vin) return@launch
            when (result) {
                is CallResult.Ok -> {
                    val message = ctx.getString(R.string.vehicle_charge_limit_confirmed)
                    if (showCharge) sheetHost.showSnackbar(message) else snackbar(message)
                }
                is CallResult.Err -> {
                    chargeLimitError = result.message
                    if (!showCharge) snackbar(result.message)
                }
            }
        }
    }
    var showWindows by remember { mutableStateOf(false) }
    val fridgeProtocol = caps.fridgeProtocolFor(info)
    val fridgeTemperatureLimits = FridgeTemperatureLimits.forVehicle(info)
    var showFridge by remember(cfg.vin) { mutableStateOf(false) }
    var fridgeOn by remember(selection, fridgeProtocol) {
        mutableStateOf(if (fridgeProtocol == FridgeProtocol.ZAE) readFridgeOn(ctx, selection?.key) else null)
    }
    val fridgeShortcut = availableControls.firstOrNull { it.id == VehicleShortcut.FRIDGE }
    LaunchedEffect(selection, fridgeProtocol, fridgeShortcut?.active, fridgeShortcut != null) {
        if (fridgeProtocol == FridgeProtocol.ZAJ && fridgeShortcut != null) fridgeOn = fridgeShortcut.active
        else fridgeShortcut?.active?.let { fridgeOn = it }
    }
    var fridgeTemp by remember(selection, fridgeProtocol) {
        mutableStateOf(if (fridgeProtocol == FridgeProtocol.ZAE) readFridgeTemp(ctx, selection?.key) else 5.0)
    }
    var fridgeCurrentTemp by remember(selection, fridgeProtocol) { mutableStateOf<Double?>(null) }
    var fridgeThermostat by remember(selection, fridgeProtocol) {
        mutableStateOf(fridgeProtocol == FridgeProtocol.ZAE)
    }
    var fridgeDuration by remember(selection, fridgeProtocol) { mutableStateOf<Int?>(null) }
    var fridgeTimerDraft by remember(selection, fridgeProtocol) { mutableStateOf<Int?>(null) }
    var fridgeLoading by remember(selection, fridgeProtocol) { mutableStateOf(fridgeProtocol == FridgeProtocol.ZAJ) }
    var fridgeSending by remember(cfg.vin) { mutableStateOf(false) }
    var fridgeOutcome by remember(selection, fridgeProtocol) { mutableStateOf<Int?>(null) }
    var fridgeReadError by remember(selection, fridgeProtocol) { mutableStateOf<String?>(null) }
    var fridgeError by remember(selection, fridgeProtocol) { mutableStateOf<String?>(null) }
    var pendingFridge by remember(selection, fridgeProtocol) { mutableStateOf<FridgeChange.AwaitingReport?>(null) }

    var slowFridgeReport by remember(selection, fridgeProtocol) { mutableStateOf(false) }
    LaunchedEffect(pendingFridge) {
        slowFridgeReport = false
        if (pendingFridge != null) {
            delay(12_000)
            slowFridgeReport = true
        }
    }

    fun applyReportedSettings(status: FridgeStatus) {
        fridgeOn = status.on
        selection?.let { WidgetVehicle.rememberFridge(ctx, it, status.on) }
        status.targetTemperature?.let { fridgeTemp = it }
        status.thermostat?.let { fridgeThermostat = it }
        fridgeCurrentTemp = status.currentTemperature
        fridgeDuration = status.durationMinutes ?: fridgeDuration
        if (status.on == true) fridgeTimerDraft = null
    }

    fun openFridge() {
        fridgeOutcome = null
        showFridge = true
        if (fridgeProtocol == FridgeProtocol.ZAJ && !fridgeSending) fridgeLoading = true
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(selection, pendingFridge, lifecycle) {
        val target = pendingFridge ?: return@LaunchedEffect
        if (selection == null) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            for (gap in listOf(2_000L, 4_000L, 8_000L)) {
                delay(gap)
                if (pendingFridge != target || WidgetSelection.from(deps.config.current()) != selection) break
                deps.vehicleState.foregroundRefresh.request(VehicleReading.FRIDGE)
            }
        }
    }
    val changingFridge = fridgeSending || shortcutBusy == VehicleShortcut.FRIDGE
    LaunchedEffect(selection, fridgeProtocol, showFridge, changingFridge, lifecycle) {
        if (selection == null || fridgeProtocol != FridgeProtocol.ZAJ || changingFridge) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var loadSettings = fridgeLoading
            deps.vehicleState.foregroundRefresh.observe(VehicleReading.FRIDGE) {
                val result = deps.control.fridgeStatus(selection.vin)
                if (WidgetSelection.from(deps.config.current()) == selection) {
                    when (result) {
                        is CallResult.Ok -> {
                            fridgeReadError = null
                            val reading = result.value
                            if (pendingFridge?.matches(reading) == true) {
                                applyReportedSettings(reading)
                                fridgeOutcome = if (reading.on == true) R.string.result_fridge_settings else R.string.result_fridge_off
                                pendingFridge = null
                            } else if (loadSettings) {
                                applyReportedSettings(reading)
                            } else {
                                fridgeOn = reading.on
                                WidgetVehicle.rememberFridge(ctx, selection, reading.on)
                                reading.currentTemperature?.let { fridgeCurrentTemp = it }
                            }
                            loadSettings = false
                        }
                        is CallResult.Err -> if (showFridge) {
                            fridgeReadError = result.message
                        }
                    }
                    fridgeLoading = false
                }
            }
        }
    }
    LaunchedEffect(selection, fridgeProtocol, fridgeOn) {
        if (selection != null && fridgeProtocol == FridgeProtocol.ZAE) WidgetVehicle.rememberFridge(ctx, selection, fridgeOn)
    }
    val sentryPinned = cfg.vehicleShortcuts[cfg.vin]?.contains(VehicleShortcut.SENTRY.name)
        ?: (controls.any { it.id == VehicleShortcut.SENTRY } || availableControls.none { it.id == VehicleShortcut.SENTRY })
    val confirmingSentry = shortcutBusy == VehicleShortcut.SENTRY
    LaunchedEffect(selection, caps.sentry, sentryPinned, confirmingSentry, lifecycle) {
        if (selection == null || !caps.sentry || confirmingSentry) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            suspend fun readSentry() {
                val state = deps.control.controlState(selection.vin) as? CallResult.Ok
                if (WidgetSelection.from(deps.config.current()) != selection) return
                if (state != null) {
                    val previous = WidgetVehicle.sentry(ctx, selection)
                    WidgetVehicle.rememberControlState(ctx, selection, state.value)
                    if (WidgetVehicle.sentry(ctx, selection) != previous) QuickActionWidget.refreshAll(ctx)
                }
            }
            if (sentryPinned) deps.vehicleState.foregroundRefresh.observe(VehicleReading.SECURITY, ::readSentry)
            else readSentry()
        }
    }
    // Use the animated hero when this build includes the model's asset pack.
    val heroFx = remember { Hero3dFx() }
    val savedGrille = cfg.vehicleGrilleOverrides[cfg.vin]
    val grille = savedGrille ?: info?.grilleFinish ?: GrilleFinish.BODY_COLOUR
    val renderKey = model.heroRenderKey(grille)
    val studio = Brand.isStudio
    var heroPack by remember(ctx, renderKey, studio) { mutableStateOf<String?>(null) }
    LaunchedEffect(ctx, renderKey, studio) {
        heroPack = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val orbitKey = "$renderKey/orbit"
            if (studio && Hero3dAssets.available(ctx, orbitKey)) orbitKey
            else renderKey.takeIf { Hero3dAssets.available(ctx, it) }
        }
    }
    var pendingActions by remember(cfg.vin) { mutableIntStateOf(0) }
    val currentSheetHost by rememberUpdatedState(sheetHost)
    fun fireVehicle(command: Command, params: List<ServiceParameter> = emptyList(), fromSheet: Boolean = false) {
        val vehicle = selection ?: return
        val host = sheetHost.takeIf { fromSheet }
        scope.launch {
            pendingActions++
            val result = try {
                runVehicleAction(ctx, deps, vehicle, command, params, cloudOnly = fromSheet)
            } finally {
                pendingActions--
            }
            if (WidgetSelection.from(deps.config.current()) != vehicle) return@launch
            val message = when (result) {
                is CallResult.Ok -> ctx.getString(result.value)
                is CallResult.Err -> result.message
            }
            if (host != null && currentSheetHost === host) host.showSnackbar(message) else snackbar(message)
        }
    }
    val actionFeedback: @Composable () -> Unit = {
        if (pendingActions > 0) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Brand.accent)
        ThemedSnackbarHost(sheetHost)
    }
    // True from the moment a lock / unlock goes out until its result is back (the Studio slider waits on it).
    var lockBusy by remember(cfg.vin) { mutableStateOf(false) }
    // BLE-first (confirmed) then cloud fallback, via the shared dispatcher.
    fun door(lockIt: Boolean, source: ActionSource = ActionSource.APP) {
        val vehicle = selection ?: return
        if (lockBusy) return
        lockBusy = true
        scope.launch {
            try {
                val result = runShortcutCommand(ctx, deps, vehicle, if (lockIt) Command.LOCK else Command.UNLOCK, source = source)
                if (WidgetSelection.from(deps.config.current()) == vehicle) {
                    snackbar(when (result) {
                        is CallResult.Ok -> ctx.getString(result.value)
                        is CallResult.Err -> result.message
                    })
                }
            } finally {
                showLock = false
                lockBusy = false
            }
        }
    }

    fun tapDoor(source: ActionSource = ActionSource.APP) {
        if (lockBusy) return
        when (locked) {
            false -> door(true, source)
            true -> if (cfg.slideToUnlock) showLock = true else door(false, source)
            null -> showLock = true
        }
    }

    fun openShortcutSheet(id: VehicleShortcut) {
        when (id) {
            VehicleShortcut.LOCK -> showLock = true
            VehicleShortcut.TRUNK -> showTrunk = true
            VehicleShortcut.CLIMATE -> showClimate = true
            VehicleShortcut.PORT -> showCharge = true
            VehicleShortcut.FRIDGE -> if (fridgeProtocol != null) openFridge()
            else -> Unit
        }
    }
    LaunchedEffect(widgetSheet, selection, fridgeProtocol, caps.known) {
        if (widgetSheet != null && widgetSheet.selection == selection?.key) {
            val id = VehicleShortcut.entries.firstOrNull { it.name == widgetSheet.name }
            if (id == VehicleShortcut.FRIDGE && !caps.known) return@LaunchedEffect
            if (id != null) openShortcutSheet(id)
            consumeWidgetSheet()
        }
    }
    fun tapShortcut(control: QuickControl) {
        val vehicle = selection ?: return
        if (WidgetSelection.from(deps.config.current()) != vehicle || shortcutBusy != null) return
        when {
            control.id == VehicleShortcut.LOCK -> {
                if (control.active == null || control.active != locked) showLock = true else tapDoor(ActionSource.SHORTCUT)
            }
            control.opensSheet -> openShortcutSheet(control.id)
            control.id == VehicleShortcut.FIND -> onFind()
            else -> {
                shortcutBusy = control.id
                scope.launch {
                    try {
                        val result = if (control.id == VehicleShortcut.SENTRY && control.active == null) {
                            refreshShortcutSentry(ctx, deps, vehicle)
                        } else if (control.id == VehicleShortcut.FRIDGE && control.active != null) {
                            setShortcutFridge(ctx, deps, vehicle, !control.active)
                        } else {
                            val cmd = control.command ?: return@launch
                            runShortcutCommand(ctx, deps, vehicle, cmd, targetTemp)
                        }
                        if (WidgetSelection.from(deps.config.current()) != vehicle) return@launch
                        when (result) {
                            is CallResult.Err -> snackbar(result.message)
                            is CallResult.Ok -> {
                                snackbar(ctx.getString(result.value))
                                if (control.id == VehicleShortcut.FRIDGE) WidgetVehicle.fridgePower(ctx, vehicle)?.let { fridgeOn = it }
                                QuickActionWidget.refreshAll(ctx)
                            }
                        }
                    } finally {
                        shortcutBusy = null
                    }
                }
            }
        }
    }
    fun toggleClimateQuick() {
        val vehicle = selection ?: return
        val active = acOn ?: return
        if (WidgetSelection.from(deps.config.current()) != vehicle || shortcutBusy != null) return
        shortcutBusy = VehicleShortcut.CLIMATE
        scope.launch {
            try {
                val cmd = if (active) Command.AC_OFF else Command.AC_ON
                val result = runShortcutCommand(ctx, deps, vehicle, cmd, targetTemp)
                if (WidgetSelection.from(deps.config.current()) != vehicle) return@launch
                when (result) {
                    is CallResult.Err -> snackbar(result.message)
                    is CallResult.Ok -> {
                        snackbar(ctx.getString(result.value))
                        QuickActionWidget.refreshAll(ctx)
                    }
                }
            } finally {
                shortcutBusy = null
            }
        }
    }
    // What the rendered hero car shows. The pack's camera looks at the car's RIGHT-hand side ("near"). Which
    // doors those are depends on the steering side: the cloud config says so when it can
    // (VehicleInfo.rightHandDrive), otherwise we go by the account's country.
    fun isOpen(s: String?) = reportedPanelOpen(s) == true
    val rhd = info?.rightHandDrive ?: (cfg.countryCode.uppercase() in RHD_COUNTRIES)
    val drv = isOpen(safety?.doorOpenStatusDriver)
    val drvRear = isOpen(safety?.doorOpenStatusDriverRear)
    val pas = isOpen(safety?.doorOpenStatusPassenger)
    val pasRear = isOpen(safety?.doorOpenStatusPassengerRear)
    val heroStatus = Hero3dStatus(
        doorNearFront = if (rhd) drv else pas,
        doorNearRear = if (rhd) drvRear else pasRear,
        doorFarFront = if (rhd) pas else drv,
        doorFarRear = if (rhd) pasRear else drvRear,
        hood = isOpen(safety?.engineHoodOpenStatus),
        tailgate = trunkOpen,
        window = when { windowsVenting -> 0.25f; windowsOpen -> 1f; else -> 0f },
        speedKmh = (speedKmh ?: 0).toFloat(),
        charging = charging,
        soc = (soc ?: 0f) / 100f,
    )

    // A powered tailgate can close remotely. For opening, BLE releases the boot directly;
    // a cloud-only car without a powered tailgate can only unlock the latch.
    val trunkPowered = caps.tailgate
    val trunkCmd = when {
        trunkOpen && trunkPowered -> Command.TRUNK_LOCK   // powered close
        bleReady -> Command.TRUNK_UNLOCK                  // BLE pops it open
        trunkPowered -> Command.TRUNK_OPEN                // cloud power-open (RDU_2)
        else -> Command.TRUNK_UNLOCK                      // cloud latch release only
    }
    val trunkLabel = stringResource(when (trunkCmd) {
        Command.TRUNK_LOCK -> R.string.vehicle_label_close
        Command.TRUNK_OPEN -> R.string.vehicle_label_open
        else -> R.string.vehicle_unlock
    })
    val shortcutBar: @Composable () -> Unit = {
        if (pendingActions > 0 && !showCharge && !showClimate) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Brand.accent)
        ShortcutBar(controls, if (lockBusy) VehicleShortcut.LOCK else shortcutBusy,
            edit = { editingShortcuts = true }, tap = ::tapShortcut)
        if (Brand.isStudio && controls.none { it.id == VehicleShortcut.LOCK }) {
            StudioNavRow(stringResource(R.string.vehicle_lock), value = lockLabel, onClick = { if (locked == true && !cfg.slideToUnlock) tapDoor() else showLock = true })
        }
    }
    var pullRefreshing by remember { mutableStateOf(false) }
    PullToRefreshBox(
        isRefreshing = pullRefreshing,
        onRefresh = {
            if (pullRefreshing) return@PullToRefreshBox
            pullRefreshing = true
            scope.launch {
                try {
                    deps.vehicleState.foregroundRefresh.request(com.openzeekr.app.remote.VehicleReading.CHARGE_LIMIT)
                    deps.vehicleState.foregroundRefresh.request(com.openzeekr.app.remote.VehicleReading.SECURITY)
                    deps.vehicleState.foregroundRefresh.request(com.openzeekr.app.remote.VehicleReading.FRIDGE)
                    val res = kotlinx.coroutines.withTimeoutOrNull(15_000L) {
                        deps.vehicleState.refresh(cfg.vin)
                    }
                    if (res is CallResult.Err) snackbar(res.message)
                } finally {
                    pullRefreshing = false
                }
            }
        },
        modifier = modifier.fillMaxWidth(),
    ) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
        // Persistent-401 / wrong-region banner (only shows after several consecutive auth rejections).
        AuthAlertBanner(deps)
        if (Brand.isStudio) {
            // The Studio look: same data, same commands, same sheets; only the layout is different.
            val locale = LocalConfiguration.current.locales[0]
            Spacer(Modifier.height(4.dp))
            StudioHome(
                StudioHomeState(
                    model = model, paint = paint, loading = info == null,
                    heroPack = heroPack, heroStatus = heroStatus, heroFx = heroFx,
                    soc = soc,
                    range = rangeStr?.let { s -> s.toDoubleOrNull()?.let { Units.distance(it, cfg.distanceUnit) } ?: ctx.getString(R.string.vehicle_range_km, s) },
                    avgConsumption = elec?.avgConsumption?.let { fmt1(it) },
                    hasDriveStatus = !basic?.engineStatus.isNullOrBlank() || basic?.speed != null,
                    statusLine = compactStatus, detailedStatus = statusLine,
                    charging = charging, plugged = elec?.reportedPluggedIn, powerKw = powerKw,
                    phases = elec?.chargePhases, timeToFullMin = elec?.timeToFullyCharged,
                    chargeAmps = wholeOrNull(elec?.dcChargePileIAct) ?: wholeOrNull(elec?.chargeIAct),
                    chargeVolts = wholeOrNull(elec?.dcChargePileUAct) ?: wholeOrNull(elec?.chargeUAct),
                    chargeLimitPct = chargeLimitPct,
                    pendingChargeLimit = pendingChargeLimit,
                    driving = driving, speed = heroSpeed, speedUnit = heroSpeedUnit,
                    acOn = acOn, acHeating = acHeating,
                    climateBusy = shortcutBusy == VehicleShortcut.CLIMATE,
                    canToggleClimate = acOn != null && availableControls.any { it.id == VehicleShortcut.CLIMATE },
                    cabinTemp = Units.temp(climate?.interiorTemp, cfg.tempUnit, locale),
                    windowState = windowState,
                    trunkOpen = trunkOpen,
                    trunkAttention = trunkOpen || trunk.locked == false,
                    trunkStatus = trunkStatus,
                    findCarModes = findModes,
                    showFindTiles = controls.none { it.id == VehicleShortcut.FIND },
                    hasFrunk = caps.frunk, hasFridge = caps.fridge, fridgeOn = fridgeOn,
                    tyresKpa = listOf(maint?.tyreStatusDriver, maint?.tyreStatusPassenger, maint?.tyreStatusDriverRear, maint?.tyreStatusPassengerRear),
                    pressureUnit = cfg.pressureUnit,
                    odometer = maint?.odometer?.let { Units.distance(it.toDouble(), cfg.distanceUnit) },
                    lowVoltage = maint?.lowVoltageBattery?.toDouble(),
                    serviceDistance = maint?.distanceToService?.let { Units.distance(it.toDouble(), cfg.distanceUnit) },
                    serviceTime = maint?.daysToService?.let { d -> if (d >= 60) ctx.getString(R.string.vehicle_service_months, d / 30) else ctx.getString(R.string.vehicle_service_days, d) },
                ),
                StudioHomeActions(
                    onRefresh = deps.vehicleState.foregroundRefresh::requestAll,
                    onClimate = { showClimate = true },
                    onClimateToggle = ::toggleClimateQuick,
                    onCharge = { showCharge = true },
                    onWindows = { showWindows = true },
                    onTrunk = { showTrunk = true },
                    onFindMode = { mode -> heroFx.onCommand(scope, mode.command); fireVehicle(mode.command) },
                    onFrunk = { heroFx.onCommand(scope, Command.FRONT_TRUNK); fireVehicle(Command.FRONT_TRUNK) },
                    onFridge = ::openFridge,
                    onChargeLimit = ::setChargeLimit,
                ),
                shortcuts = shortcutBar,
            )
        } else {
        // The animated rendered car replaces the static hero card when its asset pack is bundled.
        // Everything else keeps the classic hero.
        val activePack = heroPack
        if (activePack != null && info != null) {
            Box {
                Hero3d(activePack, paint.color, heroStatus, heroFx)
                if (driving) HeroSpeedBadge(heroSpeed, heroSpeedUnit, Modifier.align(Alignment.TopEnd).padding(end = 20.dp))
            }
        } else Hero(model, paint, charging, soc, powerKw, driving = driving, speedNum = heroSpeed,
            speedUnit = heroSpeedUnit, loading = info == null)

        shortcutBar()

        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            StatItem(stringResource(R.string.vehicle_stat_central_lock), lockLabel, lockTint, Modifier.weight(1f))
            StatItem(stringResource(R.string.vehicle_stat_battery), soc?.let { ctx.getString(R.string.vehicle_pct, fmt(it)) } ?: dash, MaterialTheme.colorScheme.onSurface, Modifier.weight(1f))
            StatItem(stringResource(R.string.vehicle_stat_range), rangeStr?.let { s -> s.toDoubleOrNull()?.let { Units.distance(it, cfg.distanceUnit) } ?: ctx.getString(R.string.vehicle_range_km, s) } ?: dash, MaterialTheme.colorScheme.onSurface, Modifier.weight(1f))
            // Live average energy consumption (ElectricStatusVo.averPowerConsumption); unit is the
            // car's own — assume kWh/100km. "Ø" = average (compact so the label stays on ONE line in
            // the narrow 1/4-width stat column, instead of wrapping like "Avg · kWh/100km" did).
            StatItem(stringResource(R.string.vehicle_stat_avg_consumption), elec?.avgConsumption?.let { fmt1(it) } ?: dash, MaterialTheme.colorScheme.onSurface, Modifier.weight(1f))
        }
        VehicleReportRow(statusLine, deps.vehicleState.foregroundRefresh::requestAll,
            Modifier.padding(horizontal = 20.dp))
        Divider()

        Column(Modifier.padding(horizontal = 18.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            // Quick actions - a 4-column grid that REFLOWS. Only supported tiles are emitted (per-VIN
            // capabilities: fridge/frunk drop out when absent), then packed left-to-right into rows of
            // 4 so there are no holes. A short final row is centred (half-weight spacers on each side)
            // so its tiles keep the same 1/4 width instead of stretching. Actuating tiles route through
            // deps.vehicleControl (BLE-first, cloud fallback). Trunk is ALWAYS shown; its sheet offers
            // Open/Close on a powered tailgate, else latch unlock/lock, and reflects live state.
            val tiles = buildList<@Composable RowScope.() -> Unit> {
                add {
                    Ctl(
                        if (locked == false) Icons.Filled.LockOpen else Icons.Filled.Lock,
                        lockLabel, tint = lockTint, active = locked != null, enabled = locked != null && !lockBusy,
                        modifier = Modifier.weight(1f),
                    ) { tapDoor() }
                }
                add { Ctl(climateIcon, stringResource(R.string.vehicle_climate), tint = climateTint, active = acOn == true, modifier = Modifier.weight(1f)) { showClimate = true } }
                // Always open the sheet — charge limit, battery pre-conditioning (a PRE-charge action)
                // and the charge-port control all live there, so it must be reachable when unplugged too.
                add { ChargeCtl(charging, plugged, soc, powerKw, elec?.chargePhases, elec?.timeToFullyCharged, Modifier.weight(1f)) { showCharge = true } }
                add { Ctl(windowIcon, windowLabel, tint = windowTint, active = windowsOpen, modifier = Modifier.weight(1f)) { showWindows = true } }
                // Combined locator: the ONE signal action the key session can fire directly (DK 0x03 =
                // flash + honk together), so it's BLE-first (instant in range) with cloud fallback.
                for (mode in findModes) {
                    add { Ctl(mode.icon, stringResource(mode.label), modifier = Modifier.weight(1f)) {
                        heroFx.onCommand(scope, mode.command)
                        fireVehicle(mode.command)
                    } }
                }
                // Trunk: one tap, no sheet; what it does is worked out above (trunkCmd / trunkLabel).
                add {
                    Ctl(Icons.Filled.Luggage, trunkLabel, tint = Brand.energy, active = trunkOpen, modifier = Modifier.weight(1f)) {
                        heroFx.onCommand(scope, trunkCmd)
                        fireVehicle(trunkCmd)
                    }
                }
                if (caps.fridge) add { Ctl(Icons.Filled.Kitchen, stringResource(R.string.vehicle_fridge), tint = Brand.accent, active = fridgeOn == true, modifier = Modifier.weight(1f), onClick = ::openFridge) }
                if (caps.frunk) add { Ctl(Icons.Filled.Inventory2, stringResource(R.string.vehicle_frunk), modifier = Modifier.weight(1f)) { heroFx.onCommand(scope, Command.FRONT_TRUNK); fireVehicle(Command.FRONT_TRUNK) } }
            }
            tiles.chunked(4).forEach { rowTiles ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    val pad = (4 - rowTiles.size) / 2f     // centre a short final row without stretching its tiles
                    if (pad > 0f) Spacer(Modifier.weight(pad))
                    rowTiles.forEach { tile -> tile() }
                    if (pad > 0f) Spacer(Modifier.weight(pad))
                }
            }
        }

        // tyres — real values: MaintenanceStatusVo.tyreStatus* is pressure in kPa.
        SectionLabel(ctx.getString(R.string.vehicle_tyre_pressure, Units.pressureSuffix(cfg.pressureUnit)))
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Tyre(stringResource(R.string.vehicle_pos_front_l), maint?.tyreStatusDriver, cfg.pressureUnit, Modifier.weight(1f)); Tyre(stringResource(R.string.vehicle_pos_front_r), maint?.tyreStatusPassenger, cfg.pressureUnit, Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Tyre(stringResource(R.string.vehicle_pos_rear_l), maint?.tyreStatusDriverRear, cfg.pressureUnit, Modifier.weight(1f)); Tyre(stringResource(R.string.vehicle_pos_rear_r), maint?.tyreStatusPassengerRear, cfg.pressureUnit, Modifier.weight(1f))
        }

        // Vehicle stats - odometer, next scheduled service (distance + time), and the 12 V auxiliary
        // battery. All from maintenanceStatus in the live status; shown only when the car reports them.
        maint?.let { m ->
            val odo = m.odometer?.let { Units.distance(it.toDouble(), cfg.distanceUnit) }
            val svcKm = m.distanceToService?.let { Units.distance(it.toDouble(), cfg.distanceUnit) }
            val svcTime = m.daysToService?.let { d -> if (d >= 60) ctx.getString(R.string.vehicle_service_months, d / 30) else ctx.getString(R.string.vehicle_service_days, d) }
            val lvBatt = m.lowVoltageBattery
            val volts = lvBatt?.let { ctx.getString(R.string.vehicle_volts, "%.1f".format(it)) }
            if (odo != null || svcKm != null || svcTime != null || volts != null) {
                SectionLabel(stringResource(R.string.vehicle_section_vehicle))
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatItem(stringResource(R.string.vehicle_stat_odometer), odo ?: dash, MaterialTheme.colorScheme.onSurface, Modifier.weight(1f))
                    // 12 V rests ~12.4-12.8 V (higher while the DC-DC is charging it); warn under ~11.9 V,
                    // where a weak/flat aux battery can leave the car unable to wake or start.
                    StatItem(stringResource(R.string.vehicle_stat_12v), volts ?: dash,
                        if (lvBatt != null && lvBatt < 11.9) Brand.energy else Brand.good,
                        Modifier.weight(1f))
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatItem(stringResource(R.string.vehicle_stat_service_in), svcKm ?: dash, MaterialTheme.colorScheme.onSurface, Modifier.weight(1f))
                    StatItem(stringResource(R.string.vehicle_stat_service_due), svcTime ?: dash, MaterialTheme.colorScheme.onSurface, Modifier.weight(1f))
                }
            }
        }
        }   // classic look
        VehicleConnectivitySection(
            deps, cfg,
            Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
        )
    }
    }

    if (showCharge) ChargeSheet(status, soc, powerKw, charging, plugged, elec, caps.batteryConditioning,
        confirmedLimit = chargeLimitPct, pendingLimit = pendingChargeLimit, limitError = chargeLimitError,
        currentRange = caps.acCurrentRange.takeIf { cfg.devMode }, vin = cfg.vin,
        range = rangeStr?.let { s -> s.toDoubleOrNull()?.let { Units.distance(it, cfg.distanceUnit) } ?: ctx.getString(R.string.vehicle_range_km, s) },
        feedback = actionFeedback, onCmd = { c, extra -> fireVehicle(c, extra, fromSheet = true) },
        portSupported = if (caps.known) caps.chargeCover else selection?.let { WidgetVehicle.portControl(ctx, it) } ?: (elec?.chargePortOpen != null),
        onRefresh = { deps.vehicleState.foregroundRefresh.request(VehicleReading.STATUS) },
        onLimitSet = ::setChargeLimit,
        onDismiss = { showCharge = false })
    if (showClimate) ClimateSheet(climate = climate, tempUnit = cfg.tempUnit,
        initialTemp = targetTemp, capabilities = caps.climateControls, rightHandDrive = rhd,
        onRefresh = { deps.vehicleState.foregroundRefresh.request(VehicleReading.STATUS) },
        onTempChange = { t -> targetTemp = t; writeTargetTemp(ctx, selection, t) },
        feedback = actionFeedback, onCmd = { c, extra -> fireVehicle(c, extra, fromSheet = true) }, onDismiss = { showClimate = false })
    // Window/trunk actions close the sheet first, THEN fire — the snackbar host lives behind the modal
    // sheet, so a toast raised while the sheet is open isn't visible until it's dismissed.
    if (editingShortcuts) VehicleShortcutSettings(deps.config, cfg) { editingShortcuts = false }
    if (showLock) StudioSheet({ showLock = false }, stringResource(R.string.vehicle_stat_central_lock)) {
        if (locked == null) Text(lockLabel, color = Brand.muted)
        else if (locked && !cfg.slideToUnlock) {
            StudioButton(stringResource(R.string.vehicle_unlock), Modifier.fillMaxWidth(), enabled = !lockBusy) {
                door(false)
            }
        } else SlideToLock(locked, lockBusy) { door(!locked) }
    }
    if (showTrunk) {
        StudioTrunkSheet(
            modelKey = model.key.takeUnless { info == null },
            paint = paint.color,
            trunkOpen = trunkOpen,
            trunkAttention = trunkOpen || trunk.locked == false,
            trunkStatus = trunkStatus,
            trunkPowered = trunkPowered,
            actionLabel = trunkLabel,
            onAction = {
                if (showTrunk) {
                    showTrunk = false
                    heroFx.onCommand(scope, trunkCmd)
                    fireVehicle(trunkCmd)
                }
            },
            onDismiss = { showTrunk = false },
        )
    }
    if (showWindows) WindowsSheet(
        windows = caps.windowControls, sunroof = caps.canMoveRoofGlass(cfg.countryCode, cfg.vin, info), sunshade = caps.sunshade,
        windowState = windowState, sunroofOpen = climate?.reportedSunroofOpen, shadeState = climate.roofShadeState,
        modelKey = model.key.takeUnless { info == null }, paint = paint.color,
        onCmd = { c, _ -> showWindows = false; heroFx.onCommand(scope, c); fireVehicle(c) },
        onDismiss = { showWindows = false })
    if (showFridge && fridgeProtocol != null) FridgeSheet(
        isOn = fridgeOn,
        initialTemp = fridgeTemp,
        tempUnit = cfg.tempUnit,
        temperatureLimits = fridgeTemperatureLimits,
        currentTemp = fridgeCurrentTemp,
        showCurrentTemp = fridgeProtocol == FridgeProtocol.ZAJ,
        onRefresh = { deps.vehicleState.foregroundRefresh.request(VehicleReading.FRIDGE) },
        initialThermostat = fridgeThermostat,
        showThermostat = fridgeProtocol == FridgeProtocol.ZAE || caps.fridgeThermostat,
        durationMinutes = if (fridgeProtocol == FridgeProtocol.ZAJ) {
            fridgeTimerDraft.takeUnless { fridgeOn == true } ?: fridgeDuration ?: DEFAULT_FRIDGE_DURATION_MINUTES
        } else null,
        busy = fridgeLoading || fridgeSending,
        checkingChange = (fridgeSending && fridgeProtocol == FridgeProtocol.ZAJ) || (pendingFridge != null && !slowFridgeReport),
        outcome = if (pendingFridge != null && slowFridgeReport) R.string.result_unconfirmed else fridgeOutcome, error = fridgeError ?: fridgeReadError,
        onTimerDraft = { fridgeTimerDraft = it },
        onTempChange = { temp ->
            if (fridgeProtocol == FridgeProtocol.ZAE) writeFridgeTemp(ctx, selection?.key, temp)
        },
        onCmd = { on, temp, thermostat, duration ->
            if (!fridgeLoading && !fridgeSending) {
                val wasOn = fridgeOn
                fridgeOutcome = null
                fridgeSending = true
                pendingFridge = null
                fridgeError = null
                val fridgeVin = cfg.vin
                scope.launch {
                    try {
                        if (WidgetSelection.from(deps.config.current()) != selection) return@launch
                        traceFridgeRequest(ActionSource.APP, on)
                        val result = deps.control.sendFridge(
                            fridgeProtocol, on, temp, thermostat, duration, fridgeTemperatureLimits, fridgeVin,
                        )
                        if (WidgetSelection.from(deps.config.current()) != selection) return@launch
                        when (result) {
                            is CallResult.Ok -> {
                                when (val change = result.value) {
                                    is FridgeChange.Confirmed -> {
                                        applyReportedSettings(change.status)
                                        fridgeOutcome = when {
                                            !on -> R.string.result_fridge_off
                                            wasOn != true -> R.string.result_fridge_on
                                            else -> R.string.result_fridge_settings
                                        }
                                    }
                                    is FridgeChange.AwaitingReport -> pendingFridge = change
                                    FridgeChange.AcceptedWithoutReadback -> {
                                        fridgeOutcome = R.string.result_fridge_no_readback
                                        fridgeOn = on
                                        fridgeTemp = temp
                                        fridgeThermostat = thermostat
                                        writeFridgeOn(ctx, selection?.key, on)
                                    }
                                }
                            }
                            is CallResult.Err -> fridgeError = result.message
                        }
                    } finally {
                        fridgeSending = false
                    }
                }
            }
        },
        onDismiss = { showFridge = false })
}

/**
 * Calm banner shown when the online heartbeat keeps getting a 401 / 079020 "Invalid token" - almost
 * always the WRONG region selected (see [com.openzeekr.app.remote.AuthAlertState]). Hidden until a run
 * of consecutive rejections, so a single blip never flashes it. Offers a one-tap "Re-check now" that
 * wakes the heartbeat loop immediately; the banner clears itself the moment auth succeeds again.
 */
@Composable
private fun AuthAlertBanner(deps: Deps) {
    val alert by deps.authAlert.state.collectAsState()
    var rechecking by remember { mutableStateOf(false) }
    // Drop the "re-checking" spinner once the alert state changes - i.e. the triggered heartbeat came
    // back (success clears the banner; a fresh rejection bumps consecutiveFailures). Either re-enables
    // the button so the user isn't stuck on a disabled spinner after a failed re-check. Declared BEFORE
    // the early-return so it still resets when a success hides the banner.
    LaunchedEffect(alert) { rechecking = false }
    if (!alert.showBanner) return
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)
            .clip(RoundedCornerShape(14.dp)).background(Brand.crit.copy(alpha = 0.14f))
            .border(1.dp, Brand.crit.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
            .padding(14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.Warning, null, tint = Brand.crit, modifier = Modifier.size(22.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.vehicle_auth_banner_title), fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            Text(stringResource(R.string.vehicle_auth_banner_body), color = Brand.muted, fontSize = 12.sp)
        }
        Button(
            onClick = { rechecking = true; deps.requestAuthRecheck() },
            enabled = !rechecking,
            colors = if (Brand.isStudio) ButtonDefaults.buttonColors(containerColor = Brand.crit, contentColor = Brand.onCrit)
                else ButtonDefaults.buttonColors(containerColor = Brand.crit),
        ) {
            if (rechecking) CircularProgressIndicator(Modifier.size(16.dp), color = if (Brand.isStudio) Brand.onCrit else Color.White, strokeWidth = 2.dp)
            else Text(stringResource(R.string.vehicle_auth_recheck), fontSize = 13.sp)
        }
    }
}

@Composable
private fun Hero(
    model: CarModel, paint: PaintColor, charging: Boolean, soc: Float?, powerKw: Double?,
    driving: Boolean = false, speedNum: Int? = null, speedUnit: String = "km/h", loading: Boolean = false,
) {
    val trans = if (charging && !loading) rememberInfiniteTransition(label = "charge") else null
    val breathe = trans?.animateFloat(0.04f, 0.24f, infiniteRepeatable(tween(2400), RepeatMode.Reverse), label = "breathe")
    Box(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)
            .height(196.dp).clip(RoundedCornerShape(22.dp))
            .background(if (loading) SolidColor(Brand.surface2) else Brand.paintCard(paint.color)),
    ) {
        if (loading) {
            CircularProgressIndicator(Modifier.size(34.dp).align(Alignment.Center), color = Brand.muted, strokeWidth = 3.dp)
            Row(Modifier.align(Alignment.BottomStart).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.vehicle_loading), color = Brand.muted, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
            }
            return@Box
        }
        if (charging) Box(Modifier.matchParentSize().background(Brand.energy.copy(alpha = breathe?.value ?: 0f)))
        // Stock press render (white car) on the paint-tinted card.
        StaticVehicleArtwork(model, Modifier.fillMaxWidth().align(Alignment.Center).padding(horizontal = 4.dp).aspectRatio(2f))
        // Being driven: a live-speed badge in the top-right corner (falls back to a "Driving" chip when the
        // car is on but not reporting a road speed). Distinguishes an in-use car from a parked/idle one.
        if (driving) HeroSpeedBadge(speedNum, speedUnit, Modifier.align(Alignment.TopEnd).padding(12.dp))
        if (trans != null && soc != null) {
            val phase by trans.animateFloat(0f, 1f, infiniteRepeatable(tween(1400, easing = LinearEasing), RepeatMode.Restart), label = "soc")
            val shimmer = Brush.linearGradient(
                0f to Brand.energy.copy(alpha = .55f), 0.5f to Color.White.copy(alpha = .85f), 1f to Brand.energy.copy(alpha = .55f),
                start = Offset(-160f + phase * 320f, 0f), end = Offset(phase * 320f, 0f), tileMode = TileMode.Mirror)
            Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(4.dp).background(Color.White.copy(alpha = .10f))) {
                Box(Modifier.fillMaxWidth(soc / 100f).height(4.dp).background(shimmer))
            }
        }
    }
}

/** Live-speed badge shown on the hero while the car is being driven (a "Driving" chip when no speed is reported). */
@Composable
internal fun HeroSpeedBadge(speedNum: Int?, speedUnit: String, modifier: Modifier = Modifier) {
    Row(
        modifier.clip(RoundedCornerShape(14.dp))
            .background(Color.Black.copy(alpha = .38f)).padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (speedNum != null) {
            Text("$speedNum", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
            Text(speedUnit, color = Color.White.copy(alpha = .85f), fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 3.dp))
        } else {
            Text(stringResource(R.string.vehicle_driving), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun StatItem(label: String, value: String, color: Color, modifier: Modifier = Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        // Value must stay on ONE line - shrink to fit the (1/N-width) column instead of wrapping
        // ("Locke\nd", "578\nkm") on large display-size / font-scale phones.
        AutoSizeText(value, color = color, maxFontSize = 19.sp, minFontSize = 12.sp,
            fontWeight = FontWeight.Bold, modifier = Modifier.fillMaxWidth())
        // Long labels ("Central lock", "Ø kWh/100km") may take two lines, but centred and capped so
        // they never push the layout around.
        Text(label, color = Brand.muted, fontSize = 11.sp, textAlign = TextAlign.Center,
            maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun Ctl(icon: ImageVector, label: String, tint: Color = MaterialTheme.colorScheme.onSurface,
                active: Boolean = false, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Column(modifier.clickable(enabled = enabled, onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(60.dp).clip(CircleShape)
            .background(if (active) tint.copy(alpha = .16f) else Brand.surface2)
            .border(1.dp, if (active) tint else Brand.line, CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, label, tint = if (active) tint else MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(24.dp))
        }
        // Tile caption: allow two centred lines, capped, so "Charge & more" doesn't overflow its column
        // on a narrow / large-display phone.
        Text(label, color = Brand.muted, fontSize = 11.sp, textAlign = TextAlign.Center,
            maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 13.sp, modifier = Modifier.fillMaxWidth())
    }
}

/** "6.4 kW · 3-phase" (or just "6.4 kW" when the phase count is unknown / DC), or null when no power. */
internal fun chargePowerLabel(context: Context, powerKw: Double?, phases: Int?): String? =
    powerKw?.let { context.getString(R.string.vehicle_charge_power_kw, fmt1(it)) + (phases?.let { p -> context.getString(R.string.vehicle_charge_phase_suffix, p) } ?: "") }

@Composable
private fun ChargeCtl(
    charging: Boolean, plugged: Boolean, soc: Float?, powerKw: Double?, phases: Int? = null,
    timeToFullMin: Int? = null, modifier: Modifier = Modifier, onClick: () -> Unit,
) {
    val context = LocalContext.current
    Column(modifier.clickable(onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(60.dp), contentAlignment = Alignment.Center) {
            if (charging && soc != null) {
                Canvas(Modifier.size(60.dp)) {
                    val sw = 4.dp.toPx()
                    drawArc(Color.White.copy(alpha = .13f), -90f, 360f, false, style = Stroke(sw, cap = StrokeCap.Round))
                    drawArc(Brand.energy, -90f, 360f * (soc / 100f), false, style = Stroke(sw, cap = StrokeCap.Round))
                }
            } else {
                Box(Modifier.size(60.dp).clip(CircleShape).background(Brand.surface2).border(1.dp, Brand.line, CircleShape))
            }
            Icon(Icons.Filled.Bolt.takeIf { charging } ?: Icons.Filled.Power, stringResource(R.string.vehicle_charging),
                tint = if (charging) Brand.energy else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(if (charging) 18.dp else 24.dp))
        }
        Text(
            // Idle label hints that the sheet holds ALL the charge settings (limit, scheduled charging,
            // battery pre-conditioning, port open/close), which users missed under the bare "Charge port".
            when { charging -> chargePowerLabel(context, powerKw, phases) ?: stringResource(R.string.vehicle_charging); plugged -> stringResource(R.string.vehicle_status_plugged_in); else -> stringResource(R.string.vehicle_charge_and_more) },
            // Match the lightning-bolt colour while charging (energy amber); muted otherwise.
            color = if (charging) Brand.energy else Brand.muted, fontSize = 11.sp, textAlign = TextAlign.Center,
        )
        // Live countdown to a full/limited charge, ticking down under the bolt (car reports minutes).
        if (charging) chargeCountdown(timeToFullMin)?.let {
            Text(stringResource(R.string.vehicle_time_to_full, it), color = Brand.energy, fontSize = 10.5.sp,
                fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
        }
    }
}

/**
 * A local countdown string for the remaining charge time. Anchors on the car's [totalMinutes]
 * estimate and ticks down every second until the next status poll re-anchors it. Shows "H:MM" over
 * an hour (updates each minute) and "M:SS" under an hour (visibly ticks). null when not charging /
 * no estimate.
 */
@Composable
internal fun chargeCountdown(totalMinutes: Int?): String? {
    if (totalMinutes == null || totalMinutes <= 0) return null
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val anchorMs = remember(totalMinutes) { android.os.SystemClock.elapsedRealtime() }
    var now by remember(totalMinutes) { mutableStateOf(anchorMs) }
    LaunchedEffect(totalMinutes, owner) {
        owner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            while (true) {
                now = android.os.SystemClock.elapsedRealtime()
                val left = totalMinutes * 60_000L - (now - anchorMs)
                if (left <= 0) break
                delay(if (left > 3_600_000L) (left - 1) % 60_000L + 1 else (left - 1) % 1000L + 1)
            }
        }
    }
    val remaining = (totalMinutes * 60L - (now - anchorMs) / 1000L).coerceAtLeast(0L)
    val h = remaining / 3600; val m = (remaining % 3600) / 60; val s = remaining % 60
    return if (h > 0) stringResource(R.string.vehicle_countdown_hours, "%d:%02d".format(h, m)) else "%d:%02d".format(m, s)
}

@Composable
private fun Tyre(pos: String, kpa: String?, unit: String, modifier: Modifier = Modifier) {
    val kpaV = kpa?.toDoubleOrNull()
    val warn = kpaV != null && kpaV < 220.0   // < ~2.2 bar
    Row(modifier.clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surface)
        .padding(horizontal = 12.dp, vertical = 9.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(pos, color = Brand.muted, fontSize = 11.sp)
        Text(kpaV?.let { Units.pressure(it, unit) } ?: stringResource(R.string.vehicle_dash), color = if (warn) Brand.energy else MaterialTheme.colorScheme.onSurface,
            fontSize = 14.sp, fontWeight = FontWeight.Bold)
    }
}

/** A reading such as "15.6" as a whole number, or null when it is missing, unreadable or not above zero. */
private fun wholeOrNull(v: String?): Int? = v?.toDoubleOrNull()?.takeIf { it > 0.0 }?.let { kotlin.math.round(it).toInt() }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChargeSheet(
    status: VehicleStatusBean?, soc: Float?, powerKw: Double?,
    charging: Boolean, plugged: Boolean, elec: ElectricStatusVo?, batteryConditioning: Boolean,
    feedback: @Composable () -> Unit,
    portSupported: Boolean, onRefresh: () -> Unit,
    confirmedLimit: Float?,
    pendingLimit: Int?,
    limitError: String?,
    currentRange: IntRange?, vin: String,
    /** Range in the user's unit (Studio look). */
    range: String? = null,
    onCmd: (Command, List<ServiceParameter>) -> Unit,
    onLimitSet: (Int) -> Unit = {}, onDismiss: () -> Unit,
) {
    val sheet = rememberModalBottomSheetState()
    val context = LocalContext.current
    val dash = stringResource(R.string.vehicle_dash)
    val portOpen = elec?.chargePortOpen
    val action = elec?.availableChargeAction
    val statusLabel = stringResource(when {
        charging -> R.string.vehicle_charging
        elec?.reportedPluggedIn == null -> R.string.vehicle_status_unknown
        plugged -> R.string.vehicle_status_plugged_in
        else -> R.string.vehicle_status_unplugged
    })
    var draftLimit by remember { mutableStateOf<Float?>(null) }
    val ampsMin = currentRange?.first ?: 0
    val ampsMax = currentRange?.last ?: 0
    var amps by remember(vin, currentRange, elec?.acSettingCurrent, elec?.chargeIAct) {
        val seed = (elec?.acSettingCurrent?.toDoubleOrNull() ?: elec?.chargeIAct?.toDoubleOrNull())
            ?.takeIf { it.isFinite() }?.let { kotlin.math.round(it).toInt() } ?: 16
        mutableStateOf(seed.coerceIn(ampsMin, ampsMax))
    }
    if (Brand.isStudio) {
        StudioSheet(onDismiss, stringResource(R.string.vehicle_charging), trailing = {
            StudioPill(
                statusLabel,
                when { charging -> Brand.energy; plugged -> Brand.accent; else -> Brand.muted },
            )
        }) {
            feedback()
            StudioChargeBody(
                StudioChargeState(
                    soc = soc, range = range, charging = charging, powerKw = powerKw, phases = elec?.chargePhases,
                    amps = wholeOrNull(elec?.dcChargePileIAct) ?: wholeOrNull(elec?.chargeIAct),
                    volts = wholeOrNull(elec?.dcChargePileUAct) ?: wholeOrNull(elec?.chargeUAct),
                    timeToFullMin = elec?.timeToFullyCharged, limitPct = confirmedLimit,
                    pendingLimit = pendingLimit, limitError = limitError,
                    batteryConditioning = batteryConditioning, preheatOn = elec?.hvBatteryPreHeatingActive, portOpen = portOpen, portSupported = portSupported, action = action, currentRange = currentRange,
                    carAmpsLine = elec?.acSettingCurrent?.let { context.getString(R.string.vehicle_car_reports_amps, it) }
                        ?: stringResource(R.string.vehicle_car_reports_not_set),
                    setAmps = amps,
                ),
                StudioChargeActions(
                    onLimit = onLimitSet,
                    onPreheat = { on -> onCmd(if (on) Command.BATTERY_PREHEAT_ON else Command.BATTERY_PREHEAT_OFF, emptyList()) },
                    onRefresh = onRefresh,
                    onPortOpen = { onCmd(Command.CHARGE_LID_OPEN, emptyList()) },
                    onPortClose = { onCmd(Command.CHARGE_LID_CLOSE, emptyList()) },
                    onAmpsDown = { amps = (amps - 1).coerceAtLeast(ampsMin) },
                    onAmpsUp = { amps = (amps + 1).coerceAtMost(ampsMax) },
                    onSetAmps = { onCmd(Command.SET_CHARGE_CURRENT, listOf(ServiceParameter("rcs.ac.current", amps.toString()))) },
                    onStart = { onCmd(Command.CHARGING_ON, emptyList()) },
                    onStop = { onCmd(Command.CHARGING_OFF, emptyList()) },
                ),
            )
        }
        return
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(horizontal = 22.dp).padding(bottom = 26.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            feedback()
            Text(stringResource(R.string.vehicle_charging), fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(soc?.let { context.getString(R.string.vehicle_pct, fmt(it)) } ?: dash, fontSize = 30.sp, fontWeight = FontWeight.Bold)
                Column(horizontalAlignment = Alignment.End) {
                    Text(if (charging) (chargePowerLabel(context, powerKw, elec?.chargePhases) ?: stringResource(R.string.vehicle_charging)) else statusLabel,
                        color = if (charging) Brand.energy else Brand.muted, fontWeight = FontWeight.SemiBold)
                    status?.additionalVehicleStatus?.electricVehicleStatus?.distanceToEmptyOnBatteryOnly?.let { Text(stringResource(R.string.vehicle_km_range, it), color = Brand.muted, fontSize = 12.sp) }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringResource(R.string.vehicle_charge_limit_target), fontWeight = FontWeight.SemiBold)
                Text(chargeLimitValue(draftLimit ?: confirmedLimit), color = Brand.muted, fontWeight = FontWeight.SemiBold)
            }
            if (pendingLimit != null) Text(stringResource(R.string.vehicle_charge_limit_pending, pendingLimit), color = Brand.muted)
            limitError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            val sliderLimit = draftLimit ?: confirmedLimit ?: 50f
            Slider(value = sliderLimit, onValueChange = { draftLimit = it.coerceAtLeast(50f) },
                enabled = pendingLimit == null, valueRange = 0f..100f, steps = 19,
                onValueChangeFinished = {
                    draftLimit?.roundToInt()?.let(onLimitSet)
                    draftLimit = null
                },
                colors = SliderDefaults.colors(thumbColor = Brand.good, activeTrackColor = Brand.good),
                // Slim, green track. Fill fraction = limit/100 (absolute %), so thumb (positioned by
                // the 0–100 value) and fill edge coincide. The tick at 50% shows the min floor.
                thumb = { Box(Modifier.size(15.dp).clip(CircleShape)
                        .background(if (draftLimit != null || confirmedLimit != null) Brand.good else Brand.faint)) },
                track = {
                    Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(Brand.line)) {
                        Box(Modifier.fillMaxWidth(((draftLimit ?: confirmedLimit ?: 0f) / 100f).coerceIn(0f, 1f)).height(4.dp).clip(CircleShape).background(Brand.good))
                        // Min-floor marker at 50% — a dark tick that pokes through the fill.
                        Box(Modifier.fillMaxWidth(0.5f), contentAlignment = Alignment.CenterEnd) {
                            Box(Modifier.size(width = 2.dp, height = 10.dp).background(MaterialTheme.colorScheme.surface))
                        }
                    }
                })
            if (currentRange != null) {
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.vehicle_ac_current_title), fontWeight = FontWeight.SemiBold)
                        Text(elec?.acSettingCurrent?.let { context.getString(R.string.vehicle_car_reports_amps, it) } ?: stringResource(R.string.vehicle_car_reports_not_set),
                            color = Brand.muted, fontSize = 11.5.sp)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StepBtn(stringResource(R.string.vehicle_step_minus), amps > ampsMin) { amps = (amps - 1).coerceAtLeast(ampsMin) }
                        Text(stringResource(R.string.vehicle_amps, amps), fontWeight = FontWeight.Bold, fontSize = 16.sp, modifier = Modifier.widthIn(min = 44.dp), textAlign = TextAlign.Center)
                        StepBtn(stringResource(R.string.vehicle_step_plus), amps < ampsMax) { amps = (amps + 1).coerceAtMost(ampsMax) }
                    }
                }
                PrimaryButton(stringResource(R.string.vehicle_set_charge_current, amps), Modifier.fillMaxWidth().padding(top = 4.dp)) {
                    onCmd(Command.SET_CHARGE_CURRENT, listOf(ServiceParameter("rcs.ac.current", amps.toString())))
                }
            }

            if (batteryConditioning && elec?.hvBatteryPreHeatingActive == null) Text(stringResource(R.string.battery_temp_unknown))
            if (batteryConditioning && elec?.hvBatteryPreHeatingActive != null) SheetToggleRow(stringResource(R.string.vehicle_batt_temp_title), stringResource(R.string.vehicle_batt_temp_subtitle),
                checked = elec?.hvBatteryPreHeatingActive == true) { on ->
                onCmd(if (on) Command.BATTERY_PREHEAT_ON else Command.BATTERY_PREHEAT_OFF, emptyList())
            }
            if (portSupported) {
                Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(stringResource(R.string.vehicle_charge_port), fontWeight = FontWeight.SemiBold)
                    VehicleReadButton(onRefresh)
                    Text(stringResource(when (portOpen) { true -> R.string.vehicle_label_open; false -> R.string.vehicle_label_closed; null -> R.string.vehicle_status_unknown }), color = if (portOpen == true) Brand.good else Brand.muted, fontWeight = FontWeight.SemiBold)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    GhostButton(stringResource(R.string.vehicle_open_port), Modifier.weight(1f), enabled = action == ChargeAction.OPEN_PORT, tint = Brand.good) { onCmd(Command.CHARGE_LID_OPEN, emptyList()) }
                    GhostButton(stringResource(R.string.vehicle_close_port), Modifier.weight(1f), enabled = action == ChargeAction.CLOSE_PORT) { onCmd(Command.CHARGE_LID_CLOSE, emptyList()) }
                }
            }
            val button = Modifier.fillMaxWidth().padding(top = 12.dp)
            when (action) {
                ChargeAction.STOP -> GhostButton(stringResource(R.string.vehicle_stop_charging), button, tint = Brand.crit) { onCmd(Command.CHARGING_OFF, emptyList()) }
                ChargeAction.START -> PrimaryButton(stringResource(R.string.vehicle_start_charging), button) { onCmd(Command.CHARGING_ON, emptyList()) }
                null -> GhostButton(stringResource(R.string.ctrl_refresh), button, onClick = onRefresh)
                else -> Unit
            }
        }
    }
}

internal val RoofShadeState.label: Int get() = when (this) {
    RoofShadeState.OPEN -> R.string.vehicle_label_open
    RoofShadeState.CLOSED -> R.string.vehicle_label_closed
    RoofShadeState.MIXED -> R.string.roof_shades_mixed
    RoofShadeState.UNKNOWN -> R.string.vehicle_status_unknown
}

/** The Singapore 009 has fixed roof glass even if its capability list includes a skylight. */
internal fun VehicleCapabilities.canMoveRoofGlass(country: String, vin: String, info: VehicleInfo?): Boolean {
    if (!country.equals("SG", ignoreCase = true)) return sunroof
    if (!sunroof || info == null || info.vin != vin) return false
    if (info.model.isNullOrBlank() && info.appModelCode.isNullOrBlank() && info.appInnerCode.isNullOrBlank()) return false
    return CarCatalog.findModel(info.model, info.appModelCode, info.appInnerCode)?.key != "009"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WindowsSheet(
    windows: WindowControls, sunroof: Boolean, sunshade: Boolean,
    windowState: WindowState, sunroofOpen: Boolean?, shadeState: RoofShadeState,
    onCmd: (Command, String) -> Unit, onDismiss: () -> Unit,
    modelKey: String? = null, paint: Color = Brand.accent,
) {
    if (Brand.isStudio) {
        StudioWindowsSheet(windows, sunroof, sunshade, windowState, sunroofOpen, shadeState, onCmd, onDismiss, modelKey, paint)
        return
    }
    val sheet = rememberModalBottomSheetState()
    val context = LocalContext.current
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(horizontal = 22.dp).padding(bottom = 26.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.vehicle_label_windows), fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text(stringResource(windowState.label),
                    color = if (windowState == WindowState.OPEN) Brand.energy else Brand.muted, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            }
            if (windows.openClose || windows.vent) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                // Filled = the current state (from winPos%): fully-down → Open, cracked → Vent, else Close.
                if (windows.openClose) StateBtn(stringResource(R.string.vehicle_label_open), active = windowState == WindowState.OPEN, Modifier.weight(1f)) { onCmd(Command.WINDOW_OPEN, context.getString(R.string.vehicle_cmd_windows_open)) }
                if (windows.vent) StateBtn(stringResource(R.string.vehicle_label_vent), active = windowState == WindowState.VENTING, Modifier.weight(1f)) { onCmd(Command.WINDOW_VENT, context.getString(R.string.vehicle_cmd_windows_vent)) }
                if (windows.openClose) StateBtn(stringResource(R.string.vehicle_label_close), active = windowState == WindowState.CLOSED, Modifier.weight(1f), tint = Brand.good) { onCmd(Command.WINDOW_CLOSE, context.getString(R.string.vehicle_cmd_windows_close)) }
            }
            if (sunroof) {
                Text(stringResource(R.string.vehicle_sunroof), color = Brand.muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    StateBtn(stringResource(R.string.vehicle_label_open), active = sunroofOpen == true, Modifier.weight(1f)) { onCmd(Command.SUNROOF_OPEN, context.getString(R.string.vehicle_cmd_sunroof_open)) }
                    StateBtn(stringResource(R.string.vehicle_label_close), active = sunroofOpen == false, Modifier.weight(1f), tint = Brand.good) { onCmd(Command.SUNROOF_CLOSE, context.getString(R.string.vehicle_cmd_sunroof_close)) }
                }
            }
            if (sunshade) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(stringResource(R.string.vehicle_sunshade), color = Brand.muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Text(stringResource(shadeState.label), color = Brand.muted, fontSize = 13.sp)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    GhostButton(stringResource(R.string.vehicle_label_open), Modifier.weight(1f)) { onCmd(Command.SUNSHADE_OPEN, context.getString(R.string.vehicle_cmd_sunshade_open)) }
                    GhostButton(stringResource(R.string.vehicle_label_close), Modifier.weight(1f), tint = Brand.good) { onCmd(Command.SUNSHADE_CLOSE, context.getString(R.string.vehicle_cmd_sunshade_close)) }
                }
            }
        }
    }
}

/** Ghost button that becomes a filled PrimaryButton when it represents the current state. */
@Composable
private fun StateBtn(text: String, active: Boolean, modifier: Modifier = Modifier, tint: Color = Brand.accent, onClick: () -> Unit) {
    if (active) PrimaryButton(text, modifier, tint = tint, onClick = onClick)
    else GhostButton(text, modifier, tint = tint, onClick = onClick)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ClimateSheet(
    feedback: @Composable () -> Unit = {},
    climate: ClimateStatusVo?,
    tempUnit: String,
    initialTemp: Double,
    capabilities: ClimateCapabilities,
    rightHandDrive: Boolean,
    onRefresh: () -> Unit,
    onTempChange: (Double) -> Unit,
    onCmd: (Command, List<ServiceParameter>) -> Unit,
    onDismiss: () -> Unit,
) {
    // skipPartiallyExpanded → the sheet opens FULL height, so the whole cabin + the temperature bar
    // are visible at once (no half-height stop that hides the controls behind a swipe).
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var temp by remember { mutableStateOf(climate?.crSetTemp?.toDoubleOrNull()
        ?.takeIf { CabinSetpoint.supports(it) } ?: initialTemp) }
    // A/C ON + temperature as ONE explicit ZAF command (no reliance on AC_ON's base params + dedup).
    // WIRE value MUST be dot-decimal ("21.6"): the car rejects a locale comma ("21,6") — so format
    // AC.temp in Celsius with Locale.US regardless of the display preference.
    fun acOnParams() = listOf(
        ServiceParameter("AC", "true"),
        ServiceParameter("AC.temp", String.format(java.util.Locale.US, "%.1f", temp)),
        ServiceParameter("AC.duration", "15"),
    )
    val setpointScope = rememberCoroutineScope()
    var pendingSetpoint by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val sendClimate by rememberUpdatedState(onCmd)
    fun setTarget(value: Double, immediate: Boolean = false) {
        pendingSetpoint?.cancel()
        temp = value
        onTempChange(value)
        if (immediate) sendClimate(Command.CLIMATE_ZAF, acOnParams())
        else pendingSetpoint = setpointScope.launch {
            delay(600)
            sendClimate(Command.CLIMATE_ZAF, acOnParams())
        }
    }
    fun setPower(on: Boolean) {
        pendingSetpoint?.cancel()
        sendClimate(Command.CLIMATE_ZAF, if (on) acOnParams() else listOf(ServiceParameter("AC", "false")))
    }
    val locale = LocalConfiguration.current.locales[0]
    val cabinTemp = Units.temp(climate?.interiorTemp, tempUnit, locale)
    val outsideTemp = Units.temp(climate?.exteriorTemp, tempUnit, locale)
    val targetLabel = Units.temp(temp, tempUnit, locale)
    val acOn = climate?.preClimateActive
    fun toggleOrRefresh() {
        if (acOn == null) onRefresh() else setPower(!acOn)
    }
    val steering = rememberClimateToggle(climate?.steeringHeatOn)
    val ventilation = rememberClimateToggle(climate?.cabinVentilationOn)

    @Composable
    fun seat(position: ClimateSeat, label: Int, code: String, heat: String?, vent: String?): StudioSeat {
        val heatLevel = climateSeatLevel(heat)
        val ventLevel = climateSeatLevel(vent)
        var heatSeen by remember { mutableStateOf(false) }
        var ventSeen by remember { mutableStateOf(false) }
        LaunchedEffect(heatLevel, ventLevel) {
            if (heatLevel != null && heatLevel > 0) heatSeen = true
            if (ventLevel != null && ventLevel > 0) ventSeen = true
        }
        val showHeat = capabilities.canHeat(position, rightHandDrive, if (heatSeen) 1 else heatLevel)
        val showVent = capabilities.canVent(position, rightHandDrive, if (ventSeen) 1 else ventLevel)
        return StudioSeat(stringResource(label),
            rememberSeatControl(code, heatLevel, ventLevel, showHeat, showVent, onCmd), showHeat, showVent)
    }

    val driver = seat(ClimateSeat.DRIVER, R.string.vehicle_pos_driver, "11", climate?.drvHeatSts, climate?.drvVentDetail)
    val passenger = seat(ClimateSeat.PASSENGER, R.string.vehicle_pos_passenger, "19", climate?.passHeatingSts, climate?.passVentDetail)
    val rearLeft = seat(ClimateSeat.REAR_LEFT, R.string.sched_seat_rear_left, "21", climate?.rlHeatingSts, climate?.rlVentDetail)
    val rearRight = seat(ClimateSeat.REAR_RIGHT, R.string.sched_seat_rear_right, "29", climate?.rrHeatingSts, climate?.rrVentDetail)

    val thirdLeft = seat(ClimateSeat.THIRD_LEFT, R.string.sched_seat_third_left, "31", climate?.tlHeatLv, climate?.lrdVentDetail)
    val thirdRight = seat(ClimateSeat.THIRD_RIGHT, R.string.sched_seat_third_right, "39", climate?.trHeatLv, climate?.rrdVentDetail)

    fun setCabinVentilation() {
        ventilation.toggle { on -> onCmd(if (on) Command.CABIN_ON else Command.CABIN_OFF, emptyList()) }
    }

    fun setSteeringHeat() {
        steering.toggle { on -> onCmd(if (on) Command.STEER_WHEEL_ON else Command.STEER_WHEEL_OFF, emptyList()) }
    }
    val context = LocalContext.current
    val dash = stringResource(R.string.vehicle_dash)

    // The Studio page shows defrost as a tile; like the classic pill it starts from the car's report.
    val orderedSeats = (if (rightHandDrive) listOf(passenger, driver) else listOf(driver, passenger)) +
        listOf(rearLeft, rearRight, thirdLeft, thirdRight)
    val defrostOn = climate?.defrostOn == true
    // Flush only on user dismissal. A vehicle switch or sign-out must discard pending edits.
    ModalBottomSheet(onDismissRequest = {
        if (pendingSetpoint?.isActive == true) {
            pendingSetpoint?.cancel()
            pendingSetpoint = null
            sendClimate(Command.CLIMATE_ZAF, acOnParams())
        }
        orderedSeats.forEach { it.control.flush() }
        onDismiss()
    }, sheetState = sheet,
        containerColor = if (Brand.isStudio) Brand.bg else MaterialTheme.colorScheme.surface) {
        feedback()
        if (Brand.isStudio) {
            val heating = acOn == true && (climate?.interiorTemp?.toDoubleOrNull()?.let { it < temp } == true)
            StudioClimate(
                StudioClimateState(
                    cabinTemp = cabinTemp, outsideTemp = outsideTemp, acOn = acOn, acHeating = heating,
                    setTemp = targetLabel, setTempC = temp,
                    minTempC = CabinSetpoint.MIN, maxTempC = CabinSetpoint.MAX, stepTempC = CabinSetpoint.STEP,
                    rapidCool = acOn == true && temp <= 16.01, rapidHeat = acOn == true && temp >= 27.99,
                    ventOn = ventilation.displayed, ventStatus = ventilation.status,
                    defrostOn = defrostOn, wheelHeatOn = steering.displayed, wheelHeatStatus = steering.status,
                    showWheelHeat = capabilities.steeringHeat,
                    canLower = temp > CabinSetpoint.MIN, canRaise = temp < CabinSetpoint.MAX,
                    seats = orderedSeats,
                    rightHandDrive = rightHandDrive,
                ),
                StudioClimateActions(
                    onPower = ::toggleOrRefresh,
                    onTempDown = { if (temp > CabinSetpoint.MIN) { setTarget(temp - CabinSetpoint.STEP) } },
                    onTempUp = { if (temp < CabinSetpoint.MAX) { setTarget(temp + CabinSetpoint.STEP) } },
                    onTempSet = { setTarget(it) },
                    onRapidCool = { setTarget(16.0, immediate = true) },
                    onRapidHeat = { setTarget(28.0, immediate = true) },
                    onVent = ::setCabinVentilation,
                    onDefrost = { onCmd(if (defrostOn) Command.DEFROST_OFF else Command.DEFROST_ON, emptyList()) },
                    onWheelHeat = ::setSteeringHeat,
                ),
            )
        } else
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp).padding(bottom = 22.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            // ---- top-down cabin: wheel + climate readout + defrost, then front & rear seats ----
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp))
                    .background(Brush.verticalGradient(listOf(Color(0xFF141A1E), Color(0xFF0C1013))))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.SpaceBetween) {
                    if (capabilities.steeringHeat) {
                        WheelHeatButton(steering.displayed, steering.status, ::setSteeringHeat)
                    } else {
                        Spacer(Modifier.size(54.dp))
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(stringResource(R.string.vehicle_cabin), color = Brand.faint, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold)
                        Text(cabinTemp ?: dash, fontSize = 30.sp, fontWeight = FontWeight.Bold)
                        Text(outsideTemp?.let { context.getString(R.string.vehicle_outside_fmt, it) } ?: "", color = Brand.muted, fontSize = 11.sp)
                    }
                    DefrostPill(climate?.defrostOn == true) { on -> onCmd(if (on) Command.DEFROST_ON else Command.DEFROST_OFF, emptyList()) }
                }
                val direction = androidx.compose.ui.platform.LocalLayoutDirection.current
                androidx.compose.runtime.CompositionLocalProvider(
                    androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr
                ) {
                    orderedSeats.chunked(2).forEachIndexed { index, row ->
                        if (row.any { it.showHeat || it.showCool }) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                row.forEachIndexed { side, seat ->
                                    if (side == 1) {
                                        if (index == 0) Box(Modifier.width(20.dp).height(104.dp).clip(RoundedCornerShape(8.dp))
                                            .background(Brush.verticalGradient(listOf(ZCopper.copy(alpha = .5f), ZConsole))))
                                        else Spacer(Modifier.width(20.dp))
                                    }
                                    if (seat.showHeat || seat.showCool) {
                                        androidx.compose.runtime.CompositionLocalProvider(
                                            androidx.compose.ui.platform.LocalLayoutDirection provides direction
                                        ) { SeatCabinTile(seat, Modifier.weight(1f)) }
                                    } else Spacer(Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.vehicle_set_temperature), color = Brand.muted, fontSize = 12.sp,
                    modifier = Modifier.weight(1f))
                StepSquare(stringResource(R.string.vehicle_step_minus), stringResource(R.string.vehicle_temp_lower_cd),
                    temp > CabinSetpoint.MIN) { setTarget(temp - CabinSetpoint.STEP) }
                Text(targetLabel, fontWeight = FontWeight.Bold, fontSize = 18.sp, modifier = Modifier.padding(horizontal = 12.dp))
                StepSquare(stringResource(R.string.vehicle_step_plus), stringResource(R.string.vehicle_temp_raise_cd),
                    temp < CabinSetpoint.MAX) { setTarget(temp + CabinSetpoint.STEP) }
            }

            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly,
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                CabinActionButton(Icons.Filled.AcUnit, stringResource(R.string.vehicle_rapid_cool), acOn == true && temp <= 16.01, Brand.accent) {
                    setTarget(16.0, immediate = true)
                }
                CabinActionButton(Icons.Filled.Whatshot, stringResource(R.string.vehicle_rapid_heat), acOn == true && temp >= 27.99, Brand.energy) {
                    setTarget(28.0, immediate = true)
                }
                CabinActionButton(Icons.Filled.Air, stringResource(R.string.vehicle_ventilate), ventilation.displayed,
                    Brand.accent, ventilation.status, ::setCabinVentilation)
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CabinActionButton(
                        if (acOn == null) Icons.Filled.Refresh else Icons.Filled.PowerSettingsNew,
                        stringResource(if (acOn == null) R.string.ctrl_refresh else R.string.vehicle_climate),
                        acOn == true, Brand.good, stringResource(climatePowerLabel(acOn)), ::toggleOrRefresh,
                    )
                    if (acOn == null) Text(stringResource(R.string.vehicle_climate_unknown), color = Brand.muted, fontSize = 11.sp)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FridgeSheet(
    isOn: Boolean?,
    initialTemp: Double,
    tempUnit: String,
    temperatureLimits: FridgeTemperatureLimits,
    currentTemp: Double?,
    showCurrentTemp: Boolean,
    onRefresh: () -> Unit,
    initialThermostat: Boolean,
    showThermostat: Boolean,
    durationMinutes: Int?,
    busy: Boolean,
    checkingChange: Boolean = false,
    outcome: Int? = null,
    error: String?,
    onTimerDraft: (Int) -> Unit,
    onTempChange: (Double) -> Unit,
    onCmd: (Boolean, Double, Boolean, Int?) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var temp by remember(initialTemp, temperatureLimits) {
        mutableStateOf(temperatureLimits.normalize(initialTemp))
    }
    var previousCoolingTemp by remember(temperatureLimits) { mutableStateOf(5.0) }
    var previousHeatingTemp by remember(temperatureLimits) { mutableStateOf(temperatureLimits.heating.start) }
    var constTemp by remember(initialThermostat) { mutableStateOf(initialThermostat) }
    var pendingUpdate by remember { mutableStateOf(false) }
    var showTimer by remember { mutableStateOf(false) }
    val locale = LocalConfiguration.current.locales[0]
    val temperatureFormat = remember(locale) {
        java.text.NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 1 }
    }
    val suffix = Units.tempSuffix(tempUnit)
    fun displayValue(celsius: Double) = temperatureFormat.format(Units.tempValue(celsius, tempUnit))
    val targetLabel = displayValue(temp) + suffix
    val displayTemperature = if (showCurrentTemp) {
        currentTemp?.let { displayValue(it) + suffix } ?: stringResource(R.string.vehicle_dash)
    } else targetLabel
    val activeRange = temperatureLimits.rangeFor(temp)
    val heatingSelected = activeRange == temperatureLimits.heating
    val rangeLabel = stringResource(R.string.vehicle_fridge_set_temp,
        displayValue(activeRange.start), displayValue(activeRange.endInclusive), suffix)
    val canDecrease = !busy && temp > activeRange.start
    val canIncrease = !busy && temp < activeRange.endInclusive
    val temperatureLabel = stringResource(
        if (showCurrentTemp) R.string.vehicle_fridge_current_temp else R.string.vehicle_fridge_target_temp,
    )
    fun setTemperature(value: Double) {
        if (busy || value == temp || !temperatureLimits.allows(value)) return
        temp = value
        onTempChange(value)
        pendingUpdate = isOn == true
    }
    fun selectMode(heating: Boolean) {
        if (busy || heating == heatingSelected) return
        if (heating) {
            previousCoolingTemp = temp
            setTemperature(previousHeatingTemp)
        } else {
            previousHeatingTemp = temp
            setTemperature(previousCoolingTemp)
        }
    }
    fun setThermostat(value: Boolean) {
        if (busy) return
        constTemp = value
        pendingUpdate = isOn == true
    }
    fun togglePower() {
        if (busy) return
        if (showCurrentTemp && isOn == null) {
            onRefresh()
            return
        }
        pendingUpdate = false
        onCmd(isOn != true, temp, constTemp, durationMinutes)
    }
    // Coalesce temperature and thermostat edits. Power and timer changes send immediately.
    LaunchedEffect(temp, constTemp, pendingUpdate, showTimer) {
        if (!pendingUpdate || showTimer) return@LaunchedEffect
        delay(600)
        pendingUpdate = false
        onCmd(true, temp, constTemp, durationMinutes)
    }
    if (showTimer && durationMinutes != null) {
        FridgeTimerDialog(durationMinutes, busy, onDismiss = { showTimer = false }) { selectedMinutes ->
            showTimer = false
            if (isOn == true) {
                pendingUpdate = false
                onCmd(true, temp, constTemp, selectedMinutes)
            } else {
                onTimerDraft(selectedMinutes)
            }
        }
    }
    val timerButton: @Composable () -> Unit = {
        if (durationMinutes != null) {
            FridgeTimerButton(durationMinutes, enabled = !busy, onClick = { showTimer = true })
        }
    }
    val modePicker: @Composable () -> Unit = {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            SegmentedButton(
                selected = !heatingSelected, onClick = { selectMode(false) }, enabled = !busy,
                shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
            ) { Text(stringResource(R.string.vehicle_fridge_cooling)) }
            SegmentedButton(
                selected = heatingSelected, onClick = { selectMode(true) }, enabled = !busy,
                shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
            ) { Text(stringResource(R.string.vehicle_fridge_heating)) }
        }
    }
    val decrease = { setTemperature((temp - 1.0).coerceIn(activeRange)) }
    val increase = { setTemperature((temp + 1.0).coerceIn(activeRange)) }
    if (Brand.isStudio) {
        StudioSheet(onDismiss, stringResource(R.string.vehicle_refrigerator),
            trailing = if (showCurrentTemp) { { VehicleReadButton(onRefresh, enabled = !busy) } } else null) {
            StudioFridgeBody(
                on = isOn, refreshPower = isOn == null && showCurrentTemp, constTemp = constTemp,
                displayTemperature = displayTemperature, temperatureLabel = temperatureLabel,
                targetLabel = targetLabel, rangeLabel = rangeLabel,
                heatingSelected = heatingSelected,
                targetTempC = temp,
                currentTempC = currentTemp.takeIf { showCurrentTemp },
                rangeStartC = activeRange.start,
                rangeEndC = activeRange.endInclusive,
                busy = busy,
                showThermostat = showThermostat,
                canDecrease = canDecrease, canIncrease = canIncrease,
                onSelectMode = ::selectMode,
                onSetTemp = ::setTemperature,
                onMinus = decrease, onPlus = increase,
                onConstTemp = ::setThermostat,
                onPower = ::togglePower,
            )
            if (durationMinutes != null) {
                val duration = if (durationMinutes % 60 == 0) {
                    stringResource(R.string.vehicle_countdown_hours, durationMinutes / 60)
                } else {
                    stringResource(R.string.vehicle_fridge_timer_minutes, durationMinutes)
                }
                StudioButton(
                    stringResource(R.string.vehicle_fridge_timer_setting, duration),
                    Modifier.fillMaxWidth(),
                    StudioButtonStyle.Tonal,
                    enabled = !busy,
                    onClick = { showTimer = true },
                )
            }
            if (busy) CircularProgressIndicator(Modifier.size(20.dp))
            if (checkingChange) Text(stringResource(R.string.vehicle_fridge_confirming), color = Brand.muted)
            else if (error == null && outcome != null) Text(stringResource(outcome), color = Brand.text)
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
        return
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp).padding(bottom = 22.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.vehicle_refrigerator), Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 18.sp)
                if (showCurrentTemp) VehicleReadButton(onRefresh, enabled = !busy)
            }
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp))
                    .background(if (Brand.isStudio) SolidColor(Brand.surface2) else Brush.verticalGradient(listOf(Color(0xFF141A1E), Color(0xFF0C1013))))
                    .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(Icons.Filled.Kitchen, null, tint = if (isOn == true) Brand.accent else Brand.faint, modifier = Modifier.size(30.dp))
                Text(temperatureLabel, color = Brand.muted, fontSize = 12.sp)
                Text(displayTemperature, fontSize = 34.sp, fontWeight = FontWeight.Bold)
                Text(if (isOn == null) stringResource(R.string.vehicle_status_unknown) else if (isOn) (if (constTemp) stringResource(R.string.vehicle_fridge_holding) else stringResource(R.string.vehicle_fridge_running)) else stringResource(R.string.vehicle_fridge_off), color = Brand.muted, fontSize = 12.sp)
            }
            modePicker()
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(rangeLabel, color = Brand.muted, fontSize = 12.sp)
                    Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        StepSquare(stringResource(R.string.vehicle_step_minus), stringResource(R.string.vehicle_temp_lower_cd), canDecrease, decrease)
                        Text(targetLabel, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        StepSquare(stringResource(R.string.vehicle_step_plus), stringResource(R.string.vehicle_temp_raise_cd), canIncrease, increase)
                    }
                }
                if (showThermostat) {
                    CabinActionButton(Icons.Filled.AcUnit, stringResource(R.string.vehicle_const_temp), constTemp, Brand.accent) {
                        setThermostat(!constTemp)
                    }
                    Spacer(Modifier.width(12.dp))
                }
                CabinActionButton(Icons.Filled.PowerSettingsNew, stringResource(if (isOn == null && showCurrentTemp) R.string.nav_retry_rename else if (isOn == null) R.string.vehicle_climate_start else R.string.vehicle_fridge), isOn == true, Brand.good, onClick = ::togglePower)
            }
            timerButton()
            if (busy) CircularProgressIndicator(Modifier.size(20.dp))
            if (checkingChange) Text(stringResource(R.string.vehicle_fridge_confirming), color = Brand.muted)
            else if (error == null && outcome != null) Text(stringResource(outcome), color = Brand.text)
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable
private fun FridgeTimerButton(durationMinutes: Int, enabled: Boolean, onClick: () -> Unit) {
    val duration = if (durationMinutes % 60 == 0) {
        stringResource(R.string.vehicle_countdown_hours, durationMinutes / 60)
    } else {
        stringResource(R.string.vehicle_fridge_timer_minutes, durationMinutes)
    }
    OutlinedButton(onClick, modifier = Modifier.fillMaxWidth(), enabled = enabled) {
        Text(stringResource(R.string.vehicle_fridge_timer_setting, duration))
    }
}

@Composable
private fun FridgeTimerDialog(
    durationMinutes: Int,
    busy: Boolean,
    onDismiss: () -> Unit,
    onSave: (Int) -> Unit,
) {
    val hourRange = 1..24
    var hours by remember { mutableIntStateOf((durationMinutes / 60f).roundToInt().coerceIn(hourRange)) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.vehicle_fridge_timer)) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.vehicle_countdown_hours, hours))
                Slider(
                    value = hours.toFloat(),
                    onValueChange = { hours = it.roundToInt() },
                    valueRange = hourRange.first.toFloat()..hourRange.last.toFloat(),
                    steps = hourRange.last - hourRange.first - 1,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(hours * 60) }, enabled = !busy) {
                Text(stringResource(R.string.nav_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.nav_cancel)) }
        },
    )
}

@Composable
private fun StepBtn(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)).background(Brand.surface2)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        val color = MaterialTheme.colorScheme.onSurface
        Text(label, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = if (enabled) color else color.copy(alpha = 0.38f))
    }
}

// Zeekr interior palette (from the cabin reference shots): light warm-grey seats, a copper accent
// stripe down the seat centre, dark charcoal console/floor.
private val ZSeatTop = Color(0xFFC7CBC4)
private val ZSeatBottom = Color(0xFF7C817B)
private val ZBolster = Color(0xFFD4D8D1)   // raised side wings (lighter than the cushion)
private val ZQuilt = Color(0x1A0B0E10)     // faint quilt seams
private val ZCopper = Color(0xFFB0895B)
private val ZConsole = Color(0xFF2C322E)

/**
 * One seat in the cabin view — drawn Zeekr-style (light-grey back + headrest + copper centre
 * stripe) with two controls: heat (SH.<pos>) and vent/cool (SV.<pos>). Heat and cool are mutually
 * exclusive on a seat, so activating one zeroes the other. Each cycles 0→1→2→3→0; every step sends
 * ONE ZAF command. pos: 11=driver, 19=passenger, 21=rear-left, 29=rear-right. Levels seed from
 * climateStatus `*HeatSts` / `*VentDetail`.
 */
private class ClimateToggle(val displayed: Boolean, val status: String, val toggle: ((Boolean) -> Unit) -> Unit)

@Composable
private fun rememberClimateToggle(reported: Boolean?): ClimateToggle {
    var requested by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(reported, requested) {
        if (requested == null) return@LaunchedEffect
        if (requested != reported) delay(SEAT_OWN_WINDOW_MS)
        requested = null
    }
    val status = stringResource(when {
        requested == true && reported != true -> R.string.result_checking
        requested == false && reported != false -> R.string.result_checking
        reported == true -> R.string.vehicle_state_on
        reported == false -> R.string.vehicle_fridge_off
        else -> R.string.vehicle_climate_unknown
    })
    return ClimateToggle(requested ?: reported ?: false, status) { send ->
        val next = !(requested ?: reported ?: false)
        requested = next
        send(next)
    }
}

@Composable
internal fun climateLevelLabel(level: Int?, requested: Boolean = false): String {
    val label = when (level) {
        null -> stringResource(R.string.vehicle_climate_unknown)
        0 -> stringResource(R.string.vehicle_fridge_off)
        else -> stringResource(R.string.vehicle_seat_level, level)
    }
    return if (requested) stringResource(R.string.result_checking) else label
}

/** One seat's reported heat and vent levels (0-3) and a step action for each. */
internal class SeatControl(
    val heat: Int?, val cool: Int?,
    val heatRequested: Boolean, val coolRequested: Boolean,
    val cycleHeat: () -> Unit, val cycleCool: () -> Unit,
    val flush: () -> Unit,
)

/** The level state and debounced commands of one seat; see [SeatCabinTile] for the rules. Shared by both looks. */
@Composable
private fun rememberSeatControl(
    pos: String, seedHeat: Int?, seedCool: Int?, showHeat: Boolean, showCool: Boolean,
    onCmd: (Command, List<ServiceParameter>) -> Unit,
): SeatControl {
    // Optimistic level state. NOT keyed on the seed: a status poll must not silently reset it while
    // the user is cycling the control. We re-seed from the car's readback only outside a short
    // "user owns it" window after the last tap (below) - otherwise a lagging readback snaps the bars
    // back to an intermediate level (car still applying our queued commands), which is the "pressed to
    // off, sits on medium" bug.
    var heat by remember { mutableStateOf(seedHeat) }
    var cool by remember { mutableStateOf(seedCool) }
    var lastTouchMs by remember { mutableStateOf(0L) }
    val scope = rememberCoroutineScope()
    val pending = remember(pos, scope) { PendingSeatChange(scope) }
    val heatAllowed by rememberUpdatedState(showHeat)
    val coolAllowed by rememberUpdatedState(showCool)

    LaunchedEffect(seedHeat, seedCool, lastTouchMs) {
        if (lastTouchMs != 0L) {
            delay((SEAT_OWN_WINDOW_MS - (android.os.SystemClock.elapsedRealtime() - lastTouchMs)).coerceAtLeast(0))
        }
        heat = seedHeat
        cool = seedCool
    }

    fun sendHeat(n: Int) = onCmd(
        Command.CLIMATE_ZAF,
        if (n == 0) listOf(ServiceParameter("SH.$pos", "false"))
        else buildList {
            add(ServiceParameter("SH.$pos", "true"))
            add(ServiceParameter("SH.$pos.level", n.toString()))
            add(ServiceParameter("SH.$pos.duration", "15"))
            if (coolAllowed) add(ServiceParameter("SV.$pos", "false"))
        },
    )
    fun sendCool(n: Int) = onCmd(
        Command.CLIMATE_ZAF,
        if (n == 0) listOf(ServiceParameter("SV.$pos", "false"))
        else buildList {
            add(ServiceParameter("SV.$pos", "true"))
            add(ServiceParameter("SV.$pos.level", n.toString()))
            add(ServiceParameter("SV.$pos.duration", "15"))
            if (heatAllowed) add(ServiceParameter("SH.$pos", "false"))
        },
    )

    return SeatControl(
        heat, cool, heat != seedHeat, cool != seedCool,
        cycleHeat = {
            val n = ((heat ?: 0) + 1) % 4; heat = n; if (n > 0 && showCool) cool = 0
            lastTouchMs = android.os.SystemClock.elapsedRealtime()
            pending.submit { if (heatAllowed) sendHeat(n) }
        },
        cycleCool = {
            val n = ((cool ?: 0) + 1) % 4; cool = n; if (n > 0 && showHeat) heat = 0
            lastTouchMs = android.os.SystemClock.elapsedRealtime()
            pending.submit { if (coolAllowed) sendCool(n) }
        },
        flush = pending::flush,
    )
}

@Composable
private fun SeatCabinTile(seat: StudioSeat, modifier: Modifier = Modifier) {
    if (!seat.showHeat && !seat.showCool) {
        Spacer(modifier)
        return
    }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.fillMaxWidth().height(124.dp), contentAlignment = Alignment.BottomCenter) {
            // Top-down bucket seat: headrest, two raised side bolsters, an inset cushion with quilt
            // seams and a copper "T" accent (the Zeekr trim). Drawn, so it scales cleanly.
            Canvas(Modifier.fillMaxSize()) {
                val w = size.width; val h = size.height
                val bolsterW = w * 0.18f
                val bodyTop = h * 0.20f
                val corner = CornerRadius(w * 0.11f, w * 0.11f)
                // headrest
                drawRoundRect(ZBolster, topLeft = Offset(w * 0.34f, 0f),
                    size = Size(w * 0.32f, h * 0.14f), cornerRadius = CornerRadius(w * 0.07f, w * 0.07f))
                // side bolsters (wings)
                val bolsterBrush = Brush.verticalGradient(listOf(ZBolster, ZSeatBottom))
                drawRoundRect(bolsterBrush, topLeft = Offset(0f, bodyTop), size = Size(bolsterW, h - bodyTop), cornerRadius = corner)
                drawRoundRect(bolsterBrush, topLeft = Offset(w - bolsterW, bodyTop), size = Size(bolsterW, h - bodyTop), cornerRadius = corner)
                // centre cushion, slightly recessed between the bolsters
                val cxL = bolsterW - w * 0.02f
                val cushionTop = bodyTop - h * 0.02f
                drawRoundRect(Brush.verticalGradient(listOf(ZSeatTop, ZSeatBottom)),
                    topLeft = Offset(cxL, cushionTop), size = Size(w - cxL * 2, h - cushionTop), cornerRadius = corner)
                // quilt seams
                val qx0 = cxL + w * 0.04f; val qx1 = w - cxL - w * 0.04f
                listOf(0.42f, 0.62f, 0.82f).forEach { fy ->
                    drawLine(ZQuilt, Offset(qx0, h * fy), Offset(qx1, h * fy), 1.5.dp.toPx())
                }
                // copper "T" trim
                val cxMid = w * 0.5f
                drawLine(ZCopper, Offset(cxMid, bodyTop + h * 0.05f), Offset(cxMid, h * 0.90f), 2.2.dp.toPx())
                drawLine(ZCopper, Offset(cxMid - w * 0.06f, bodyTop + h * 0.07f), Offset(cxMid + w * 0.06f, bodyTop + h * 0.07f), 2.2.dp.toPx())
            }
            // Controls sit at the seat base on a soft scrim for legibility over the light cushion.
            Row(
                Modifier.padding(bottom = 8.dp).clip(RoundedCornerShape(12.dp))
                    .background(Color(0x4D06090B)).padding(horizontal = 7.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                if (seat.showHeat) SeatMiniBtn(Icons.Filled.Whatshot, stringResource(R.string.vehicle_seat_heat),
                    seat.control.heat, seat.control.heatRequested, Brand.energy, seat.control.cycleHeat)
                if (seat.showCool) SeatMiniBtn(Icons.Filled.Air, stringResource(R.string.vehicle_label_vent),
                    seat.control.cool, seat.control.coolRequested, Brand.accent, seat.control.cycleCool)
            }
        }
        if (seat.control.heatRequested || seat.control.coolRequested) {
            Text(stringResource(R.string.result_checking), fontSize = 10.sp, color = Brand.muted)
        }
        Text(seat.label, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Brand.muted)
    }
}

/** Flat seat control chip: rounded-square icon (filled with [tint] when on) over a compact 3-bar
 *  level meter. Deliberately small and technical rather than a big bubble. */
@Composable
private fun SeatMiniBtn(icon: ImageVector, label: String, level: Int?, requested: Boolean, tint: Color, onClick: () -> Unit) {
    val active = (level ?: 0) > 0
    val status = climateLevelLabel(level, requested)
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Box(
            Modifier.size(30.dp).clip(RoundedCornerShape(9.dp))
                .background(if (active) tint else Color.White.copy(alpha = .10f))
                .clickable(onClick = onClick)
                .semantics { stateDescription = status },
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, label, tint = if (active) Color(0xFF10141A) else Color.White.copy(alpha = .82f), modifier = Modifier.size(16.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(2.5.dp)) {
            repeat(3) { i ->
                Box(Modifier.size(width = 5.dp, height = 3.dp).clip(RoundedCornerShape(1.5.dp))
                    .background(if (i < (level ?: 0)) tint else Color.White.copy(alpha = .18f)))
            }
        }
    }
}

/** Steering-wheel glyph that doubles as the wheel-heat toggle (amber when on). */
@Composable
private fun WheelHeatButton(active: Boolean, status: String, onToggle: () -> Unit) {
    val tint = if (active) Brand.energy else Color(0xFFB8C0C6)
    Box(
        Modifier.size(54.dp).clip(RoundedCornerShape(16.dp))
            .background(if (active) Brand.energy.copy(alpha = .16f) else Color.White.copy(alpha = .05f))
            .clickable(onClick = onToggle)
            .semantics { stateDescription = status },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(34.dp)) {
            val sw = 3.dp.toPx()
            val r = size.minDimension / 2 - sw
            drawCircle(tint, radius = r, style = Stroke(sw))
            drawCircle(tint, radius = r * 0.34f, center = center)
            drawLine(tint, Offset(center.x - r, center.y), Offset(center.x - r * 0.34f, center.y), sw)
            drawLine(tint, Offset(center.x + r * 0.34f, center.y), Offset(center.x + r, center.y), sw)
            drawLine(tint, Offset(center.x, center.y + r * 0.34f), Offset(center.x, center.y + r), sw)
        }
    }
}

/** Small windscreen-defrost pill (top-right of the cabin). Seeds from the car's defrost state. */
@Composable
private fun DefrostPill(active: Boolean, onToggle: (Boolean) -> Unit) {
    var on by remember(active) { mutableStateOf(active) }
    Row(
        Modifier.clip(RoundedCornerShape(14.dp))
            .background(if (on) Brand.accent.copy(alpha = .18f) else Color.White.copy(alpha = .05f))
            .clickable { on = !on; onToggle(on) }
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_windscreen_defrost), stringResource(R.string.vehicle_defrost), tint = if (on) Brand.accent else Brand.muted, modifier = Modifier.size(15.dp))
        Text(stringResource(R.string.vehicle_defrost), color = if (on) Brand.accent else Brand.muted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** A labelled round action (Ventilate / Climate power) for the bottom bar. */
@Composable
private fun CabinActionButton(
    icon: ImageVector, label: String, active: Boolean, tint: Color, status: String? = null, onClick: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick)
            .semantics { if (status != null) stateDescription = status }
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Box(
            Modifier.size(46.dp).clip(CircleShape).background(if (active) tint.copy(alpha = .18f) else Brand.surface2),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, label, tint = if (active) tint else MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(22.dp))
        }
        Text(label, fontSize = 11.sp, color = if (active) tint else Brand.muted, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun SheetToggleRow(title: String, subtitle: String, checked: Boolean = false, onToggle: (Boolean) -> Unit) {
    // Controlled: seed from the car's real state and re-seed whenever a fresh status flips `checked`,
    // so the toggle reflects the vehicle instead of always starting off. Green = active.
    var on by remember(checked) { mutableStateOf(checked) }
    Row(Modifier.fillMaxWidth().padding(vertical = 11.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            if (subtitle.isNotBlank()) Text(subtitle, color = Brand.muted, fontSize = 11.5.sp)
        }
        Switch(checked = on, onCheckedChange = { on = it; onToggle(it) }, colors = brandSwitchColors(Brand.good))
    }
}

@Composable
private fun SectionLabel(text: String) =
    Text(text, color = Brand.faint, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 22.dp, top = 16.dp, bottom = 6.dp))

@Composable
private fun Divider() = Box(Modifier.fillMaxWidth().padding(horizontal = 20.dp).height(1.dp).background(Brand.line))

@Composable
internal fun StaticVehicleArtwork(model: CarModel, modifier: Modifier = Modifier) {
    val bitmap = model.renderAsset?.let { rememberAssetBitmap(it) }
    Box(modifier, contentAlignment = Alignment.Center) {
        if (bitmap != null) {
            Image(bitmap, model.displayName, Modifier.fillMaxSize())
        } else {
            Icon(Icons.Filled.DirectionsCar, model.displayName, Modifier.size(56.dp), tint = Brand.muted)
        }
    }
}

/** Load a car render from assets when this build includes it. */
@Composable
internal fun rememberAssetBitmap(path: String): ImageBitmap? {
    val ctx = LocalContext.current
    var bitmap by remember(ctx, path) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(ctx, path) {
        bitmap = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { ctx.assets.open(path).use { BitmapFactory.decodeStream(it) }?.asImageBitmap() }.getOrNull()
        }
    }
    return bitmap
}

private fun formatStatusTime(context: Context, epochMs: Long): String {
    val date = java.util.Date(epochMs)
    val day = android.text.format.DateFormat.getDateFormat(context).format(date)
    val time = android.text.format.DateFormat.getTimeFormat(context).format(date)
    return "$day $time"
}

@Composable
internal fun chargeLimitValue(percent: Float?): String =
    percent?.let { stringResource(R.string.vehicle_pct, fmt(it)) } ?: stringResource(R.string.vehicle_status_unknown)

internal fun fmt(f: Float) = if (f % 1f == 0f) f.toInt().toString() else "%.1f".format(f)
internal fun fmt1(d: Double) = "%.1f".format(d)

// The old unscoped target cannot reliably be attributed to a particular car.
private const val CLIMATE_PREFS = "climate_prefs"
private const val KEY_TARGET_TEMP = "target_temp_c"
private const val DEFAULT_AC_TARGET = 22.0

internal fun readTargetTemp(ctx: android.content.Context, selection: WidgetSelection?): Double {
    if (selection == null || selection.account.isBlank()) return DEFAULT_AC_TARGET
    return runCatching {
        ctx.getSharedPreferences(CLIMATE_PREFS, android.content.Context.MODE_PRIVATE)
            .getFloat("${KEY_TARGET_TEMP}_${selection.key}", DEFAULT_AC_TARGET.toFloat()).toDouble()
    }.getOrDefault(DEFAULT_AC_TARGET)
}

private fun writeTargetTemp(ctx: android.content.Context, selection: WidgetSelection?, t: Double) {
    if (selection == null || selection.account.isBlank()) return
    runCatching {
        ctx.getSharedPreferences(CLIMATE_PREFS, android.content.Context.MODE_PRIVATE)
            .edit().putFloat("${KEY_TARGET_TEMP}_${selection.key}", t.toFloat()).apply()
    }
}

// Hold the chosen seat level briefly while waiting for the car's report to catch up.
private const val SEAT_OWN_WINDOW_MS = 6_000L

// Remembered fridge (ZAE) target temperature (°C). Like the A/C setpoint, the car doesn't report it,
// so keep the last value. Default 5.0 (a normal fridge temp; the box also heats above the setpoint).
private const val KEY_FRIDGE_TEMP = "fridge_temp_c"
internal fun readFridgeTemp(ctx: android.content.Context, vehicleKey: String?): Double = runCatching {
    ctx.getSharedPreferences(CLIMATE_PREFS, android.content.Context.MODE_PRIVATE)
        .getFloat("${KEY_FRIDGE_TEMP}_$vehicleKey", 5f).toDouble()
}.getOrDefault(5.0)
private fun writeFridgeTemp(ctx: android.content.Context, vehicleKey: String?, t: Double) {
    if (vehicleKey == null) return
    runCatching {
        ctx.getSharedPreferences(CLIMATE_PREFS, android.content.Context.MODE_PRIVATE)
            .edit().putFloat("${KEY_FRIDGE_TEMP}_$vehicleKey", t.toFloat()).apply()
    }
}

// Remembered fridge (ZAE) on/off. The car gives no fridge on/off readback, so this is the only record
// of the last accepted power setting. It MUST outlive VehicleScreen: the bottom-nav is a plain `when` swap, so
// leaving the Vehicle tab (or backgrounding the app) discards every VehicleScreen remember{}. Keeping
// this in remember{} alone reset the tile to OFF on every tab switch - the user then re-toggled to
// reconcile a stale OFF tile against a fridge that was actually still running, and those stray taps
// sent real FRIDGE_OFF commands ("won't remain on in app; also turns off the actual fridge", issue #79).
// Persisting to prefs (like the setpoint above) makes the on-state survive navigation and restart.
private const val KEY_FRIDGE_ON = "fridge_on"
internal fun readFridgeOn(ctx: android.content.Context, vehicleKey: String?): Boolean? = runCatching {
    if (vehicleKey == null) return null
    ctx.getSharedPreferences(CLIMATE_PREFS, android.content.Context.MODE_PRIVATE)
        .all["${KEY_FRIDGE_ON}_$vehicleKey"] as? Boolean
}.getOrNull()
internal fun writeFridgeOn(ctx: android.content.Context, vehicleKey: String?, on: Boolean) {
    if (vehicleKey == null) return
    runCatching {
        ctx.getSharedPreferences(CLIMATE_PREFS, android.content.Context.MODE_PRIVATE)
            .edit().putBoolean("${KEY_FRIDGE_ON}_$vehicleKey", on).apply()
    }
}
