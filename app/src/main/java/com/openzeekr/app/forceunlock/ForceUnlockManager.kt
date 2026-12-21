package com.openzeekr.app.forceunlock

import android.app.Application
import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.openzeekr.app.DepsHolder
import com.openzeekr.app.ble.PassiveKeyTarget
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import com.openzeekr.app.util.Logx
import com.openzeekr.core.R

/**
 * Lock-screen force-unlock (opt-in, feature-flagged by [com.openzeekr.app.config.SecretsConfig.forceUnlockKeyCombo]).
 *
 * The whole mechanism is designed around two hard platform limits:
 *  - `ACTION_SCREEN_ON` CANNOT be manifest-registered on modern Android, so we register a receiver for it
 *    at RUNTIME, from [App.onCreate] via [init]. The process stays alive because the app's BLE foreground
 *    service runs, so the runtime registration survives.
 *  - A background receiver may NOT launch an activity (background-activity-launch limits). The call-screen
 *    trick gets around that: we post a FULL-SCREEN-INTENT notification, and the system itself brings up the
 *    transparent [ForceUnlockActivity] over the keyguard (exactly how an incoming-call screen appears).
 *
 * Gate on every screen-on: the feature flag is on AND [KeyguardManager.isDeviceLocked] is true (phone still
 * locked). If the phone is already unlocked there is nothing to force - the user can just use the app. The
 * activity owns the rest (the ~4 s listen window, the double-volume gesture, and the BLE lock/unlock).
 *
 * A live session or a matching advertisement must identify the selected car first.
 */
object ForceUnlockManager {

    /** Dedicated HIGH-importance channel for the full-screen launch (separate from the car-alert channels). */
    const val CHANNEL_ID = "force_unlock_combo"
    /** Stable id so a second screen-on just replaces the pending launch notification instead of stacking. */
    private const val NOTIF_ID = 0x0ED9

    @Volatile private var registered = false
    private var rangeCheck: Job? = null
    private var nearby: PassiveKeyTarget? = null
    private const val EXTRA_DETECTED_AT = "detectedAt"

    internal fun target(intent: Intent): PassiveKeyTarget? {
        val at = intent.getLongExtra(EXTRA_DETECTED_AT, -1L)
        return nearby?.takeIf { at >= 0 && android.os.SystemClock.elapsedRealtime() - at in 0L..LISTEN_WINDOW_MS }
    }

    /**
     * Register the runtime `ACTION_SCREEN_ON` receiver. Idempotent and safe to call unconditionally on
     * startup: the per-screen-on gate (flag + secure lock + locked) is re-checked live in [onScreenOn], so
     * there is no need to re-register when the user flips the toggle. Registered on the application context
     * so it lives for the whole process.
     */
    fun init(app: Application) {
        if (registered) return
        registered = true
        ensureChannel(app)
        val filter = IntentFilter(Intent.ACTION_SCREEN_ON).apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        // SCREEN_ON is a protected system broadcast, so no exported/NOT_EXPORTED choice matters, but keep
        // the modern overload's flag explicit for lint on API 33+.
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
                app.registerReceiver(screenOnReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            else
                app.registerReceiver(screenOnReceiver, filter)
        }.onFailure { Logx.w("forceunlock", "screen-on receiver register failed: ${it.message}") }
        Logx.d("forceunlock", "screen-on receiver registered (combo force-unlock armed when enabled)")
    }

    private val screenOnReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (ctx == null) return
            rangeCheck?.cancel()
            nearby = null
            if (intent?.action == Intent.ACTION_SCREEN_ON) onScreenOn(ctx.applicationContext)
            else clearNotification(ctx)
        }
    }

    private fun onScreenOn(ctx: Context) {
        val deps = (ctx.applicationContext as? DepsHolder)?.deps ?: return
        val keyguard = ctx.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager ?: return
        val audio = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        fun currentTarget(): PassiveKeyTarget? {
            val cfg = deps.config.current()
            if (!cfg.forceUnlockKeyCombo || !keyguard.isDeviceSecure || !keyguard.isDeviceLocked) return null
            // Leave the volume buttons alone during calls, screening and ringing.
            if (audio?.mode != AudioManager.MODE_NORMAL) return null
            return deps.ble.passiveKeyTarget(cfg)
        }
        val selected = currentTarget() ?: return
        rangeCheck = deps.appScope.launch {
            if (deps.ble.isCarPresent(selected.vin) && currentTarget() == selected) {
                nearby = selected
                launchViaFullScreenIntent(ctx)
            }
        }
    }

    /**
     * Post a full-screen-intent notification whose target is [ForceUnlockActivity]. On a locked device the
     * system launches that activity straight away (call-screen behaviour), which is what sidesteps the
     * background-activity-launch limit a plain `startActivity` from here would hit.
     *
     * Android 14+ gates `USE_FULL_SCREEN_INTENT` behind a user grant ([NotificationManager.canUseFullScreenIntent]).
     * We guard gracefully: when the grant is missing the activity won't auto-launch, but the notification
     * still posts as a high-priority heads-up the user can tap - the feature degrades, it doesn't crash.
     */
    private fun launchViaFullScreenIntent(ctx: Context) {
        val activityIntent = Intent(ctx, ForceUnlockActivity::class.java)
            .putExtra(EXTRA_DETECTED_AT, android.os.SystemClock.elapsedRealtime())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_HISTORY)
        val fullScreenPi = PendingIntent.getActivity(
            ctx, NOTIF_ID, activityIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val mgr = ctx.getSystemService(NotificationManager::class.java)
        val canFullScreen = Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE ||
            (mgr?.canUseFullScreenIntent() ?: false)
        if (!canFullScreen)
            Logx.w("forceunlock", "USE_FULL_SCREEN_INTENT not granted (Android 14+) - combo launch may not auto-appear")

        val n = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_zeekrmate_notification)
            .setContentTitle("Car control ready")
            .setContentText("Double-press volume up to unlock the car, volume down to lock.")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            // high priority + full-screen intent = the system raises ForceUnlockActivity over the keyguard.
            .setFullScreenIntent(fullScreenPi, true)
            .setContentIntent(fullScreenPi)
            .setAutoCancel(true)
            .setOngoing(false)
            .setTimeoutAfter(LISTEN_WINDOW_MS)   // the heads-up self-dismisses with the listen window
            .build()
        runCatching { NotificationManagerCompat.from(ctx).notify(NOTIF_ID, n) }
            .onFailure { Logx.w("forceunlock", "full-screen-intent notify failed: ${it.message}") }
    }

    /** Clear the launch notification (called by the activity once it is up / done). */
    fun clearNotification(ctx: Context) {
        runCatching { NotificationManagerCompat.from(ctx).cancel(NOTIF_ID) }
    }

    private fun ensureChannel(ctx: Context) {
        val mgr = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (mgr.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID, "Force unlock", NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Lets a lock-screen volume gesture lock or unlock the car."
            setShowBadge(false)
        }
        mgr.createNotificationChannel(channel)
    }

    /** How long the listen window stays open (must match [ForceUnlockActivity.LISTEN_WINDOW_MS]).
     *  4 s: plenty for a double-volume gesture, then the normal lock screen is revealed. */
    const val LISTEN_WINDOW_MS = 4_000L
}
