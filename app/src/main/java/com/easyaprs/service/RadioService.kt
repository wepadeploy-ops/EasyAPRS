package com.easyaprs.service

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.easyaprs.AppGraph
import com.easyaprs.CrashReporter
import com.easyaprs.MainActivity
import com.easyaprs.R
import com.easyaprs.data.RadioLink

/** Foreground service that keeps receiving, beaconing and messaging running with the screen off. */
class RadioService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        // The sound card needs the microphone; a KISS TNC is a connected (Bluetooth or network) device.
        val soundCard = AppGraph.settings.settings.value.radioLink == RadioLink.SOUND_CARD
        if (soundCard && !hasPermission(Manifest.permission.RECORD_AUDIO)) {
            stopSelf()
            return START_NOT_STICKY
        }
        createChannel()
        val baseType = if (soundCard) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        }
        val withLocation = if (hasPermission(Manifest.permission.ACCESS_FINE_LOCATION)) {
            baseType or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        } else {
            baseType
        }
        // Android may refuse a service type (e.g. location while in the background): fall back to the base type only.
        val started = tryStartForeground(withLocation) || (withLocation != baseType && tryStartForeground(baseType))
        if (!started) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "EasyAPRS:radio")
                .apply { acquire() }
        }
        try {
            AppGraph.radio.start()
        } catch (e: Exception) {
            CrashReporter.recordNonFatal("radio start", e)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun tryStartForeground(types: Int): Boolean = try {
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), types)
        true
    } catch (e: Exception) {
        CrashReporter.recordNonFatal("starting the radio service (types=$types)", e)
        false
    }

    override fun onDestroy() {
        AppGraph.radio.stop()
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        super.onDestroy()
    }

    private fun hasPermission(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Radio", NotificationManager.IMPORTANCE_LOW))
        }
    }

    private fun buildNotification() = NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_stat_radio)
        .setContentTitle("EasyAPRS is on the air")
        .setContentText("Receiving APRS packets")
        .setOngoing(true)
        .setContentIntent(
            PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE),
        )
        .addAction(
            0,
            "Stop",
            PendingIntent.getService(this, 1, Intent(this, RadioService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE),
        )
        .build()

    companion object {
        private const val CHANNEL_ID = "radio"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_STOP = "com.easyaprs.STOP"

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, RadioService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, RadioService::class.java))
        }
    }
}
