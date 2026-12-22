package com.openzeekr.app.wear

import android.content.Context
import android.util.Log
import com.google.android.gms.wearable.Wearable
import com.openzeekr.app.ble.DkIdentity
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Only the owner of the phone can initiate a one-time transfer to a specific paired watch. */
object PhoneKeyPush {
    private const val TAG = "OZWearKey"

    /** Tell any paired watch to purge its cached key (on Remove key / sign-out). Best-effort. */
    fun purgeWatches(context: Context, removedId: String?) {
        val ctx = context.applicationContext
        val path = WearKeyProtocol.purgePath(removedId)
        // Use phone time for both the cutoff and key delivery. Delayed data items
        // must not erase a newer key sent after signing back in.
        val all = path == WearKeyProtocol.REVOKED_ALL
        val data = if (all) System.currentTimeMillis().toString().toByteArray() else byteArrayOf(1)
        val marker = com.google.android.gms.wearable.PutDataRequest.create(path).setData(data).setUrgent()
        Wearable.getDataClient(ctx).putDataItem(marker)
            .addOnFailureListener { failure -> Log.w(TAG, "Could not queue watch key removal", failure) }
        Wearable.getNodeClient(ctx).connectedNodes
            .addOnSuccessListener { nodes ->
                val mc = Wearable.getMessageClient(ctx)
                nodes.forEach { node ->
                    mc.sendMessage(node.id, WearKeyProtocol.PATH_PURGE, if (all) byteArrayOf() else path.toByteArray(Charsets.UTF_8))
                        .addOnFailureListener { Log.w(TAG, "Watch key removal message failed") }
                }
            }
            .addOnFailureListener { e -> Log.w(TAG, "purge: connectedNodes failed", e) }
    }

    fun sendToWatch(context: Context, nodeId: String, expectedVin: String, expectedKey: String,
                    result: (Boolean) -> Unit) {
        val ctx = context.applicationContext
        Wearable.getNodeClient(ctx).connectedNodes.addOnCompleteListener { task ->
            if (task.isSuccessful && task.result.any { it.id == nodeId && it.isNearby }) {
                sendToNearbyWatch(ctx, nodeId, expectedVin, expectedKey, result)
            } else result(false)
        }
    }

    private fun sendToNearbyWatch(ctx: Context, nodeId: String, expectedVin: String, expectedKey: String,
                                  result: (Boolean) -> Unit) {
        val identity = DkIdentity.get(ctx)
        val cfg = (ctx as? com.openzeekr.app.DepsHolder)?.deps?.config?.current()
        val blob = identity.exportCredentialBlob()
        if (cfg == null || cfg.vin != expectedVin || cfg.accessToken.isBlank() || blob == null ||
            blob["vin"] != expectedVin || blob["book_id"] != expectedKey || expectedKey.isBlank()) {
            result(false)
            return
        }
        val delivery = blob + (WearKeyProtocol.SENT_AT to System.currentTimeMillis().toString())
        Wearable.getMessageClient(ctx).sendMessage(nodeId, WearKeyProtocol.PATH_KEY,
            Json.encodeToString(delivery).toByteArray(Charsets.UTF_8))
            .addOnCompleteListener { result(it.isSuccessful) }
    }
}
