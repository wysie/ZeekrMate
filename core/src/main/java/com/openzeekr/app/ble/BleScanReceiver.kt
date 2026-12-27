package com.openzeekr.app.ble

import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import com.openzeekr.app.DepsHolder
import com.openzeekr.app.util.Logx
import com.openzeekr.app.wear.WearLinkArbiter

/**
 * Receives the HARDWARE-OFFLOADED presence scan (see [DkBleManager.armPresenceScan]). The Bluetooth
 * controller fires this PendingIntent — with the CPU otherwise asleep — when the car's advert
 * enters range (FIRST_MATCH) or leaves it (MATCH_LOST). We hand the signal to [ProximityService],
 * which acquires a short wakelock and connects (approach) or locks + re-idles (walk-away).
 *
 * This is the zero-CPU replacement for the always-on wakelock + continuous foreground scan: idle
 * costs nothing, we only spend power once the car is actually nearby.
 */
class BleScanReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_SCAN_RESULT) return
        val deps = (context.applicationContext as? DepsHolder)?.deps ?: return
        val ble = deps.ble
        val config = deps.config.current()
        val scanEnabled = config.isAutoProximityEnabled && config.presenceOffloadEnabled &&
            ble.adapterEnabled.value && ble.hasCredential
        val callbackType = intent.getIntExtra(BluetoothLeScanner.EXTRA_CALLBACK_TYPE, 0)
        val errorCode = intent.getIntExtra(BluetoothLeScanner.EXTRA_ERROR_CODE, -1)
        val regId = intent.getLongExtra(EXTRA_PRESENCE_REG_ID, -1L)
        if (!ble.matchesPresenceRegistration(regId)) {
            Logx.d("ble", "presence callback ignored: stale registration id=$regId (type=$callbackType err=$errorCode)")
            return
        }
        if (errorCode != -1) {
            Logx.e("ble", "presence scan error via PendingIntent: $errorCode (controller dropped the offload)")
            // The offloaded scan is gone: clear the armed flag so keep-alive re-arms it.
            if (ble.onPresenceScanDropped(regId) && scanEnabled) ProximityService.start(context)
            return
        }

        // Android may deliver a result queued before the user switched off the scan.
        if (!scanEnabled) return

        @Suppress("UNCHECKED_CAST")
        val results: List<ScanResult> =
            (intent.getParcelableArrayListExtra<ScanResult>(BluetoothLeScanner.EXTRA_LIST_SCAN_RESULT)
                ?: emptyList())

        when (callbackType) {
            ScanSettings.CALLBACK_TYPE_MATCH_LOST -> {
                if (!ble.onPresenceLost(results, regId)) return
                Logx.d("ble", "presence MATCH_LOST — car out of range")
            }
            else -> {
                // FIRST_MATCH (or ALL_MATCHES fallback): the car just came into range.
                val primed = ble.primeFromPresenceDetailed(results, regId) ?: return
                val newEncounter = primed.freshEncounter
                val best = primed.result
                val mac = best.device.address
                val rssi = best.rssi
                // Keep the range hint for the phone to use when the watch returns the link.
                if (!config.canConnectFromPresence(WearLinkArbiter.linkSuspended.value)) return
                // Repeated advertisements while parked are not new evidence of travel.
                if (newEncounter) deps.recheckParkingOnEncounter()
                if (deps.parkedInKeyExclusion.value) return
                when (ble.state.value) {
                    DkBleManager.State.CONNECTING, DkBleManager.State.CONNECTED, DkBleManager.State.SESSION_READY -> {
                        // The scan stays armed during a session, so it can report the car while we're
                        // already linked. On SIGMOTION / passive phones, a fresh FIRST_MATCH after
                        // MATCH_LOST may be our only screen-off wake signal: let ProximityController
                        // decide whether to run a single probe or open a short approach window.
                        if (ble.state.value == DkBleManager.State.SESSION_READY && newEncounter &&
                            deps.motion.requiresIdleRecheck &&
                            deps.proximity.onPresenceReenteredWhileConnected(rssi)) {
                            holdCpuForEngage(context)
                        }
                        Logx.d("ble", "presence FIRST_MATCH rssi=$rssi — link already ${ble.state.value}")
                        return
                    }
                    else -> {}
                }
                Logx.d("ble", "presence FIRST_MATCH rssi=$rssi — waking to connect")
                // The broadcast's own wakelock ends when onReceive returns, but the connect only starts
                // once the service's onStartCommand runs and manageWakeLock reacts to CONNECTING. Screen
                // off, the CPU can suspend in that gap. Bridge it with a short self-expiring wakelock.
                holdCpuForEngage(context)
                if (!ProximityService.notifyPresent(context, mac)) {
                    // FGS start refused (background-start restriction): engage in-process anyway
                    // and make sure the monitor/motion loops are running to handle the session.
                    Logx.w("ble", "presence: service start refused - engaging directly from receiver")
                    if (config.phoneProximityEnabled) {
                        runCatching { deps.motion.start() }
                        runCatching { deps.proximity.start() }
                    }
                    runCatching { ble.engageFromPresence(mac) }
                }
            }
        }
    }

    companion object {
        // The receiver and service run in the same process. Coalesce duplicate advertisements
        // and keep the timeout as a fallback when Android refuses to start the service.
        private var bridge: PowerManager.WakeLock? = null

        @Synchronized
        private fun holdCpuForEngage(context: Context) {
            if (bridge?.isHeld == true) return
            bridge = runCatching {
                val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
                pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, ENGAGE_WAKELOCK_TAG).apply {
                    setReferenceCounted(false)
                    acquire(ENGAGE_WAKELOCK_MS)
                }
            }.getOrNull()
        }

        @Synchronized
        internal fun releaseBridge() {
            runCatching { bridge?.takeIf { it.isHeld }?.release() }
            bridge = null
        }

        const val ACTION_SCAN_RESULT = "com.openzeekr.app.ble.PRESENCE_SCAN_RESULT"
        const val EXTRA_PRESENCE_REG_ID = "com.openzeekr.app.ble.EXTRA_PRESENCE_REG_ID"
        private const val ENGAGE_WAKELOCK_TAG = "openzeekr:presence-engage"
        private const val ENGAGE_WAKELOCK_MS = 30_000L
    }
}
