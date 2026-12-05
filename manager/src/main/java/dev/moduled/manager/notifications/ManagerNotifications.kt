package dev.moduled.manager.notifications

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dev.moduled.manager.R
import dev.moduled.manager.ui.MainActivity
import dev.moduled.manager.ui.UpdateActivity
import dev.moduled.manager.update.UpdateClient

object ManagerNotifications {
    const val PROGRESS = "patcher-progress"
    const val MODULES = "module-updates"
    const val MANAGER = "manager-updates"
    const val TIKTOK = "original-tiktok-updates"
    const val TASK_ID = 4100
    const val EXTRA_DESTINATION = "notificationDestination"

    @JvmStatic fun createChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannels(listOf(
            NotificationChannel(PROGRESS, context.getString(R.string.notifications_progress), NotificationManager.IMPORTANCE_LOW),
            NotificationChannel(MODULES, context.getString(R.string.notifications_modules), NotificationManager.IMPORTANCE_DEFAULT),
            NotificationChannel(MANAGER, context.getString(R.string.notifications_manager), NotificationManager.IMPORTANCE_DEFAULT),
            NotificationChannel(TIKTOK, context.getString(R.string.notifications_tiktok), NotificationManager.IMPORTANCE_DEFAULT),
        ))
    }

    fun enabled(context: Context, channel: String? = null): Boolean {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        return channel == null || context.getSystemService(NotificationManager::class.java)
            .getNotificationChannel(channel)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    fun destination(context: Context, destination: String): PendingIntent {
        val intent = if (destination == "manager") Intent(context, UpdateActivity::class.java)
        else Intent(context, MainActivity::class.java)
            .putExtra(EXTRA_DESTINATION, destination)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(context, destination.hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    fun progress(context: Context, title: String, stage: String, percent: Int?, cancel: PendingIntent? = null): Notification {
        val builder = base(context, PROGRESS, title, stage, "patcher")
            .setOngoing(true).setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setProgress(100, percent?.coerceIn(0, 100) ?: 0, percent == null)
        if (Build.VERSION.SDK_INT >= 31) builder.setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (cancel != null) builder.addAction(0, context.getString(R.string.action_cancel), cancel)
        return builder.build()
    }

    fun completed(context: Context, title: String, message: String) {
        post(context, null, TASK_ID, base(context, PROGRESS, title, message, "patcher").setAutoCancel(true).build())
    }

    fun managerUpdate(context: Context, release: UpdateClient.Release): Boolean = update(
        context, MANAGER, "manager", release.versionCode, context.getString(R.string.notification_manager_title),
        context.getString(R.string.notification_manager_body, release.versionName), "manager",
    )

    fun moduleUpdate(context: Context, id: String, name: String, version: String, code: Long): Boolean = update(
        context, MODULES, "module:$id", code, context.getString(R.string.notification_module_title),
        context.getString(R.string.notification_module_body, name, version), "catalog",
    )

    fun originalUpdate(context: Context, version: String, code: Long): Boolean = update(
        context, TIKTOK, "original", code, context.getString(R.string.notification_tiktok_title),
        context.getString(R.string.notification_tiktok_body, version), "patcher",
    )

    @Synchronized private fun update(context: Context, channel: String, key: String, version: Long,
                                     title: String, message: String, destination: String): Boolean {
        val preferences = context.getSharedPreferences("update-notifications", Context.MODE_PRIVATE)
        if (version <= preferences.getLong(key, 0) || !enabled(context, channel)) return false
        val sent = post(context, key, 4200, base(context, channel, title, message, destination).setAutoCancel(true).build())
        if (sent) preferences.edit().putLong(key, version).apply()
        return sent
    }

    private fun base(context: Context, channel: String, title: String, text: String, destination: String) =
        NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title).setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(destination(context, destination))

    private fun post(context: Context, tag: String?, id: Int, notification: Notification): Boolean {
        if (!enabled(context, notification.channelId)) return false
        return try {
            context.getSystemService(NotificationManager::class.java).notify(tag, id, notification)
            true
        } catch (_: SecurityException) { false }
    }
}
