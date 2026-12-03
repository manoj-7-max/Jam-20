package com.jam20.eyes

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.net.toUri

internal class Reminders(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    fun persistent(): Notification {
        manager.createNotificationChannel(NotificationChannel("tracking", "Background tracking", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(
            context, 10, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(context, "tracking")
            .setSmallIcon(R.drawable.ic_jam)
            .setContentTitle("JAM 20 is tracking screen time")
            .setContentText("Tap to view your next eye break or stop tracking.")
            .setContentIntent(open)
            .setOngoing(true)
            .setSilent(true)
            .setShowWhen(false)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun alertChannel(options: Options): String {
        val id = "reminders_s${if (options.sound) 1 else 0}_v${if (options.vibration) 1 else 0}"
        val soundLabel = if (options.sound) "sound" else "silent"
        val vibrationLabel = if (options.vibration) "vibration" else "no vibration"
        val channel = NotificationChannel(id, "Eye break alerts · $soundLabel · $vibrationLabel", NotificationManager.IMPORTANCE_HIGH)
        channel.enableVibration(options.vibration)
        if (options.vibration) channel.vibrationPattern = longArrayOf(0, 250, 170, 250)
        val sound = if (options.sound) RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION) else null
        channel.setSound(sound, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
        manager.createNotificationChannel(channel)
        return id
    }

    private fun openBreak(id: String, request: Int, autoAttend: Boolean): PendingIntent {
        val intent = Intent(context, BreakActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .setData("jam20://break/$id/$request".toUri())
            .putExtra(BreakActivity.CYCLE_ID, id)
            .putExtra(BreakActivity.AUTO_ATTEND, autoAttend)
        return PendingIntent.getActivity(
            context, request, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun alert(options: Options, open: PendingIntent) =
        NotificationCompat.Builder(context, alertChannel(options))
            .setSmallIcon(R.drawable.ic_jam)
            .setContentIntent(open)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)

    fun alertsEnabled(options: Options): Boolean = manager.areNotificationsEnabled() &&
        manager.getNotificationChannel(alertChannel(options))?.importance != NotificationManager.IMPORTANCE_NONE

    fun warn(id: String, options: Options) {
        if (!alertsEnabled(options)) return
        val elapsed = options.work - options.notice
        val elapsedLabel = if (elapsed == 1) "minute" else "minutes"
        val noticeLabel = if (options.notice == 1) "minute" else "minutes"
        val message = "You have completed $elapsed $elapsedLabel of screen time. Your eye break starts in ${options.notice} $noticeLabel!"
        val open = openBreak(id, WARNING, true)
        manager.notify(WARNING, alert(options, open)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentTitle("JAM 20 – Eye Break Alert")
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .build())
    }

    fun breakReady(cycle: Cycle, options: Options) {
        manager.cancel(WARNING)
        if (!alertsEnabled(options)) return
        val open = openBreak(cycle.id, BREAK, false)
        val attend = openBreak(cycle.id, BREAK + 1, true)
        val builder = alert(options, open)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentTitle("JAM 20 – Time to rest your eyes")
            .setContentText("Look 20 feet away for ${cycle.restMs / SECOND} seconds.")
            .addAction(R.drawable.ic_jam, "Attend break", attend)
            .setTimeoutAfter((cycle.pendingUntil - SystemClock.elapsedRealtime()).coerceAtLeast(1))
        if (Build.VERSION.SDK_INT < 34 || manager.canUseFullScreenIntent()) {
            builder.setFullScreenIntent(attend, true)
        }
        manager.notify(BREAK, builder.build())
    }

    fun restoreBreak(cycle: Cycle, options: Options) {
        if (manager.activeNotifications.none { it.id == BREAK }) breakReady(cycle, options)
    }

    fun clearAlerts() {
        manager.cancel(WARNING)
        manager.cancel(BREAK)
    }

    companion object {
        const val SERVICE = 100
        const val WARNING = 101
        const val BREAK = 102
    }
}
