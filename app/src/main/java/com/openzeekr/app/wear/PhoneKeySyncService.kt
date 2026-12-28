package com.openzeekr.app.wear

import android.util.Log
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import com.openzeekr.app.R
import com.openzeekr.app.widget.WidgetSelection
import com.openzeekr.app.ui.ActionSource
import com.openzeekr.app.ui.runVehicleAction
import com.openzeekr.app.DepsHolder
import com.openzeekr.app.ble.DkBleManager
import com.openzeekr.app.net.model.CabinSetpoint
import com.openzeekr.app.net.model.ServiceParameter
import com.openzeekr.app.remote.CallResult
import com.openzeekr.app.remote.Command
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private const val TAG = "OZWearKey"

/**
 * Phone side of the watch companion. Handles two Data-Layer conversations:
 *
 *  - A watch request cannot retrieve a key. Sharing requires phone-side confirmation.
 *
 *  - **BLE-link arbitration** (status / pause / resume): the car allows only ONE BLE peer, so
 *    before the watch touches the car it checks with the phone. On PAUSE the phone releases
 *    its keep-alive session and stands down ([WearLinkArbiter]) so the watch can connect
 *    cleanly; on RESUME it takes the link back. See [WearLinkArbiter].
 */
class PhoneKeySyncService : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) {
        WatchMessages(applicationContext).handle(event)
    }
}

private class WatchMessages(private val context: android.content.Context) {
    fun handle(event: MessageEvent) {
        when (event.path) {
            WearKeyProtocol.PATH_REQUEST -> sendKey(event.sourceNodeId)
            WearKeyProtocol.PATH_STATUS_QUERY -> sendStatus(event.sourceNodeId)
            WearKeyProtocol.PATH_PAUSE -> pauseForWatch(event.sourceNodeId)
            WearKeyProtocol.PATH_RESUME -> {
                Log.i(TAG, "watch resumed — reclaiming car link")
                WearLinkArbiter.resume()
            }
            WearKeyProtocol.PATH_SNAPSHOT_QUERY -> {
                val payload = event.data.decodeToString()
                val query = if (payload.startsWith('{')) runCatching { Json.decodeFromString<WearSnapshotQuery>(payload) }.getOrNull() else null
                sendSnapshot(event.sourceNodeId, query?.refreshClimate ?: (payload == WearKeyProtocol.REFRESH_CLIMATE), query?.id, query?.refreshCharging == true)
            }
            WearKeyProtocol.PATH_CAR_QUERY -> sendCarPicture(event.sourceNodeId, String(event.data, Charsets.UTF_8))
            WearKeyProtocol.PATH_CONTROL -> runControl(event.sourceNodeId, String(event.data, Charsets.UTF_8))
        }
    }

    private fun runControl(nodeId: String, body: String) {
        val request = runCatching { Json.decodeFromString<WearControlRequest>(body) }.getOrNull()
        if (request == null) {
            // Older watches cannot identify the displayed vehicle. Their reply format is plain text.
            val message = context.getString(R.string.watch_update_for_controls)
            send(nodeId, WearKeyProtocol.PATH_CONTROL_ACK, "control|err|$message".toByteArray())
            return
        }
        fun reply(message: String, confirmedLocked: Boolean? = null) = send(nodeId, WearKeyProtocol.PATH_CONTROL_ACK,
            Json.encodeToString(WearControlReply(request.id, message, confirmedLocked)).toByteArray())
        val deps = (context as? DepsHolder)?.deps ?: return reply(context.getString(R.string.result_no_status))
        val selection = WidgetSelection.from(deps.config.current())
        if (selection == null || !request.targets(selection.account, selection.vin)) {
            reply(context.getString(R.string.result_vehicle_changed))
            sendSnapshot(nodeId)
            return
        }
        val control = request.control
        if (control == WearControl.LOCK || control == WearControl.UNLOCK) {
            val currentKeyId = deps.dkIdentity.credential()?.takeIf { it.vin == selection.vin }?.dkId
            if (currentKeyId.isNullOrBlank() || request.keyId != currentKeyId) {
                reply(context.getString(R.string.result_vehicle_changed))
                sendSnapshot(nodeId)
                return
            }
            val lockIt = control == WearControl.LOCK
            val cmd = if (lockIt) Command.LOCK else Command.UNLOCK
            deps.appScope.launch {
                if (WidgetSelection.from(deps.config.current()) != selection) {
                    reply(context.getString(R.string.result_vehicle_changed))
                    sendSnapshot(nodeId)
                    return@launch
                }
                deps.proximity.onManualDoorCommand(selection.vin)
                val sentAt = System.currentTimeMillis()
                // Fast BLE-first path over the phone's live authenticated key session (works offline
                // and uses DkLockController's stale-session refresh recovery without blocking 12 s on cloud).
                val bleReady = deps.ble.state.value == DkBleManager.State.SESSION_READY &&
                    deps.ble.session.establishedVin == selection.vin
                val bleOk = if (bleReady) {
                    com.openzeekr.app.util.catchingFailure {
                        if (lockIt) deps.lock.lock(selection.vin) else deps.lock.unlock(selection.vin)
                    }.getOrDefault(false)
                } else false
                if (bleOk) {
                    com.openzeekr.app.remote.LockEvents.report(selection.vin, lockIt, "watch", sentAt)
                    if (lockIt) deps.onVehicleLocked(selection.vin, sentAt, manual = true)
                    deps.vehicleState.refreshAfterCommand()
                    reply(
                        context.getString(if (lockIt) R.string.result_car_locked else R.string.result_car_unlocked),
                        confirmedLocked = lockIt,
                    )
                    delay(1_500)
                    sendSnapshot(nodeId)
                    return@launch
                }
                // Cloud fallback when BLE didn't confirm.
                val result = runVehicleAction(context, deps, selection, cmd, emptyList(), source = ActionSource.WATCH)
                val expectedRes = if (lockIt) R.string.result_car_locked else R.string.result_car_unlocked
                when (result) {
                    is CallResult.Err -> reply(result.message)
                    is CallResult.Ok -> reply(
                        context.getString(result.value),
                        confirmedLocked = lockIt.takeIf { result.value == expectedRes },
                    )
                }
                delay(1_500)
                sendSnapshot(nodeId)
            }
            return
        }
        val arg = request.arg
        // Climate ON is sent as ONE explicit ZAF command (AC=true, AC.temp, AC.duration), exactly like
        // the phone UI — the generic ZAF envelope avoids AC_ON's base-param dedup, and AC.temp MUST be
        // dot-decimal (the car rejects a locale comma), so format with Locale.US. arg = target °C.
        val (cmd, extra) = when (control) {
            WearControl.LOCK, WearControl.UNLOCK -> return
            WearControl.CLIMATE_ON -> {
                val tc = arg?.toDoubleOrNull()?.takeIf(CabinSetpoint::supports) ?: return reply(context.getString(R.string.result_unconfirmed))
                Command.CLIMATE_ZAF to listOf(
                    ServiceParameter("AC", "true"),
                    ServiceParameter("AC.temp", String.format(java.util.Locale.US, "%.1f", tc)),
                    ServiceParameter("AC.duration", "15"),
                )
            }
            WearControl.CLIMATE_OFF -> Command.AC_OFF to emptyList<ServiceParameter>()
            WearControl.CHARGE_START -> Command.CHARGING_ON to emptyList<ServiceParameter>()
            WearControl.CHARGE_STOP -> Command.CHARGING_OFF to emptyList<ServiceParameter>()
            WearControl.CHARGE_PORT_OPEN -> Command.CHARGE_LID_OPEN to emptyList<ServiceParameter>()
            WearControl.CHARGE_PORT_CLOSE -> Command.CHARGE_LID_CLOSE to emptyList<ServiceParameter>()
            WearControl.FLASH_HORN -> Command.FLASH_HORN to emptyList<ServiceParameter>()
        }
        deps.appScope.launch {
            val result = runVehicleAction(context, deps, selection, cmd, extra, source = ActionSource.WATCH)
            reply(when (result) {
                is CallResult.Err -> result.message
                is CallResult.Ok -> context.getString(result.value)
            })
            delay(1_500)
            sendSnapshot(nodeId)
        }
    }

    /** Fetch expired readings once across overlapping watch queries. */
    private fun sendSnapshot(nodeId: String, refreshClimate: Boolean = false, requestId: String? = null, refreshCharging: Boolean = false) {
        val deps = (context as? DepsHolder)?.deps ?: return
        deps.appScope.launch {
            WidgetSelection.from(deps.config.current())?.let { deps.vehicleState.refreshForWatch(it.vin, refreshClimate, refreshCharging) }
            send(nodeId, WearKeyProtocol.PATH_SNAPSHOT, buildSnapshot(deps).copy(requestId = requestId).encode().toByteArray(Charsets.UTF_8))
        }
    }

    /** Send the picture of the user's car (see [WearCarPicture]). Stays silent when there is none to send:
     *  the watch then keeps the picture it has, or shows the page without one. */
    private fun sendCarPicture(nodeId: String, knownId: String) {
        val deps = (context as? DepsHolder)?.deps ?: return
        deps.appScope.launch {
            val bytes = com.openzeekr.app.util.catchingFailure { WearCarPicture.reply(context, deps, knownId.trim()) }.getOrNull() ?: return@launch
            send(nodeId, WearKeyProtocol.PATH_CAR, bytes)
        }
    }

    private fun buildSnapshot(deps: com.openzeekr.app.Deps): WearVehicleSnapshot {
        val cfg = deps.config.current()
        val snapshot = deps.vehicleState.snapshot.value?.takeIf { it.vin == cfg.vin }
        val bean = snapshot?.status
        val ev = bean?.additionalVehicleStatus?.electricVehicleStatus
        // Match the phone VehicleScreen exactly: SOC is stateOfCharge (chargeLevel is blank on this
        // car); range is EV-only distance, falling back to the basic range.
        val socStr = ev?.stateOfCharge?.takeIf { it.isNotBlank() } ?: ev?.chargeLevel
        val rangeStr = ev?.distanceToEmptyOnBatteryOnly?.takeIf { it.isNotBlank() && it != "0" }
            ?: bean?.basicVehicleStatus?.distanceToEmpty
        return WearVehicleSnapshot(
            cloudOnline = bean != null && snapshot.error == null,
            locked = snapshot?.locked,
            lockReportedAt = bean?.updateTime?.takeIf { it in 1_000_000_000_000L..System.currentTimeMillis() },
            soc = socStr?.toFloatOrNull()?.toInt(),
            rangeKm = rangeStr?.toDoubleOrNull()?.toInt(),
            charging = ev?.reportedCharging,
            pluggedIn = ev?.reportedPluggedIn,
            portOpen = ev?.portOpen == true,
            portStateKnown = ev?.portOpen != null,
            chargeKw = ev?.chargePowerW?.let { it / 1000.0 },
            acOn = bean?.additionalVehicleStatus?.climateStatus?.preClimateActive,
            insideTempC = bean?.additionalVehicleStatus?.climateStatus?.interiorTemp?.toDoubleOrNull(),
            updatedAt = bean?.updateTime?.takeIf { it > 0 } ?: snapshot?.checkedAt ?: 0L,
            chargeLimit = deps.vehicleState.chargeLimit.value?.freshTenths(cfg.vin, System.currentTimeMillis())?.div(10),
            minutesToFull = ev?.timeToFullyCharged?.takeIf { it > 0 && ev.chargingActive },
            distanceUnit = cfg.distanceUnit,
            tempUnit = cfg.tempUnit,
            vehicle = WidgetSelection.from(cfg)?.takeIf { it.account.isNotBlank() }?.let { WearVehicleId(it.account, it.vin) },
            carName = cfg.carNickname.takeIf { it.isNotBlank() },
        )
    }

    private fun sendKey(nodeId: String) {
        // Legacy pulls receive no credential. Use Digital key on the phone.
        send(nodeId, WearKeyProtocol.PATH_KEY, "{}".toByteArray())
    }

    /** Tell the watch whether we're holding an authenticated car link and whether proximity is running. */
    private fun sendStatus(nodeId: String) {
        val deps = (context as? DepsHolder)?.deps
        val cfg = deps?.config?.config?.value
        val state = deps?.ble?.state?.value
        val connected = !WearLinkArbiter.linkSuspended.value &&
            state == DkBleManager.State.SESSION_READY &&
            !cfg?.vin.isNullOrBlank() &&
            deps?.ble?.session?.establishedVin == cfg?.vin
        val prox = cfg?.isAutoProximityEnabled == true
        val json = Json.encodeToString(
            mapOf(
                "connected" to if (connected) "1" else "0",
                "prox" to if (prox) "1" else "0",
                "lockRelay" to "1",
            ),
        )
        Log.i(TAG, "status → watch connected=$connected prox=$prox lockRelay=true")
        send(nodeId, WearKeyProtocol.PATH_STATUS, json.toByteArray(Charsets.UTF_8))
    }

    /** Stand our keep-alive down, actively drop the session, let the car free the peer slot,
     *  then ack so the watch connects into a clean radio. */
    private fun pauseForWatch(nodeId: String) {
        val deps = (context as? DepsHolder)?.deps
        WearLinkArbiter.suspendForWatch()
        if (deps == null) { send(nodeId, WearKeyProtocol.PATH_PAUSED, ByteArray(0)); return }
        deps.appScope.launch(Dispatchers.Main) {
            runCatching { deps.ble.disconnect(preserveRangeHint = true) }
            // Wait until we're actually disconnected (IDLE), THEN let the car free its single
            // peer slot before we tell the watch to connect — otherwise the watch races the
            // still-tearing-down link and its connect fails.
            com.openzeekr.app.util.catchingFailure {
                kotlinx.coroutines.withTimeoutOrNull(3000) {
                    deps.ble.state.first { it == DkBleManager.State.IDLE || it == DkBleManager.State.ERROR }
                }
            }
            delay(CAR_SLOT_SETTLE_MS)
            Log.i(TAG, "link released for watch (state=${deps.ble.state.value}) — acking")
            send(nodeId, WearKeyProtocol.PATH_PAUSED, ByteArray(0))
        }
    }

    private fun send(nodeId: String, path: String, data: ByteArray) {
        Wearable.getMessageClient(context).sendMessage(nodeId, path, data)
            .addOnFailureListener { e -> Log.w(TAG, "send $path failed", e) }
    }

    private companion object {
        const val CAR_SLOT_SETTLE_MS = 1000L
    }
}
