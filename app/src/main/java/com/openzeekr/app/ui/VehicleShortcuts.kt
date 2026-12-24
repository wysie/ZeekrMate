package com.openzeekr.app.ui

import android.content.Context
import com.openzeekr.app.Deps
import com.openzeekr.app.R
import com.openzeekr.app.config.SecretsConfig
import com.openzeekr.app.net.model.FridgeProtocol
import com.openzeekr.app.net.model.TrunkStatus
import com.openzeekr.app.net.model.SecurityControl
import com.openzeekr.app.net.model.ServiceParameter
import java.util.Locale
import com.openzeekr.app.remote.CallResult
import com.openzeekr.app.remote.Command
import com.openzeekr.app.remote.DEFAULT_FRIDGE_DURATION_MINUTES
import com.openzeekr.app.remote.FridgeChange
import com.openzeekr.app.remote.FridgeTemperatureLimits
import com.openzeekr.app.widget.WidgetReport
import com.openzeekr.app.widget.WidgetSelection
import com.openzeekr.app.widget.WidgetVehicle

internal val TrunkStatus.label: Int get() = when (this) {
    TrunkStatus.OPEN -> R.string.vehicle_label_open
    TrunkStatus.UNLOCKED -> R.string.vehicle_status_unlocked
    TrunkStatus.LOCKED -> R.string.vehicle_status_locked
    TrunkStatus.CLOSED -> R.string.vehicle_label_closed
    TrunkStatus.UNKNOWN -> R.string.vehicle_status_unknown
}

internal enum class VehicleShortcut(val label: Int, val shortLabel: Int = label) {
    LOCK(R.string.vehicle_lock),
    CLIMATE(R.string.vehicle_climate),
    PORT(R.string.vehicle_charge_port, R.string.widget_port_short),
    TRUNK(R.string.vehicle_trunk),
    FRIDGE(R.string.vehicle_fridge),
    SENTRY(R.string.sec_sentry_guard, R.string.widget_sentry_short),
    FIND(R.string.design_find_car, R.string.widget_find_short),
}

internal const val MAX_SHORTCUTS = 5
internal enum class ControlTone { ACTIVE, GOOD, WARNING, IDLE }

internal data class QuickControl(
    val id: VehicleShortcut,
    val icon: Int,
    val state: String,
    val actionLabel: String,
    val active: Boolean? = null,
    val command: Command? = null,
    val opensSheet: Boolean = false,
    val tone: ControlTone = ControlTone.IDLE,
)

internal fun selectedControls(cfg: SecretsConfig, available: List<QuickControl>): List<QuickControl> {
    val saved = cfg.vehicleShortcuts[cfg.vin] ?: return available.take(MAX_SHORTCUTS)
    val byName = available.associateBy { it.id.name }
    return saved.distinct().mapNotNull(byName::get).take(MAX_SHORTCUTS)
}

internal fun vehicleControls(ctx: Context, selection: WidgetSelection, report: WidgetReport?, slideToUnlock: Boolean): List<QuickControl> {
    fun text(id: Int) = ctx.getString(id)
    fun onOff(on: Boolean?) = text(when (on) {
        true -> R.string.vehicle_state_on
        false -> R.string.sec_off
        null -> R.string.vehicle_status_unknown
    })
    val lock = report?.locked
    val ac = report?.climate
    val port = report?.chargePortOpen
    val trunk = report?.trunk?.status ?: TrunkStatus.UNKNOWN
    val fridge = WidgetVehicle.fridgePower(ctx, selection)
    val sentry = WidgetVehicle.sentry(ctx, selection)
    return buildList {
        add(QuickControl(VehicleShortcut.LOCK, if (lock == false) R.drawable.ic_widget_unlock else R.drawable.ic_widget_lock,
            text(when (lock) { true -> R.string.vehicle_status_locked; false -> R.string.vehicle_status_unlocked; null -> R.string.widget_lock_unknown }),
            text(if (lock == false) R.string.vehicle_lock else R.string.vehicle_unlock), lock,
            command = when (lock) {
                false -> Command.LOCK
                true -> Command.UNLOCK.takeUnless { slideToUnlock }
                null -> null
            }, opensSheet = lock == null || (lock && slideToUnlock),
            tone = when (lock) { true -> ControlTone.GOOD; false -> ControlTone.WARNING; null -> ControlTone.IDLE }))
        if (ac != null || WidgetVehicle.climateControl(ctx, selection) != false) add(QuickControl(VehicleShortcut.CLIMATE, if (ac == true) R.drawable.ic_widget_climate else R.drawable.ic_widget_climate_off,
            ctx.getString(R.string.widget_climate_state, onOff(ac)),
            text(when (ac) { true -> R.string.widget_stop_climate; false -> R.string.widget_start_climate; null -> R.string.vehicle_climate }),
            ac, command = when (ac) { true -> Command.AC_OFF; false -> Command.AC_ON; null -> null },
            opensSheet = ac == null, tone = if (ac == true) ControlTone.ACTIVE else ControlTone.IDLE))
        val portSupport = WidgetVehicle.portControl(ctx, selection)
        if (portSupport == true || (portSupport == null && port != null)) {
            val command = when {
                port == true && report?.canClosePort == true -> Command.CHARGE_LID_CLOSE
                port == false && report?.canOpenPort == true -> Command.CHARGE_LID_OPEN
                else -> null
            }
            add(QuickControl(VehicleShortcut.PORT, if (port == true) R.drawable.ic_widget_charge else R.drawable.ic_widget_charge_closed,
                text(when (port) { true -> R.string.widget_charge_open; false -> R.string.widget_port_closed; null -> R.string.vehicle_status_unknown }),
                text(when (command) {
                    Command.CHARGE_LID_CLOSE -> R.string.widget_close_charge_port
                    Command.CHARGE_LID_OPEN -> R.string.widget_open_charge_port
                    else -> R.string.vehicle_charge_port
                }),
                port, command = command, opensSheet = command == null,
                tone = if (port == true) ControlTone.WARNING else ControlTone.IDLE))
        }
        add(QuickControl(VehicleShortcut.TRUNK, if (trunk == TrunkStatus.OPEN) R.drawable.ic_widget_trunk_open else R.drawable.ic_widget_trunk,
            text(R.string.vehicle_trunk) + " · " + text(trunk.label),
            text(R.string.vehicle_trunk), report?.trunk?.open, opensSheet = true,
            tone = if (trunk == TrunkStatus.OPEN || trunk == TrunkStatus.UNLOCKED) ControlTone.WARNING else ControlTone.IDLE))
        if (WidgetVehicle.hasFridge(ctx, selection)) {
            add(QuickControl(VehicleShortcut.FRIDGE, R.drawable.ic_widget_fridge,
                text(R.string.vehicle_fridge) + " · " + onOff(fridge),
                text(when (fridge) { true -> R.string.sec_off; false -> R.string.vehicle_state_on; null -> R.string.vehicle_fridge }),
                fridge, opensSheet = fridge == null, tone = if (fridge == true) ControlTone.ACTIVE else ControlTone.IDLE))
        }
        if (WidgetVehicle.sentryControl(ctx, selection) == true) {
            val icon = when (sentry) {
                true -> R.drawable.ic_widget_sentry
                false -> R.drawable.ic_widget_sentry_off
                null -> R.drawable.ic_widget_sentry_unknown
            }
            val state = when (sentry) {
                true -> text(R.string.widget_sentry_on_short)
                false -> text(R.string.widget_sentry_off_short)
                null -> text(R.string.widget_sentry_short) + " · " + text(R.string.vehicle_status_unknown)
            }
            add(QuickControl(VehicleShortcut.SENTRY, icon, state,
                text(when (sentry) {
                    true -> R.string.widget_stop_sentry
                    false -> R.string.widget_start_sentry
                    null -> R.string.ctrl_refresh
                }), sentry,
                command = when (sentry) { true -> Command.SENTINEL_OFF; false -> Command.SENTINEL_ON; null -> null },
                tone = if (sentry == true) ControlTone.ACTIVE else ControlTone.IDLE))
        }
        if (WidgetVehicle.findCarModes(ctx, selection).isNotEmpty()) add(QuickControl(VehicleShortcut.FIND, R.drawable.ic_widget_flash, text(R.string.design_find_car), text(R.string.design_find_car)))
    }
}

/** An unknown Sentry shortcut reads the car. A separate tap can change its confirmed state. */
internal suspend fun refreshShortcutSentry(ctx: Context, deps: Deps, selection: WidgetSelection): CallResult<Int> {
    fun selected() = WidgetSelection.from(deps.config.current()) == selection
    if (!selected()) return CallResult.Err(ctx.getString(R.string.sec_refresh_sentry))
    val result = deps.control.controlState(selection.vin)
    if (!selected()) return CallResult.Err(ctx.getString(R.string.sec_refresh_sentry))
    return when (result) {
        is CallResult.Err -> result
        is CallResult.Ok -> {
            WidgetVehicle.rememberControlState(ctx, selection, result.value)
            when (SecurityControl.SENTRY.reportedState(result.value)) {
                true -> CallResult.Ok(R.string.widget_sentry_on_short)
                false -> CallResult.Ok(R.string.widget_sentry_off_short)
                null -> CallResult.Err(ctx.getString(R.string.sec_refresh_sentry))
            }
        }
    }
}

internal suspend fun runShortcutCommand(
    ctx: Context, deps: Deps, selection: WidgetSelection, command: Command, targetTemp: Double = readTargetTemp(ctx, selection),
    source: ActionSource = ActionSource.SHORTCUT,
): CallResult<Int> {
    if (command == Command.SENTINEL_ON || command == Command.SENTINEL_OFF) {
        val expected = command == Command.SENTINEL_OFF
        if (WidgetVehicle.sentryControl(ctx, selection) != true) {
            return CallResult.Err(ctx.getString(R.string.sec_refresh_sentry))
        }
        if (WidgetVehicle.sentry(ctx, selection) != expected) return refreshShortcutSentry(ctx, deps, selection)
    }
    val params = if (command == Command.AC_ON) {
        listOf(ServiceParameter("AC.temp", String.format(Locale.US, "%.1f", targetTemp)))
    } else emptyList()
    return runVehicleAction(ctx, deps, selection, command, params, source = source)
}

internal suspend fun setShortcutFridge(
    ctx: Context, deps: Deps, selection: WidgetSelection, on: Boolean, source: ActionSource = ActionSource.SHORTCUT,
): CallResult<Int> {
    val vin = selection.vin
    fun selected() = WidgetSelection.from(deps.config.current()) == selection
    fun unavailable() = CallResult.Err(ctx.getString(R.string.shortcut_fridge_unavailable))
    if (!selected()) return unavailable()
    val caps = when (val result = deps.control.capabilities(vin)) {
        is CallResult.Err -> return result
        is CallResult.Ok -> result.value
    }
    val info = when (val result = deps.control.vehicleInfo()) {
        is CallResult.Err -> return result
        is CallResult.Ok -> result.value?.takeIf { it.vin == vin } ?: return unavailable()
    }
    val protocol = caps.fridgeProtocolFor(info) ?: return unavailable()
    val status = if (protocol == FridgeProtocol.ZAJ) {
        when (val read = deps.control.fridgeStatus(vin)) {
            is CallResult.Err -> return read
            is CallResult.Ok -> read.value.also { if (selected()) WidgetVehicle.rememberFridge(ctx, selection, it.on) }
        }
    } else null
    if (!selected()) return unavailable()
    val current = if (protocol == FridgeProtocol.ZAE) readFridgeOn(ctx, selection.key) else status?.on
    if (current == null) return unavailable()
    if (current != on) {
        traceFridgeRequest(source, on)
        val result = deps.control.sendFridge(protocol, on, status?.targetTemperature ?: readFridgeTemp(ctx, selection.key),
            status?.thermostat ?: (protocol == FridgeProtocol.ZAE),
            if (protocol == FridgeProtocol.ZAJ) status?.durationMinutes ?: DEFAULT_FRIDGE_DURATION_MINUTES else null,
            FridgeTemperatureLimits.forVehicle(info), vin)
        when (result) {
            is CallResult.Err -> return result
            is CallResult.Ok -> {
                if (!selected()) return unavailable()
                // Keep the last reported power until the next vehicle refresh confirms it.
                if (result.value is FridgeChange.AwaitingReport) {
                    WidgetVehicle.enqueue(ctx, delayMs = 5_000, forSelection = selection)
                    return CallResult.Ok(R.string.result_unconfirmed)
                }
            }
        }
        if (protocol == FridgeProtocol.ZAE) writeFridgeOn(ctx, selection.key, on)
    }
    WidgetVehicle.rememberFridge(ctx, selection, on)
    return CallResult.Ok(when {
        protocol == FridgeProtocol.ZAE -> R.string.result_fridge_no_readback
        on -> R.string.result_fridge_on
        else -> R.string.result_fridge_off
    })
}
