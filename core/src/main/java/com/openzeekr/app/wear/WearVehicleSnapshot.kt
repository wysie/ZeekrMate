package com.openzeekr.app.wear

import com.openzeekr.app.net.model.ChargeAction
import com.openzeekr.app.net.model.availableChargeAction
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * The compact vehicle view the phone mirrors to the watch over the Data Layer
 * ([WearKeyProtocol.PATH_SNAPSHOT]). It is NOT the car's reachability by BLE — the watch
 * tracks that itself from its own [com.openzeekr.app.ble.DkBleManager] — this is the cloud
 * side the watch can't see: whether the phone can reach the TSP cloud ([cloudOnline]) plus
 * the charge/lock fields the watch shows.
 *
 * [cloudOnline] gates the watch's cloud controls (climate / charging): when the phone can't
 * reach the car through the cloud, those chips grey out, while BLE lock/unlock stays live.
 */
@Serializable
data class WearVehicleSnapshot(
    /** The phone reached the TSP cloud on its last status poll (network + token OK). */
    val cloudOnline: Boolean = false,
    /** null = unknown. */
    val locked: Boolean? = null,
    val soc: Int? = null,
    val rangeKm: Int? = null,
    val charging: Boolean? = null,
    val pluggedIn: Boolean? = null,
    /** Charge-port flap open. */
    val portOpen: Boolean = false,
    /** Older phones omit this flag and can only positively identify an open port. */
    val portStateKnown: Boolean? = null,
    val chargeKw: Double? = null,
    /** A/C / pre-climate currently running (drives the climate toggle). */
    val acOn: Boolean? = null,
    /** Cabin interior temperature (°C), for the climate card. */
    val insideTempC: Double? = null,
    val updatedAt: Long = 0L,
    // Added with the watch redesign. All optional, so an older phone app or watch app simply goes without.
    /** The charge limit the phone last set (percent). */
    val chargeLimit: Int? = null,
    /** Minutes until the charge reaches its limit, while charging and when the car estimates it. */
    val minutesToFull: Int? = null,
    /** The user's distance unit, "km" or "mi" (range is always sent in km). */
    val distanceUnit: String = "km",
    /** The car's name as shown in the phone app's top bar. */
    val carName: String? = null,
    val vehicle: WearVehicleId? = null,
    val tempUnit: String = "c",
    val protocolVersion: Int = 1,
    val requestId: String? = null,
    /** Vehicle report time for the lock reading. A phone refresh alone cannot date a lock change. */
    val lockReportedAt: Long? = null,
    /** Actual lid reading, even when a legacy watch must hide the lid control. */
    val reportedPortOpen: Boolean? = null,
) {
    val chargeControl: WearControl?
        get() = when (availableChargeAction(charging, pluggedIn, portOpen.takeIf { portStateKnown == true })) {
            ChargeAction.STOP -> WearControl.CHARGE_STOP
            ChargeAction.START -> WearControl.CHARGE_START
            ChargeAction.OPEN_PORT -> WearControl.CHARGE_PORT_OPEN
            ChargeAction.CLOSE_PORT -> WearControl.CHARGE_PORT_CLOSE
            null -> null
        }

    fun encode(): String = JSON.encodeToString(copy(protocolVersion = CURRENT_VERSION,
        // Older watches rely on the lid flag alone to decide whether to offer Close.
        reportedPortOpen = portOpen.takeIf { portStateKnown == true },
        portStateKnown = portStateKnown == true && pluggedIn != null && charging != null))

    companion object {
        const val CURRENT_VERSION = 3
        private val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }
        fun decode(s: String): WearVehicleSnapshot =
            runCatching { JSON.decodeFromString<WearVehicleSnapshot>(s) }.getOrDefault(WearVehicleSnapshot()).let {
                // Legacy phones encoded both Off and an omitted power flag as false.
                it.copy(
                    acOn = it.acOn.takeUnless { value -> it.protocolVersion < 2 && value == false },
                    portStateKnown = if (it.protocolVersion >= 3 && it.reportedPortOpen != null) true else it.portStateKnown,
                    charging = it.charging.takeUnless { value -> it.protocolVersion < 3 && value == false },
                    pluggedIn = it.pluggedIn.takeUnless { value -> it.protocolVersion < 3 && value == false },
                )
            }
    }
}

/**
 * Cloud-only actions the watch can ask the phone to run. Deliberately small (controls +
 * charging, no scheduling). The phone maps each to a [com.openzeekr.app.remote.Command] and
 * runs it BLE-first / cloud-fallback — see the phone's control relay.
 */
@Serializable
enum class WearControl {
    LOCK, UNLOCK,
    CLIMATE_ON, CLIMATE_OFF,
    CHARGE_START, CHARGE_STOP,
    CHARGE_PORT_OPEN, CHARGE_PORT_CLOSE,
    FLASH_HORN,
}

@Serializable
data class WearVehicleId(val account: String, val vin: String)

/** A Bluetooth receipt is authoritative until the same car reports a later lock state. */
data class WatchLockReading(val vin: String, val locked: Boolean, val at: Long) {
    fun reconcile(snapshot: WearVehicleSnapshot?): WatchLockReading {
        if (snapshot?.vehicle?.vin != vin) return this
        val state = snapshot.locked ?: return this
        val time = snapshot.lockReportedAt ?: return this
        return if (time > at) WatchLockReading(vin, state, time) else this
    }
}

/** A standalone watch identifies its vehicle from its local key. A connected watch must match the phone selection. */
fun watchLockTargetVin(standalone: Boolean, selectedVin: String?, keyVin: String?): String? =
    keyVin?.takeIf { it.isNotBlank() && (standalone || it == selectedVin) }

@Serializable
data class WearControlRequest(
    val id: String,
    val vehicle: WearVehicleId,
    val control: WearControl,
    val arg: String? = null,
    /** Current digital key id held by the watch; required for phone-relayed LOCK/UNLOCK. */
    val keyId: String? = null,
) {
    fun targets(account: String, vin: String) =
        account.isNotBlank() && vin.isNotBlank() && vehicle.account == account && vehicle.vin == vin
}

@Serializable
data class WearControlReply(
    val id: String,
    val message: String,
    /** Set when a relayed LOCK/UNLOCK command confirmed the resulting lock state (e.g. BLE ACK). */
    val confirmedLocked: Boolean? = null,
)

@Serializable
data class WearSnapshotQuery(val id: String, val refreshClimate: Boolean = false, val refreshCharging: Boolean = false)

open class WearReplies<T> {
    private val pending = ConcurrentHashMap<Pair<String, String>, CompletableDeferred<T>>()

    suspend fun await(node: String, id: String, timeoutMs: Long, send: () -> Unit): T? {
        val key = node to id
        val waiter = CompletableDeferred<T>()
        check(pending.putIfAbsent(key, waiter) == null)
        return try {
            send()
            withTimeoutOrNull(timeoutMs) { waiter.await() }
        } finally {
            pending.remove(key, waiter)
        }
    }

    fun receive(node: String, id: String, value: T): Boolean = pending[node to id]?.complete(value) == true

    /** Fail any in-flight request to [node] immediately (e.g. legacy plain-text error reply). */
    fun failNode(node: String, value: T) {
        pending.entries.filter { it.key.first == node }.forEach { it.value.complete(value) }
    }
}

class WearControlReplies : WearReplies<String>() {
    fun receive(node: String, reply: WearControlReply) = receive(node, reply.id, reply.message)
}
