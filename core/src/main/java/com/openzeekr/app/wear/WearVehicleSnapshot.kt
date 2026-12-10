package com.openzeekr.app.wear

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
    val charging: Boolean = false,
    val pluggedIn: Boolean = false,
    /** Charge-port flap open. */
    val portOpen: Boolean = false,
    /** Older phones omit this flag and can only positively identify an open port. */
    val portStateKnown: Boolean? = null,
    val chargeKw: Double? = null,
    /** A/C / pre-climate currently running (drives the climate toggle). */
    val acOn: Boolean = false,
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
) {
    fun encode(): String = JSON.encodeToString(this)

    companion object {
        private val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        fun decode(s: String): WearVehicleSnapshot =
            runCatching { JSON.decodeFromString<WearVehicleSnapshot>(s) }.getOrDefault(WearVehicleSnapshot())
    }
}

/**
 * Cloud-only actions the watch can ask the phone to run. Deliberately small (controls +
 * charging, no scheduling). The phone maps each to a [com.openzeekr.app.remote.Command] and
 * runs it BLE-first / cloud-fallback — see the phone's control relay.
 */
@Serializable
enum class WearControl {
    CLIMATE_ON, CLIMATE_OFF,
    CHARGE_START, CHARGE_STOP,
    CHARGE_PORT_OPEN, CHARGE_PORT_CLOSE,
    FLASH_HORN,
}

@Serializable
data class WearVehicleId(val account: String, val vin: String)

@Serializable
data class WearControlRequest(val id: String, val vehicle: WearVehicleId, val control: WearControl, val arg: String? = null) {
    fun targets(account: String, vin: String) =
        account.isNotBlank() && vin.isNotBlank() && vehicle.account == account && vehicle.vin == vin
}

@Serializable
data class WearControlReply(val id: String, val message: String)

class WearControlReplies {
    private val pending = ConcurrentHashMap<Pair<String, String>, CompletableDeferred<String>>()

    suspend fun await(node: String, id: String, timeoutMs: Long, send: () -> Unit): String? {
        val key = node to id
        val waiter = CompletableDeferred<String>()
        check(pending.putIfAbsent(key, waiter) == null)
        return try {
            send()
            withTimeoutOrNull(timeoutMs) { waiter.await() }
        } finally {
            pending.remove(key, waiter)
        }
    }

    fun receive(node: String, reply: WearControlReply) {
        pending[node to reply.id]?.complete(reply.message)
    }
}
