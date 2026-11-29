package com.contadorpersonas

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import com.contadorpersonas.data.CountDb
import com.contadorpersonas.data.Stats

class App : Application() {
    lateinit var settings: AppSettings
        private set
    lateinit var db: CountDb
        private set
    lateinit var stats: Stats
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        settings = AppSettings(this)
        db = CountDb(this)
        stats = Stats(db, retentionDaysProvider = { settings.current.retentionDays })
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_RUN, "Contador en marcha", NotificationManager.IMPORTANCE_LOW)
            )
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ALERT, "Avisos del contador", NotificationManager.IMPORTANCE_HIGH)
            )
        }
    }

    companion object {
        const val CHANNEL_RUN = "contador_run"
        const val CHANNEL_ALERT = "contador_alert"
        lateinit var instance: App
            private set
    }
}
