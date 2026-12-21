package com.openzeekr.app.util

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.openzeekr.app.DepsHolder
import com.openzeekr.app.net.model.InboxMessage
import com.openzeekr.app.net.model.eventKey
import com.openzeekr.app.net.model.isUnnamedSwitchNotice
import com.openzeekr.app.net.model.messageQuery
import com.openzeekr.app.net.model.notificationDigest
import com.openzeekr.app.net.model.switchEvent
import com.openzeekr.core.R
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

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

    enum class Source { PUSH, INBOX }

    data class AlertTimes(val push: Long, val inbox: Long)

    internal fun Source.timeKey(account: String) = if (this == Source.PUSH) "last_push_$account" else "last_inbox_$account"

    /** The first post wins across both paths. Save the returned record only after Android accepts it. */
    internal data class Receipt(val history: String, val timeKey: String, val notificationId: Int)

    internal fun receipt(account: String, source: Source, msg: InboxMessage, history: String): Receipt? {
        val delivered = history.split(',').filter { it.isNotBlank() }
        val event = msg.eventKey()
        if (event in delivered) return null
        return Receipt((delivered.takeLast(255) + event).joinToString(","), source.timeKey(account),
            (account + event).hashCode())
    }

    /** Only observe while diagnostics is open. Keep just the latest post time per source and account. */
    fun alertTimes(ctx: Context, account: String): Flow<AlertTimes> = callbackFlow {
        val prefs = ctx.getSharedPreferences("car_notify", Context.MODE_PRIVATE)
        val push = Source.PUSH.timeKey(account)
        val inbox = Source.INBOX.timeKey(account)
        fun read() = trySend(AlertTimes(prefs.getLong(push, 0), prefs.getLong(inbox, 0)))
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == push || key == inbox || key == null) read()
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        read()
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    fun accountKey(cfg: com.openzeekr.app.config.SecretsConfig) =
        notificationDigest(cfg.inboxUrl + "|" + cfg.accountUuid.ifBlank { cfg.userId.ifBlank { cfg.email } })

    /** Do not update delivery history when Android rejects the notification. */
    @Synchronized
    fun notify(ctx: Context, source: Source, msg: InboxMessage, expectedAccount: String? = null) {
        val deps = (ctx.applicationContext as? DepsHolder)?.deps ?: return
        val cfg = deps.config.current()
        if (cfg.accessToken.isBlank()) return
        val account = accountKey(cfg)
        if (expectedAccount != null && account != expectedAccount) return
        val prefs = ctx.getSharedPreferences("car_notify", Context.MODE_PRIVATE)
        val key = "delivered_$account"
        val next = receipt(account, source, msg, prefs.getString(key, "").orEmpty()) ?: return
        val notificationId = next.notificationId
        ensureChannels(ctx)
        val display = deps.control.displayMessage(msg)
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
        val manager = NotificationManagerCompat.from(ctx)
        if (!manager.areNotificationsEnabled() ||
            manager.getNotificationChannel(n.channelId)?.importance == NotificationManager.IMPORTANCE_NONE) return
        runCatching { manager.notify(notificationId, n) }.onSuccess {
            prefs.edit().putString(key, next.history)
                .putLong(next.timeKey, System.currentTimeMillis()).apply()
            Logx.d("messages", "Car alert posted via $source")
        }.onFailure { Logx.w("messages", "Could not post car alert via $source") }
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
        action: NotificationCompat.Action? = null,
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
            .apply { action?.let { addAction(it) } }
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
