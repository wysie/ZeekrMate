package com.openzeekr.wear

import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import com.openzeekr.app.ble.DkIdentity
import com.openzeekr.app.wear.WearKeyProtocol
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

/**
 * Receives the phone's cloned DK credential over the Wear Data Layer and stores it locally,
 * then arms the BLE session ([WearKeyState.refresh]). Runs in the app process, so the
 * [WearKeyState] flow it updates is the same one the UI observes.
 */
class KeySyncService : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) {
        when (event.path) {
            WearKeyProtocol.PATH_KEY -> importKey(event)
            WearKeyProtocol.PATH_PURGE -> {
                if (event.data.isEmpty()) {
                    // Legacy phone builds sent an empty payload for remove-all.
                    purgeKey()
                } else {
                    val payload = event.data.toString(Charsets.UTF_8)
                    payload.toLongOrNull()?.let(::applyCutoff) ?: purgeIfMatching(payload)
                }
            }
            WearKeyProtocol.PATH_STATUS -> {
                val m = runCatching { Json.decodeFromString<Map<String, String>>(String(event.data, Charsets.UTF_8)) }.getOrNull()
                PhoneLink.onStatus(
                    connected = m?.get("connected") == "1",
                    prox = m?.get("prox") == "1",
                    canRelayLock = m?.get("lockRelay") == "1",
                )
            }
            WearKeyProtocol.PATH_PAUSED -> PhoneLink.onPaused()
            WearKeyProtocol.PATH_SNAPSHOT -> PhoneLink.onSnapshot(event.sourceNodeId, String(event.data, Charsets.UTF_8))
            WearKeyProtocol.PATH_CONTROL_ACK -> PhoneLink.onControlAck(event.sourceNodeId, String(event.data, Charsets.UTF_8))
            WearKeyProtocol.PATH_CAR -> WearCarStore.onImage(applicationContext, event.data)
        }
    }

    override fun onDataChanged(events: com.google.android.gms.wearable.DataEventBuffer) {
        for (event in events) {
            if (event.type != com.google.android.gms.wearable.DataEvent.TYPE_CHANGED) continue
            val path = event.dataItem.uri.path ?: continue
            if (!path.startsWith(WearKeyProtocol.REVOKED_KEY_PREFIX)) continue
            if (path == WearKeyProtocol.REVOKED_ALL) {
                event.dataItem.data?.toString(Charsets.UTF_8)?.toLongOrNull()?.let(::applyCutoff)
            } else purgeIfMatching(path)
        }
    }

    private val revocations by lazy { getSharedPreferences("revoked-watch-keys", MODE_PRIVATE) }

    @Synchronized
    private fun applyCutoff(cutoff: Long) {
        if (cutoff <= revocations.getLong(WearKeyProtocol.REVOKED_ALL, 0)) return
        revocations.edit().putLong(WearKeyProtocol.REVOKED_ALL, cutoff).apply()
        if (WearKeyProtocol.revokedByCutoff(revocations.getLong(WearKeyProtocol.SENT_AT, 0), cutoff)) purgeKey()
    }

    @Synchronized
    private fun purgeIfMatching(path: String) {
        if (!path.startsWith(WearKeyProtocol.REVOKED_KEY_PREFIX) || path == WearKeyProtocol.REVOKED_ALL) return
        revocations.edit().putBoolean(path, true).apply()
        val key = DkIdentity.get(this).credential() ?: return
        if (path == WearKeyProtocol.revocationPath(key.dkId)) purgeKey()
    }

    @Synchronized
    private fun purgeKey() {
        DkIdentity.get(this).wipeAll()
        val ble = com.openzeekr.app.ble.DkBleManager.get(this)
        ble.clearCredential()
        ble.clearCertPins()
        WearKeyState.status.value = getString(R.string.wear_key_removed)
        WearKeyState.refresh(this)
    }

    @Synchronized
    private fun importKey(event: MessageEvent) {
        val raw = String(event.data, Charsets.UTF_8)
        val blob = runCatching {
            Json.decodeFromString<Map<String, String>>(raw)
        }.getOrNull()
        if (blob.isNullOrEmpty()) {
            if (DkIdentity.get(this).isProvisioned) return
            WearKeyState.status.value = null
            return
        }
        val id = blob["book_id"] ?: return
        val sent = blob[WearKeyProtocol.SENT_AT]?.toLongOrNull() ?: 0L
        if (WearKeyProtocol.revokedByCutoff(sent, revocations.getLong(WearKeyProtocol.REVOKED_ALL, 0))) return
        if (revocations.getBoolean(WearKeyProtocol.revocationPath(id), false)) return
        if (runCatching { DkIdentity.get(this).importCredentialBlob(blob - WearKeyProtocol.SENT_AT) }.isFailure) {
            WearKeyState.status.value = getString(R.string.wear_key_incomplete)
            return
        }
        revocations.edit().putLong(WearKeyProtocol.SENT_AT, sent).apply()
        com.openzeekr.app.ble.DkBleManager.get(this).disconnect()
        WearKeyState.status.value = null
        WearKeyState.refresh(this)
    }
}
