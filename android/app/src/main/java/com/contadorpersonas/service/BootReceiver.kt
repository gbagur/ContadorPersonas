package com.contadorpersonas.service

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.contadorpersonas.App
import com.contadorpersonas.R
import com.contadorpersonas.ui.MainActivity

/**
 * Tras reiniciar el equipo, si el contador estaba en marcha se intenta reanudar.
 * Android no deja abrir la cámara desde segundo plano, así que se abre la actividad
 * (requiere el permiso "mostrar sobre otras apps"); si no se puede, se avisa con una notificación.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != "android.intent.action.QUICKBOOT_POWERON") return
        val app = context.applicationContext as App
        if (!app.settings.current.wasRunning) return
        app.db.logEvent("REINICIO_EQUIPO")
        val canOverlay = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)
        if (canOverlay) {
            try {
                context.startActivity(
                    Intent(context, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        .putExtra(MainActivity.EXTRA_AUTOSTART, true)
                )
                return
            } catch (_: Exception) {}
        }
        ResumeNotifier.notifyNeedsResume(context)
    }
}

object ResumeNotifier {
    @SuppressLint("MissingPermission")
    fun notifyNeedsResume(context: Context) {
        val pi = PendingIntent.getActivity(
            context, 10,
            Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_AUTOSTART, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = NotificationCompat.Builder(context, App.CHANNEL_ALERT)
            .setSmallIcon(R.drawable.ic_stat_counter)
            .setContentTitle("El contador se detuvo")
            .setContentText("Tocá para reanudar el conteo")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        try { NotificationManagerCompat.from(context).notify(2, n) } catch (_: Exception) {}
    }
}
