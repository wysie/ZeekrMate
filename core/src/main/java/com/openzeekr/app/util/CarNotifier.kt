package com.openzeekr.app.util

import android.Manifest
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.openzeekr.app.DepsHolder
import com.openzeekr.app.net.model.InboxMessage
import com.openzeekr.app.net.model.eventKey
import com.openzeekr.app.net.model.notificationDigest
import com.openzeekr.app.net.model.messageQuery
import com.openzeekr.app.net.model.switchEvent
import com.openzeekr.app.net.model.isUnnamedSwitchNotice
import com.openzeekr.app.net.model.forDisplay
import com.openzeekr.core.R

/**
 * Surfaces push and polled inbox messages on separate Android channels, so charging, security,
 * controls, updates, service and news can each be silenced independently. The ongoing "Digital key"
 * foreground-service notification has its own channel. Unknown messages and FCM notifications
 * displayed directly by the SDK retain the original car_alerts channel as a fallback.
 */
object CarNotifier {
    /** Intent extra carrying a message-centre deep link (push `url`, e.g. zeekr-overseas://…). */
    const val EXTRA_DEEP_LINK = "com.openzeekr.app.extra.DEEP_LINK"

    // Labels refresh once per process; revisit this cache if translations are added.
    private var channelsRegistered = false

    @Synchronized
    fun ensureChannels(ctx: Context) {
        if (channelsRegistered || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val mgr = ctx.getSystemService(NotificationManager::class.java) ?: return
        val legacy = mgr.getNotificationChannel(CarNotificationCategory.OTHER.channelId)
        for (category in CarNotificationCategory.entries) {
            val name = ctx.getString(category.nameRes)
            val channel = mgr.getNotificationChannel(category.channelId)
                ?: NotificationChannel(category.channelId, name, legacy?.importance ?: NotificationManager.IMPORTANCE_HIGH).apply {
                    // Seed NEW categories from the old channel: splitting must not unmute alerts or
                    // discard the user's chosen sound. Existing categories keep their own settings.
                    legacy?.let {
                        setSound(it.sound, it.audioAttributes)
                        vibrationPattern = it.vibrationPattern
                        enableVibration(it.shouldVibrate())
                        enableLights(it.shouldShowLights())
                        lightColor = it.lightColor
                        setShowBadge(it.canShowBadge())
                        // Android doesn't let apps copy per-channel lockscreen/DND user overrides.
                    }
                }
            channel.name = name
            channel.description = ctx.getString(category.descriptionRes)
            mgr.createNotificationChannel(channel)
        }
        // Only cache successful registration. Notification bursts need no more channel IPC calls.
        channelsRegistered = true
    }

    internal fun accountKey(cfg: com.openzeekr.app.config.SecretsConfig) =
        notificationDigest(cfg.inboxUrl + "|" + cfg.accountUuid.ifBlank { cfg.userId.ifBlank { cfg.email } })

    /** Do not update delivery history when Android rejects the notification. */
    @Synchronized
    fun notify(ctx: Context, msg: InboxMessage) {
        val account = (ctx.applicationContext as? DepsHolder)?.deps?.config?.current()?.let(::accountKey) ?: return
        val prefs = ctx.getSharedPreferences("car_notify", Context.MODE_PRIVATE)
        val key = "delivered_$account"
        val delivered = prefs.getString(key, "").orEmpty().split(',').filter { it.isNotBlank() }
        val event = msg.eventKey()
        if (event in delivered) return
        val notificationId = (account + event).hashCode()
        ensureChannels(ctx)
        val display = (ctx.applicationContext as? DepsHolder)?.deps?.control?.displayMessage(msg) ?: msg.forDisplay()
        if (display.isUnnamedSwitchNotice()) {
            val event = msg.switchEvent + switchEvent(messageQuery(msg.redirectUrl))
            Logx.d("messages", "Unidentified switch: codes=${event.reportCodes}, namedHints=${event.names}, " +
                "hasMode=${event.modes.isNotEmpty()}, hasVin=${event.vins.isNotEmpty()}, " +
                "hasOperationId=${event.operationIds.isNotEmpty()}")
            return  // Still visible in Messages.
        }
        val title = display.title?.takeIf { it.isNotBlank() } ?: "Zeekr"
        val text = display.body?.takeIf { it.isNotBlank() }
        val launch = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            // Carry the push/message deep link (redirectUrl) so a tap can route to it; harmless
            // when absent (falls back to plain "open the app").
            ?.apply { msg.redirectUrl?.takeIf { it.isNotBlank() }?.let { putExtra(EXTRA_DEEP_LINK, it) } }
        val pi = launch?.let {
            PendingIntent.getActivity(
                ctx, notificationId, it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
        val n = NotificationCompat.Builder(ctx, CarNotificationCategory.forMessage(msg).channelId)
            .setSmallIcon(R.drawable.ic_zeekrmate_notification)
            .setContentTitle(title)
            .setContentText(text)
            .apply { if (text != null) setStyle(NotificationCompat.BigTextStyle().bigText(text)) }
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .apply { pi?.let { setContentIntent(it) } }
            .build()
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(ctx,
                Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        runCatching { NotificationManagerCompat.from(ctx).notify(notificationId, n) }.onSuccess {
            // Only digests are persisted. Push and polling share this bounded delivery history.
            prefs.edit().putString(key, (delivered.takeLast(255) + event).joinToString(",")).apply()
        }
    }

    /**
     * Post a standalone, app-generated alert (not an inbox message) on [category]'s channel - e.g. the
     * walk-away lock verification warning that the car couldn't lock because a door is open. Reusing a
     * stable [notifId] per alert kind means later calls UPDATE the same notification instead of stacking.
     * [ongoing] keeps it sticky while the condition persists (cleared with a final non-ongoing update or
     * [cancelAlert]). No-ops (via runCatching) when POST_NOTIFICATIONS isn't granted.
     */
    fun notifyAlert(
        ctx: Context,
        category: CarNotificationCategory,
        title: String,
        text: String?,
        notifId: Int,
        ongoing: Boolean = false,
    ) {
        ensureChannels(ctx)
        val launch = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pi = launch?.let {
            PendingIntent.getActivity(
                ctx, notifId, it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
        val n = NotificationCompat.Builder(ctx, category.channelId)
            .setSmallIcon(R.drawable.ic_zeekrmate_notification)
            .setContentTitle(title)
            .setContentText(text)
            .apply { if (text != null) setStyle(NotificationCompat.BigTextStyle().bigText(text)) }
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOnlyAlertOnce(true)
            .setOngoing(ongoing)
            .setAutoCancel(!ongoing)
            .apply { pi?.let { setContentIntent(it) } }
            .build()
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(ctx,
                Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        runCatching { NotificationManagerCompat.from(ctx).notify(notifId, n) }
    }

    /** Dismiss an alert previously posted by [notifyAlert]. */
    fun cancelAlert(ctx: Context, notifId: Int) {
        runCatching { NotificationManagerCompat.from(ctx).cancel(notifId) }
    }

    /** Stable notification id for the walk-away lock-verification alert (so updates replace it). */
    const val LOCK_ALERT_ID = 0x10C7
    const val WALK_AWAY_SENTRY_ID = 0x10C8
}
