package com.openzeekr.wear

import android.content.Context
import android.util.Log
import com.google.android.gms.wearable.Wearable
import com.openzeekr.app.wear.WearControl
import com.openzeekr.app.wear.WearControlReply
import com.openzeekr.app.wear.WearControlRequest
import com.openzeekr.app.wear.WearVehicleId
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID
import com.openzeekr.app.wear.WearControlReplies
import com.openzeekr.app.wear.WearKeyProtocol
import com.openzeekr.app.wear.WearVehicleSnapshot
import com.openzeekr.app.wear.WearReplies
import com.openzeekr.app.wear.WearSnapshotQuery
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

private const val TAG = "OZWearKey"

/**
 * Watch → phone BLE-link arbitration. The car allows only ONE BLE peer, so before the watch
 * touches the car it asks the phone what it's doing and, when needed, has the phone release
 * the link first. See [com.openzeekr.app.wear.WearLinkArbiter] (phone side).
 *
 * Request/reply over the Data Layer is modelled with a single-slot [CompletableDeferred] per
 * conversation: the waiter is armed *before* the outgoing message is sent, and the inbound
 * [KeySyncService] completes it whenever the reply lands — so there's no subscribe-race and a
 * late reply is never lost. Only one arbitration runs at a time (the UI's `busy` guard).
 */
object PhoneLink {
    data class Status(
        val present: Boolean,
        val connected: Boolean,
        val proximityEnabled: Boolean,
        val canRelayLock: Boolean = false,
    ) {
        companion object { val ABSENT = Status(present = false, connected = false, proximityEnabled = false, canRelayLock = false) }
    }

    @Volatile private var statusWaiter: CompletableDeferred<Status>? = null
    @Volatile private var pauseWaiter: CompletableDeferred<Unit>? = null
    private val snapshotReplies = WearReplies<WearVehicleSnapshot>()
    private val snapshotQueries = Mutex()
    private val statusQueries = Mutex()
    private val pauseQueries = Mutex()
    private val controlReplies = WearReplies<WearControlReply>()

    /** Latest cloud snapshot the phone has sent (SOC / charging / lock / reachability). Observed
     *  by the watch UI so the charge card + cloud-control greying stay current between queries. */
    val snapshot = MutableStateFlow<WearVehicleSnapshot?>(null)

    /** Called by [KeySyncService] when the phone answers a status query. */
    fun onStatus(connected: Boolean, prox: Boolean, canRelayLock: Boolean = false) {
        statusWaiter?.complete(Status(present = true, connected = connected, proximityEnabled = prox, canRelayLock = canRelayLock))
    }

    /** Called by [KeySyncService] when the phone acks that it released the car link. */
    fun onPaused() { pauseWaiter?.complete(Unit) }

    /** Called by [KeySyncService] when a vehicle snapshot arrives. */
    fun onSnapshot(node: String, json: String) {
        val snap = WearVehicleSnapshot.decode(json)
        val id = snap.requestId
        if (id == null || snapshotReplies.receive(node, id, snap)) snapshot.value = snap
    }

    fun onControlAck(node: String, text: String) {
        val reply = runCatching { Json.decodeFromString<WearControlReply>(text) }.getOrNull()
        if (reply != null) {
            controlReplies.receive(node, reply.id, reply)
        } else if (text.startsWith("control|err|")) {
            val err = text.removePrefix("control|err|").ifBlank { "Unsupported on phone" }
            controlReplies.failNode(node, WearControlReply("", err))
        }
    }

    /** Ask the phone for the current vehicle snapshot. null if no phone or no reply. */
    suspend fun querySnapshot(ctx: Context, refreshClimate: Boolean = false, refreshCharging: Boolean = false): WearVehicleSnapshot? = snapshotQueries.withLock {
        val node = phoneNodeId(ctx) ?: return null
        if ((snapshot.value?.protocolVersion ?: 1) < 2) {
            // Older phones publish untagged updates. Display these when received without
            // letting a late legacy reply complete an identifiable request.
            val payload = if (refreshClimate) WearKeyProtocol.REFRESH_CLIMATE.encodeToByteArray() else ByteArray(0)
            sendTo(ctx, node, WearKeyProtocol.PATH_SNAPSHOT_QUERY, payload)
            return null
        }
        val query = WearSnapshotQuery(UUID.randomUUID().toString(), refreshClimate,
            refreshCharging && (snapshot.value?.protocolVersion ?: 1) >= 3)
        snapshotReplies.await(node, query.id, if (refreshClimate || query.refreshCharging) 45_000L else 12_000L) {
            sendTo(ctx, node, WearKeyProtocol.PATH_SNAPSHOT_QUERY, Json.encodeToString(query).encodeToByteArray())
        }
    }

    suspend fun control(ctx: Context, vehicle: WearVehicleId, control: WearControl, arg: String?): String =
        controlReply(ctx, vehicle, control, arg).message

    suspend fun controlReply(
        ctx: Context,
        vehicle: WearVehicleId,
        control: WearControl,
        arg: String? = null,
        keyId: String? = null,
    ): WearControlReply {
        val node = phoneNodeId(ctx) ?: return WearControlReply("", ctx.getString(R.string.wear_err_no_phone))
        val request = WearControlRequest(UUID.randomUUID().toString(), vehicle, control, arg, keyId)
        return controlReplies.await(node, request.id, CONTROL_TIMEOUT_MS) {
            sendTo(ctx, node, WearKeyProtocol.PATH_CONTROL, Json.encodeToString(request).toByteArray())
        } ?: WearControlReply(request.id, ctx.getString(R.string.wear_err_no_response))
    }

    /** Ask the phone for the picture of the car (fire-and-forget; the answer lands in [WearCarStore]).
     *  [knownId] is the picture already held, so an unchanged one is not sent again. */
    suspend fun requestCar(ctx: Context, knownId: String) {
        val node = phoneNodeId(ctx) ?: return
        sendTo(ctx, node, WearKeyProtocol.PATH_CAR_QUERY, knownId.toByteArray(Charsets.UTF_8))
    }

    /** Ask the phone for its link status. [Status.ABSENT] if there's no phone node or it doesn't reply. */
    suspend fun queryStatus(ctx: Context): Status = statusQueries.withLock {
        val node = phoneNodeId(ctx) ?: return Status.ABSENT
        val d = CompletableDeferred<Status>()
        statusWaiter = d
        sendTo(ctx, node, WearKeyProtocol.PATH_STATUS_QUERY)
        try { withTimeoutOrNull(STATUS_TIMEOUT_MS) { d.await() } ?: Status.ABSENT }
        finally { statusWaiter = null }
    }

    /** Ask the phone to release the car link; true once it acks (false on timeout). */
    suspend fun pauseAndAwait(ctx: Context): Boolean = pauseQueries.withLock {
        val node = phoneNodeId(ctx) ?: return true // no phone → nothing holds the link
        val d = CompletableDeferred<Unit>()
        pauseWaiter = d
        try {
            sendTo(ctx, node, WearKeyProtocol.PATH_PAUSE)
            withTimeoutOrNull(PAUSE_TIMEOUT_MS) { d.await(); true } ?: false
        } finally {
            pauseWaiter = null
        }
    }

    /** Tell the phone to take the link back (fire-and-forget — best effort). */
    fun resume(ctx: Context) {
        Wearable.getNodeClient(ctx).connectedNodes.addOnSuccessListener { nodes ->
            nodes.forEach { sendTo(ctx, it.id, WearKeyProtocol.PATH_RESUME) }
        }
    }

    private suspend fun phoneNodeId(ctx: Context): String? =
        suspendCancellableCoroutine { cont ->
            Wearable.getNodeClient(ctx).connectedNodes
                .addOnSuccessListener { nodes -> cont.resume(nodes.firstOrNull()?.id) }
                .addOnFailureListener { cont.resume(null) }
        }

    private fun sendTo(ctx: Context, nodeId: String, path: String, data: ByteArray = ByteArray(0)) {
        Wearable.getMessageClient(ctx).sendMessage(nodeId, path, data)
            .addOnFailureListener { e -> Log.w(TAG, "send $path failed", e) }
    }

    private const val STATUS_TIMEOUT_MS = 3_000L
    private const val PAUSE_TIMEOUT_MS = 6_000L
    private const val CONTROL_TIMEOUT_MS = 30_000L
}
