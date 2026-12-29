package com.afcam.viewer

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
        Prefs.applyTheme()
        NetPerf.init(this)
        com.afcam.viewer.ui.AppLock.install()
        CloudApi.initSdk(this)
        Connection.start(this)
        Presence.start(this)
        PcLink.start(this)
        Updater.init(this)
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(AlarmWorker.CHANNEL, "Events", NotificationManager.IMPORTANCE_HIGH)
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(Updater.CHANNEL, "App Updates", NotificationManager.IMPORTANCE_DEFAULT)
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
