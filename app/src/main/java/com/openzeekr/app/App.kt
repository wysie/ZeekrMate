package com.openzeekr.app

import com.openzeekr.app.util.catchingFailure
import android.app.Activity
import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import com.openzeekr.app.net.AccountLogin
import com.openzeekr.app.remote.VehicleReading
import com.openzeekr.app.remote.VehicleReportHints
import com.openzeekr.app.widget.WidgetSelection
import com.openzeekr.app.util.CarNotifier
import com.openzeekr.app.util.Logx
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class App : Application(), DepsHolder {
    override lateinit var deps: Deps
        private set

    internal val push by lazy { com.openzeekr.app.push.PushRegistrar(this, deps.config, deps.appScope) }

    /** Online heartbeat runs ONLY while the app is in the foreground (see below). */
    private var heartbeatJob: Job? = null

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW) com.openzeekr.app.ui.Hero3dAssets.trimMemory()
    }

    override fun onCreate() {
        super.onCreate()
        // Register before FCM can auto-display a background notification, and expose all categories
        // in Android settings even before the first message arrives.
        CarNotifier.ensureChannels(this)
        deps = Deps(this)
        deps.appScope.launch(Dispatchers.IO) { AppUpdateWorker.pruneDownloads(this@App) }
        com.openzeekr.app.widget.WidgetVehicle.observe(this, deps)
        registerActivityLifecycleCallbacks(ForegroundTracker())
        // Arm the opt-in lock-screen force-unlock: registers the runtime ACTION_SCREEN_ON receiver (it
        // can't be manifest-declared) that, when the feature is enabled and the phone is still locked,
        // raises the transparent combo-listener over the keyguard via a full-screen intent. The receiver
        // stays alive because the BLE foreground service keeps the process up; the per-screen-on gate
        // (flag + secure lock) is re-checked live, so this is safe to arm unconditionally at startup.
        com.openzeekr.app.forceunlock.ForceUnlockManager.init(this)
        // Silent Android Auto cert upkeep: if the AA Enhancement feature is enabled, load the
        // cached cert and (throttled) refresh it from the latest gearhead APK before it expires.
        // Runs on a background thread and no-ops when the feature is off or on pre-13 devices, so
        // the user never sees a cert prompt unless extraction is completely unusable.
        AaCertMaintenance.maintain(this, deps.appScope)
        // Mirror the Android Auto status bus into the shared on-device log so the projection
        // lifecycle (WiFi connected, head-unit-server mode, bootstrap complete, errors) is visible
        // in the "Copy (encrypted)" log - the :aa module otherwise only writes to logcat.
        AaCertMaintenance.installLogBridge()
    }

    /**
     * The account's "online device" heartbeat (ms-app-online-manager/app/hb) - the
     * vehicle only executes remote (cloud) commands for the online device. We keep it
     * strictly a foreground concern (NOT in the BLE foreground service): it starts when
     * the app comes to the foreground and stops when it leaves. Manual commands also
     * send one right before firing (see RemoteControlRepository).
     */
    private fun startHeartbeat() {
        deps.vehicleState.start()   // Subscribe to vehicle updates while visible.
        if (heartbeatJob?.isActive == true) return
        heartbeatJob = deps.appScope.launch {
            // Exponential backoff for AUTH rejections (HTTP 401 / 079020 "Invalid token"). A tester log
            // showed the app hammering a dead gateway 262x over 56 min when the WRONG region was selected
            // (EU token -> SEA gateway). Instead of retrying at full cadence forever, we double the wait
            // on each consecutive auth failure up to a cap, raise a user banner (see Deps.authAlert), and
            // reset the moment anything succeeds. A plain network/offline failure does NOT escalate (the
            // car's offline features keep working; we just retry at the normal cadence).
            val hints = VehicleReportHints()
            var backoffMs = HEARTBEAT_INTERVAL_MS
            while (isActive) {
                val config = deps.config.current()
                if (config.accessToken.isNotBlank()) {
                    val selection = WidgetSelection.from(config)
                    val r = catchingFailure { AccountLogin(deps.config).heartbeat() }
                    if (r.isSuccess) {
                        val current = deps.config.current()
                        if (selection != null && selection == WidgetSelection.from(current) && config.baseUrl == current.baseUrl) {
                            val snapshot = deps.vehicleState.snapshot.value?.takeIf { it.vin == selection.vin }
                            if (hints.hasNewReport("${current.baseUrl}/${selection.key}", r.getOrNull(), snapshot?.status?.updateTime)) {
                                deps.vehicleState.foregroundRefresh.request(VehicleReading.STATUS)
                            }
                        }
                        backoffMs = HEARTBEAT_INTERVAL_MS
                        deps.authAlert.onAuthOk()
                    } else {
                        val e = r.exceptionOrNull()
                        Logx.w("app", "app/hb failed: ${e?.message}")
                        if (AccountLogin.isAuthRejection(e)) {
                            deps.authAlert.onAuthRejected(AccountLogin.authRejectionCode(e))
                            backoffMs = (backoffMs * 2).coerceAtMost(HEARTBEAT_BACKOFF_MAX_MS)
                            Logx.w("app", "app/hb auth-rejected (wrong region?) - backing off to ${backoffMs / 1000}s")
                        } else {
                            backoffMs = HEARTBEAT_INTERVAL_MS   // transient/offline: keep normal cadence
                        }
                    }
                } else {
                    // Logged out: nothing to heartbeat. Reset so a later sign-in starts clean.
                    backoffMs = HEARTBEAT_INTERVAL_MS
                    deps.authAlert.onAuthOk()
                }
                // Wait out the (possibly backed-off) interval, but wake IMMEDIATELY on a manual
                // "Re-check now" tap so the retry bypasses the backoff.
                withTimeoutOrNull(backoffMs) { deps.recheckAuth.first() }
            }
        }
    }

    private fun stopHeartbeat() {
        heartbeatJob?.cancel(); heartbeatJob = null
        deps.vehicleState.stop()
    }

    /** Counts started activities to derive a reliable foreground/background flag. */
    private inner class ForegroundTracker : ActivityLifecycleCallbacks {
        private var started = 0
        private var mainPaused = false
        private val connectivity = getSystemService(ConnectivityManager::class.java)
        private var networkCallback: ConnectivityManager.NetworkCallback? = null

        private fun observeNetwork() {
            val manager = connectivity ?: return
            val callback = object : ConnectivityManager.NetworkCallback() {
                private var online = manager.activeNetwork?.takeIf { network ->
                    manager.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
                }

                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    if (networkCallback !== this) return
                    val validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    if (validated && network != online) refreshOnReturn()
                    online = network.takeIf { validated }
                }

                override fun onLost(network: Network) {
                    if (network == online) online = null
                }
            }
            networkCallback = callback
            try {
                manager.registerDefaultNetworkCallback(callback, Handler(Looper.getMainLooper()))
            } catch (e: RuntimeException) {
                networkCallback = null
                Logx.w("app", "Network monitor unavailable: ${e.javaClass.simpleName}")
            }
        }

        private fun refreshOnReturn() {
            if (deps.config.current().accessToken.isBlank()) return
            deps.vehicleState.foregroundRefresh.requestAll()
            deps.capabilities.ensureLoaded()
        }

        override fun onActivityStarted(activity: Activity) {
            if (activity is com.openzeekr.app.forceunlock.ForceUnlockActivity) return
            started++
            if (started == 1) {
                AppForeground.isForeground = true
                startHeartbeat()
                observeNetwork()
                deps.proximity.onScreenOn()
            }
        }
        override fun onActivityStopped(activity: Activity) {
            if (activity is com.openzeekr.app.forceunlock.ForceUnlockActivity) return
            started = (started - 1).coerceAtLeast(0)
            if (started == 0) {
                mainPaused = false
                networkCallback?.let { connectivity?.unregisterNetworkCallback(it) }
                networkCallback = null
                AppForeground.isForeground = false
                stopHeartbeat()
            }
        }
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
        override fun onActivityResumed(activity: Activity) {
            if (activity is MainActivity && mainPaused) {
                mainPaused = false
                refreshOnReturn()
                deps.proximity.onScreenOn()
            }
        }
        override fun onActivityPaused(activity: Activity) {
            if (activity is MainActivity) mainPaused = true
        }
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
        override fun onActivityDestroyed(activity: Activity) {}
    }

    private companion object {
        private const val HEARTBEAT_INTERVAL_MS = 30_000L
        // Cap for the auth-failure backoff: ~4 min between retries once a 401 persists, so a wrong-region
        // token can't keep hammering the gateway while the user fixes it (or taps "Re-check now").
        private const val HEARTBEAT_BACKOFF_MAX_MS = 240_000L
    }
}
