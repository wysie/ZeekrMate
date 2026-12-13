package com.openzeekr.app.push

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.openzeekr.app.App
import com.openzeekr.app.AppForeground
import com.openzeekr.app.DepsHolder
import com.openzeekr.app.net.model.InboxMessage
import com.openzeekr.app.net.model.messageQuery
import com.openzeekr.app.net.model.switchEvent
import com.openzeekr.app.remote.remotePushReadings
import com.openzeekr.app.util.CarNotifier
import com.openzeekr.app.util.Logx
import com.openzeekr.app.widget.WidgetSelection
import com.openzeekr.app.widget.WidgetVehicle
import kotlinx.serialization.json.contentOrNull

/**
 * The callback can observe data messages and foreground notifications. Firebase can display
 * a background notification directly. Those alerts cannot be attributed by this callback.
 */
class ZeekrFcmService : FirebaseMessagingService() {

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        val data = message.data
        val notif = message.notification
        Logx.d(TAG, "onMessageReceived hasNotification=${notif != null}")

        val deepLink = data["url"] ?: data["redirectUrl"]                       // zeekr-overseas://… (stock deep link)
        // The message-centre packs the human-facing text + display flags into the deep-link query
        // (title / content / showBanner / showToast), not the data keys, for these pushes.
        val q = messageQuery(deepLink)
        val event = switchEvent(data)
        val deps = (application as? DepsHolder)?.deps
        val selection = deps?.let { WidgetSelection.from(it.config.current()) }
        if (deps != null && selection != null) {
            val readings = remotePushReadings(deepLink, event + switchEvent(q), selection.vin)
            if (readings.isNotEmpty()) {
                if (AppForeground.isForeground) {
                    readings.forEach(deps.vehicleState.foregroundRefresh::request)
                } else if (WidgetVehicle.placed(this)) {
                    WidgetVehicle.enqueue(this, delayMs = 2_000L, forSelection = selection)
                }
            }
        }

        // OTA assignment-status push: the LIVE install lifecycle signal (fresher than versionV2 polling).
        // Fan it out so the Updates screen can track the install in real time. Silent (showBanner=false),
        // so it falls through to the silent-push short-circuit below and raises no notification.
        if (deepLink != null && deepLink.contains("OTAAssignmentStatusUpdate")) {
            runCatching {
                val o = kotlinx.serialization.json.Json.parseToJsonElement(q["data"].orEmpty())
                    .let { it as kotlinx.serialization.json.JsonObject }
                fun s(k: String) = (o[k] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
                OtaStatusBus.emit(
                    OtaStatusBus.Event(vin = s("vin"), status = s("status"), reason = s("reason"), scheduledTime = s("scheduledTime")),
                )
                Logx.d(TAG, "OTA status push received")
            }
        }

        // Prefer the notification payload's title/body, then the data keys, then the deep-link query.
        val title = notif?.title?.ifBlank { null }
            ?: data["title"]?.ifBlank { null }
            ?: q["title"]?.ifBlank { null }
            ?: "Zeekr"
        val body = notif?.body?.ifBlank { null }
            ?: data["content"]?.ifBlank { null }
            ?: data["body"]?.ifBlank { null }
            ?: data["desc"]?.ifBlank { null }
            ?: q["content"]?.ifBlank { null }
            ?: ""
        val id = listOf("msgId", "messageId", "noticeId", "inboxId")
            .firstNotNullOfOrNull { data[it]?.takeIf(String::isNotBlank) } ?: message.messageId

        // Decide whether this push should raise a NOTIFICATION. The stock message-centre sends many
        // silent data pushes (deliverRemoteControlPush: remote-control operation progress like TRS /
        // RSM / RCS) with empty title/content and showBanner=false — those drive in-app UI/toast, not
        // a notification, so posting them produces blank "notifications without message". Rule:
        //  - an FCM NOTIFICATION-payload message → always show (a real alert the server chose to banner);
        //  - a data-only push → show only when showBanner=true, or (flag absent) when it has real text.
        val showBanner = (data["showBanner"] ?: q["showBanner"])?.equals("true", ignoreCase = true)
        val hasContent = title != "Zeekr" || body.isNotBlank()
        val shouldNotify = notif != null || showBanner == true || (showBanner == null && hasContent)
        if (!shouldNotify) {
            Logx.d(TAG, "silent push (showBanner=$showBanner, no content) — not notifying")
            return
        }

        CarNotifier.notify(
            this,
            CarNotifier.Source.PUSH,
            InboxMessage(
                id = id,
                title = title,
                body = body,
                category = data["bizType"],
                redirectUrl = deepLink,
                imageUrl = null,
                timeMs = message.sentTime.takeIf { it > 0 } ?: System.currentTimeMillis(),
                read = false,
                // Read named metadata fields from the query; never classify arbitrary URL text.
                switchEvent = event,
                categoryHints = listOf("bizType", "category", "type", "groupType").flatMap { key ->
                    listOfNotNull(data[key], q[key]).filter { it.isNotBlank() }
                },
            ),
        )
    }

    /** FCM rotated our token — re-register it with the message centre (if we're logged in). */
    override fun onNewToken(token: String) {
        super.onNewToken(token)
        Logx.d(TAG, "Messaging token changed")
        (application as App).push.onNewToken(token)
    }

    private companion object {
        const val TAG = "fcm"
    }
}
