package com.openzeekr.app.ble

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import com.openzeekr.app.DepsHolder
import com.openzeekr.core.R

/** A separate immutable PendingIntent for each retry, even when the notification ID is reused. */
class RelockStopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val id = intent.data?.lastPathSegment ?: return
        (context.applicationContext as? DepsHolder)?.deps?.proximity?.stopRelockWatch(id)
    }

    companion object {
        private const val ACTION = "io.github.zeekrmate.STOP_RELOCK"

        fun action(context: Context, id: String): NotificationCompat.Action {
            val intent = Intent(context, RelockStopReceiver::class.java)
                .setAction(ACTION)
                .setData(Uri.parse("zeekrmate://relock/$id"))
            val stop = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
            return NotificationCompat.Action.Builder(
                R.drawable.ic_zeekrmate_notification, context.getString(R.string.notification_stop_auto_lock), stop,
            ).setAuthenticationRequired(true).build()
        }
    }
}
