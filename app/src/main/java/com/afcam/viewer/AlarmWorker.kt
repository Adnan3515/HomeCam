package com.afcam.viewer

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.afcam.viewer.ui.AlarmsActivity

/** Checks the EZVIZ cloud for new motion / alarm events every 15 minutes and notifies. */
class AlarmWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    companion object { const val CHANNEL = "alarms" }

    override suspend fun doWork(): Result {
        if (!Prefs.alarmNotify || !Prefs.cloudConfigured) return Result.success()
        if (NetPerf.holdBackground) return Result.retry()          // later: a camera is being watched
        val list = runCatching { CloudApi.alarms(0, 20) }.getOrElse { return Result.retry() }
        val unseen = list.takeWhile { it.id != Prefs.lastAlarmSeen }.filter { !it.read }
        list.firstOrNull()?.let { Prefs.lastAlarmSeen = it.id }
        if (unseen.isEmpty()) return Result.success()
        if (ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED && android.os.Build.VERSION.SDK_INT >= 33
        ) return Result.success()

        val pi = PendingIntent.getActivity(
            applicationContext, 0, Intent(applicationContext, AlarmsActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val first = unseen.first()
        val n = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(R.drawable.ic_alarm)
            .setContentTitle(if (unseen.size == 1) "Motion Detected" else "${unseen.size} New Events")
            .setContentText("${first.name} · ${first.time}")
            .setAutoCancel(true)
            .setContentIntent(pi)
            // On the lock screen show only "New Event", not camera names / times.
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(
                NotificationCompat.Builder(applicationContext, CHANNEL)
                    .setSmallIcon(R.drawable.ic_alarm)
                    .setContentTitle("New Event").build()
            )
            .build()
        runCatching { NotificationManagerCompat.from(applicationContext).notify(1001, n) }
        return Result.success()
    }
}
