package com.openzeekr.app.ui

import com.openzeekr.app.remote.includesPreviousShadeReadings
import com.openzeekr.app.net.model.VehicleStatusBean
import com.openzeekr.app.net.model.ChargeAction
import com.openzeekr.app.net.model.FindCarMode
import android.content.Context
import com.openzeekr.app.net.model.SecurityControl
import com.openzeekr.app.Deps
import com.openzeekr.app.R
import com.openzeekr.app.net.model.ServiceParameter
import com.openzeekr.app.remote.CallResult
import com.openzeekr.app.remote.VehicleReading
import com.openzeekr.app.remote.Command
import com.openzeekr.app.util.Logx
import com.openzeekr.app.widget.WidgetSelection
import com.openzeekr.app.widget.WidgetVehicle
import com.openzeekr.app.net.VehicleRequest
import com.openzeekr.app.remote.confirmsActionSince
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

private val chargingActions = mapOf(
    Command.CHARGING_ON to ChargeAction.START,
    Command.CHARGING_OFF to ChargeAction.STOP,
    Command.CHARGE_LID_OPEN to ChargeAction.OPEN_PORT,
    Command.CHARGE_LID_CLOSE to ChargeAction.CLOSE_PORT,
)

internal fun VehicleStatusBean?.allowsChargingAction(action: ChargeAction, latestReportAt: Long?, now: Long): Boolean {
    val reportedAt = this?.updateTime ?: return false
    return reportedAt == latestReportAt && reportedAt in (now - 60_000)..now &&
        additionalVehicleStatus?.electricVehicleStatus?.availableChargeAction == action
}

private val actionsWithoutStatus = setOf(
    Command.FLASH, Command.HONK, Command.FLASH_HORN,
    Command.FRAGRANCE_ON, Command.FRAGRANCE_OFF, Command.LOCKER_ON, Command.LOCKER_OFF,
    Command.FRIDGE_ON, Command.FRIDGE_OFF,
)

internal enum class ActionSource { APP, SHORTCUT, WIDGET, WATCH }

// Fridge controls use their own protocol and bypass runVehicleAction.
internal fun traceFridgeRequest(source: ActionSource, on: Boolean) {
    val action = if (on) "FRIDGE_ON" else "FRIDGE_OFF"
    Logx.d("ctl", "event=COMMAND_REQUEST source=$source action=$action transport=cloud")
}

internal suspend fun runVehicleAction(
    ctx: Context, deps: Deps, selection: WidgetSelection, command: Command,
    params: List<ServiceParameter> = emptyList(), cloudOnly: Boolean = false,
    source: ActionSource = ActionSource.APP,
): CallResult<Int> {
    fun selected() = WidgetSelection.from(deps.config.current()) == selection
    if (!selected()) return CallResult.Err(ctx.getString(R.string.result_vehicle_changed))
    val chargingAction = chargingActions[command]
    if (chargingAction != null) {
        val response = deps.vehicleState.refresh(selection.vin)
        if (!selected()) return CallResult.Err(ctx.getString(R.string.result_vehicle_changed))
        if (response is CallResult.Err) return response
        val report = (response as? CallResult.Ok)?.value
        val latestReportAt = deps.vehicleState.snapshot.value?.takeIf { it.vin == selection.vin }?.status?.updateTime
        val portUnsupported = chargingAction in setOf(ChargeAction.OPEN_PORT, ChargeAction.CLOSE_PORT) &&
            WidgetVehicle.portControl(ctx, selection) == false
        if (portUnsupported || !report.allowsChargingAction(chargingAction, latestReportAt, System.currentTimeMillis())) {
            return CallResult.Err(ctx.getString(R.string.charge_state_changed))
        }
    }
    val findMode = FindCarMode.entries.firstOrNull { it.command == command }
    if (findMode != null && findMode !in WidgetVehicle.findCarModes(ctx, selection, deps.capabilities.state.value.forVehicle(selection.vin))) {
        return CallResult.Err(ctx.getString(R.string.find_car_unavailable))
    }
    val previous = deps.vehicleState.snapshot.value?.takeIf { it.vin == selection.vin }
    val previousReportAt = previous?.status?.updateTime
    val shade = command == Command.SUNSHADE_OPEN || command == Command.SUNSHADE_CLOSE
    // Trace intent separately from transport acceptance and subsequent vehicle feedback.
    // Never include parameters (e.g. the security PIN), user text or server errors.
    fun trace(event: String) {
        if (!Logx.isBleEnabled) return
        val route = if (cloudOnly) " transport=cloud" else ""
        Logx.d("ctl", "event=$event source=$source action=${command.name}$route")
    }
    if (command == Command.UNLOCK || command == Command.LOCK) {
        withContext(Dispatchers.Main.immediate) {
            if (selected()) deps.proximity.onManualDoorCommand(selection.vin)
        }
        if (!selected()) return CallResult.Err(ctx.getString(R.string.result_vehicle_changed))
    }
    trace("COMMAND_REQUEST")
    val sentAt = System.currentTimeMillis()
    val sent = if (cloudOnly) deps.control.send(command, params, VehicleRequest(selection.vin))
        else deps.vehicleControl.send(command, params, selection.vin)
    trace(if (sent is CallResult.Err) "COMMAND_FAILED" else "COMMAND_ACCEPTED")
    if (sent is CallResult.Err) return sent
    if (!selected()) return CallResult.Err(ctx.getString(R.string.result_vehicle_changed))
    val executed = (sent as CallResult.Ok).value.status?.trim()?.lowercase() in setOf("completed", "executed")
    if (command == Command.LOCK || command == Command.UNLOCK) {
        com.openzeekr.app.remote.LockEvents.report(selection.vin, command == Command.LOCK, source.name.lowercase())
    }
    if (!executed && command in actionsWithoutStatus) return CallResult.Ok(R.string.result_no_status)
    val security = command.securityControl
    val reading = when {
        security != null -> VehicleReading.SECURITY
        command == Command.SET_CHARGE_SOC -> VehicleReading.CHARGE_LIMIT
        command == Command.FRIDGE_ADVANCED_ON || command == Command.FRIDGE_ADVANCED_OFF -> VehicleReading.FRIDGE
        else -> VehicleReading.STATUS
    }
    if (reading == VehicleReading.STATUS && command !in actionsWithoutStatus) deps.vehicleState.refreshAfterCommand()
    val confirmed = when {
        security != null -> {
            val enabled = command == Command.SENTINEL_ON || command == Command.GLOVEBOX_LOCK || command == Command.VISITOR_ON
            val matches = deps.control.awaitControlState(selection.vin, security, enabled)
            if (matches && security == SecurityControl.SENTRY && selected()) WidgetVehicle.rememberSentry(ctx, selection, enabled)
            matches
        }
        // The car can acknowledge a lock while a door is still ajar.
        executed && !shade && command != Command.LOCK && command != Command.UNLOCK -> true
        command == Command.SET_CHARGE_SOC || command == Command.FRIDGE_ADVANCED_ON || command == Command.FRIDGE_ADVANCED_OFF -> {
            val values = (command.params + params).associate { it.key to it.value }
            withTimeoutOrNull(12_000L) {
                for (gap in listOf(500L, 1_500L, 3_000L, 4_000L)) {
                    delay(gap)
                    if (!selected()) return@withTimeoutOrNull false
                    val matches = if (command == Command.SET_CHARGE_SOC) {
                        val expected = values["soc"]?.toIntOrNull()
                        expected != null && (deps.control.chargeLimit(selection.vin) as? CallResult.Ok)?.value == expected
                    } else {
                        val reported = (deps.control.fridgeStatus(selection.vin) as? CallResult.Ok)?.value
                        val on = command == Command.FRIDGE_ADVANCED_ON
                        reported?.on == on && (!on ||
                            (values["temp"]?.toDoubleOrNull() == reported.targetTemperature &&
                                values["duration"]?.toIntOrNull() == reported.durationMinutes &&
                                values["zaj.ts"]?.toBooleanStrictOrNull() == reported.thermostat))
                    }
                    if (matches) return@withTimeoutOrNull true
                }
                false
            } ?: false
        }
        else -> withTimeoutOrNull(12_000L) {
            deps.vehicleState.snapshot.first { report ->
                !selected() || (report?.confirmsActionSince(selection.vin, sentAt, previousReportAt, command, params) == true &&
                    (!shade || report.includesPreviousShadeReadings(previous)))
            }
            true
        } ?: false
    }
    if (!selected()) return CallResult.Err(ctx.getString(R.string.result_vehicle_changed))
    trace(if (confirmed) "COMMAND_CONFIRMED" else "COMMAND_UNCONFIRMED")
    if (confirmed && command == Command.LOCK) deps.onVehicleLocked(selection.vin, sentAt, manual = true)
    if (reading != VehicleReading.STATUS) deps.vehicleState.foregroundRefresh.request(reading)
    return CallResult.Ok(if (confirmed) commandResultText(command, params) else R.string.result_unconfirmed)
}

private fun commandResultText(command: Command, params: List<ServiceParameter>): Int =
    when (command) {
        Command.SET_CHARGE_SOC -> R.string.vehicle_charge_limit_confirmed
        Command.FRIDGE_ADVANCED_ON -> R.string.result_fridge_on
        Command.FRIDGE_ADVANCED_OFF -> R.string.result_fridge_off
        Command.SENTINEL_ON -> R.string.result_sentry_on
        Command.SENTINEL_OFF -> R.string.result_sentry_off
        Command.LOCK -> R.string.result_car_locked
        Command.UNLOCK -> R.string.result_car_unlocked
        Command.AC_ON -> R.string.result_climate_on
        Command.AC_OFF -> R.string.result_climate_off
        Command.CHARGE_LID_OPEN -> R.string.result_port_open
        Command.CHARGE_LID_CLOSE -> R.string.result_port_closed
        Command.TRUNK_OPEN -> R.string.result_trunk_open
        Command.TRUNK_LOCK -> R.string.result_trunk_lock
        Command.TRUNK_UNLOCK -> R.string.result_trunk_unlock
        Command.FRONT_TRUNK -> R.string.result_front_trunk
        Command.WINDOW_OPEN -> R.string.result_window_open
        Command.WINDOW_CLOSE -> R.string.result_window_close
        Command.WINDOW_VENT -> R.string.result_window_vent
        Command.SUNROOF_OPEN -> R.string.result_sunroof_open
        Command.SUNROOF_CLOSE -> R.string.result_sunroof_close
        Command.CABIN_ON -> R.string.result_cabin_on
        Command.CABIN_OFF -> R.string.result_cabin_off
        Command.DEFROST_ON -> R.string.result_defrost_on
        Command.DEFROST_OFF -> R.string.result_defrost_off
        Command.STEER_WHEEL_ON -> R.string.result_steer_wheel_on
        Command.STEER_WHEEL_OFF -> R.string.result_steer_wheel_off
        Command.BATTERY_PREHEAT_ON -> R.string.result_battery_preheat_on
        Command.BATTERY_PREHEAT_OFF -> R.string.result_battery_preheat_off
        Command.CHARGING_ON -> R.string.result_charging_on
        Command.CHARGING_OFF -> R.string.result_charging_off
        Command.SET_CHARGE_CURRENT -> R.string.result_set_charge_current
        Command.SEAT_HEAT_ON -> R.string.result_seat_heat_on
        Command.SEAT_HEAT_OFF -> R.string.result_seat_heat_off
        Command.GLOVEBOX_LOCK -> R.string.result_glovebox_lock
        Command.GLOVEBOX_UNLOCK -> R.string.result_glovebox_unlock
        Command.VISITOR_ON -> R.string.result_visitor_on
        Command.VISITOR_OFF -> R.string.result_visitor_off
        Command.FLASH -> R.string.result_flash
        Command.HONK -> R.string.result_honk
        Command.SUNSHADE_OPEN -> R.string.result_sunshade_open
        Command.SUNSHADE_CLOSE -> R.string.result_sunshade_close
        Command.FRAGRANCE_ON -> R.string.result_fragrance_on
        Command.FRAGRANCE_OFF -> R.string.result_fragrance_off
        Command.LOCKER_ON -> R.string.result_locker_on
        Command.LOCKER_OFF -> R.string.result_locker_off
        Command.FRIDGE_ON -> R.string.result_fridge_on
        Command.FRIDGE_OFF -> R.string.result_fridge_off
        Command.FLASH_HORN -> R.string.result_flash_horn
        Command.ENGINE_START -> R.string.result_engine_start
        Command.ENGINE_STOP -> R.string.result_engine_stop
        Command.CLIMATE_ZAF -> when {
            params.any { it.key == "AC" && it.value == "false" } -> R.string.result_climate_off
            params.any { it.key == "AC" } -> R.string.result_cabin_settings
            else -> R.string.result_seat_settings
        }
    }
