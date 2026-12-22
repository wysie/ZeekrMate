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
        val path = removedId?.takeIf(String::isNotBlank)?.let(WearKeyProtocol::revocationPath)
        if (path != null) {
            val marker = com.google.android.gms.wearable.PutDataRequest.create(path).setData(byteArrayOf(1)).setUrgent()
            Wearable.getDataClient(ctx).putDataItem(marker)
                .addOnFailureListener { failure -> Log.w(TAG, "Could not queue watch key removal", failure) }
        }
        Wearable.getNodeClient(ctx).connectedNodes
            .addOnSuccessListener { nodes ->
                val mc = Wearable.getMessageClient(ctx)
                nodes.forEach { node ->
                    mc.sendMessage(node.id, WearKeyProtocol.PATH_PURGE, path.orEmpty().toByteArray(Charsets.UTF_8))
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
        Wearable.getMessageClient(ctx).sendMessage(nodeId, WearKeyProtocol.PATH_KEY,
            Json.encodeToString(blob).toByteArray(Charsets.UTF_8)).addOnCompleteListener { result(it.isSuccessful) }
    }
}
