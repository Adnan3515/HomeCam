package com.homecam.viewer

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        com.homecam.viewer.ui.AppLock.install()
        CloudApi.initSdk(this)
        Connection.start(this)
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(AlarmWorker.CHANNEL, "Camera alarms", NotificationManager.IMPORTANCE_HIGH)
            )
        }
        scheduleAlarmCheck()
    }

    fun scheduleAlarmCheck() {
        val wm = WorkManager.getInstance(this)
        if (Prefs.alarmNotify && Prefs.cloudConfigured) {
            wm.enqueueUniquePeriodicWork(
                "alarms", ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<AlarmWorker>(15, TimeUnit.MINUTES).build()
            )
        } else {
            wm.cancelUniqueWork("alarms")
        }
    }
}
