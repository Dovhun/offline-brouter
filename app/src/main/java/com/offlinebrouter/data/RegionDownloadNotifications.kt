package com.offlinebrouter.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.offlinebrouter.AppLocaleManager
import com.offlinebrouter.R

/** Notification channel and ongoing-progress notification builder for RegionDownloadService. */
internal object RegionDownloadNotifications {

    const val CHANNEL_ID = "offline_map_downloads"
    const val NOTIF_ID = 4102

    fun ensureChannel(context: Context, lctx: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val ch = NotificationChannel(
            CHANNEL_ID,
            lctx.getString(R.string.notif_channel_downloads_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = lctx.getString(R.string.notif_channel_downloads_desc)
            setSound(null, null)
            enableVibration(false)
        }
        nm.createNotificationChannel(ch)
    }

    fun build(
        context: Context,
        lctx: Context,
        cancelAction: String,
        title: String,
        detail: String,
        percent: Int?,
    ): Notification {
        val cancelPending = PendingIntent.getService(
            context,
            1,
            Intent(context, RegionDownloadService::class.java).setAction(cancelAction),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(detail.ifBlank { lctx.getString(R.string.dl_working) })
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setProgress(100, percent ?: 0, percent == null)
            .addAction(0, lctx.getString(R.string.cancel_button), cancelPending)
            .build()
    }

    fun notifyNow(context: Context, cancelAction: String, title: String, detail: String, percent: Int?) {
        val lctx = AppLocaleManager.localizedContext(context.applicationContext)
        (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .notify(NOTIF_ID, build(context, lctx, cancelAction, title, detail, percent))
    }
}
