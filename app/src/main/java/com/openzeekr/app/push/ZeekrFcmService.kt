package com.openzeekr.app.push

import android.content.Intent
import android.os.Bundle
import com.openzeekr.app.AppForeground
import com.openzeekr.app.DepsHolder
import com.openzeekr.app.remote.remotePushReadings
import com.openzeekr.app.widget.WidgetSelection
import com.openzeekr.app.widget.WidgetVehicle
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.openzeekr.app.net.model.switchEvent
import com.openzeekr.app.net.model.messageQuery
import com.openzeekr.app.net.model.InboxMessage
import com.openzeekr.app.util.CarNotifier
import com.openzeekr.app.util.Logx
import kotlinx.serialization.json.contentOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers

/**
 * Receives the car's message-centre pushes via FCM (the STOCK Firebase project — see
 * core/res/values/secrets_firebase.xml) so security alarms (break-in / intrusion / abnormal
 * parking / tow), charging, OTA and service messages arrive with the screen off, instead of
 * waiting for [com.openzeekr.app.ble.ProximityService]'s 5-minute inbox poll (kept as fallback).
 *
 * Payload handling (matches the stock ZeekrFirebaseMessagingService + the FCM SDK contract):
 *  - NOTIFICATION messages: the FCM SDK auto-displays them on the default channel when the app is
 *    backgrounded, and delivers them to [onMessageReceived] only when foregrounded. We re-post them
 *    ourselves on the matching car-notification channel when we do get them.
 *  - DATA messages: always delivered to [onMessageReceived] (foreground AND background), which is
 *    what lets an alarm surface with the screen off. Stock reads only data["url"] (a
 *    `zeekr-overseas://…` deep link); we also read title/content/body so we can render the alert.
 *
 * NOTE: whether a given alarm is sent as notification-only, data-only, or both is decided
 * server-side. Only data-only messages reach us in the background; notification and mixed
 * notification+data pushes are shown by the SDK, using our fallback channel unless the server
 * specifies an existing channel ID. Those messages cannot be classified by this callback.
 */
class ZeekrFcmService : FirebaseMessagingService() {

    // Test diagnostics also cover notification messages displayed directly by the SDK.
    // Intake occurs before the SDK's duplicate filtering and display decisions.
    override fun handleIntent(intent: Intent) {
        if (intent.action == "com.google.android.c2dm.intent.RECEIVE" &&
            intent.getStringExtra("message_type").let { it == null || it == "gcm" }) {
            runCatching {
                val message = RemoteMessage(intent.extras ?: Bundle())
                Logx.d(TAG, "FCM_RECEIVED receivedAtMs=${System.currentTimeMillis()} " +
                    "sentAtMs=${message.sentTime} hasNotification=${message.notification != null} " +
                    "foreground=${AppForeground.isForeground}")
            }
        }
        super.handleIntent(intent)
    }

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
                Logx.d(TAG, "OTA status push -> vin=${s("vin")} status=${s("status")} reason=${s("reason")}")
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
        val id = message.messageId ?: data["msgId"] ?: data["url"] ?: "$title:${System.currentTimeMillis()}"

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
            deliverySource = "Push",
        )
    }

    /** FCM rotated our token — re-register it with the message centre (if we're logged in). */
    override fun onNewToken(token: String) {
        super.onNewToken(token)
        Logx.d(TAG, "Firebase delivery token refreshed")
        // Process-lifetime scope (not the short-lived service): the register POST must outlive
        // this callback returning.
        PushRegistrar.fromContext(applicationContext, appScope).onNewToken(token)
    }

    private companion object {
        const val TAG = "fcm"
        /** Survives service teardown so an in-flight registration isn't cancelled. */
        val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    }
}
