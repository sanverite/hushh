package app.neel

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.os.IBinder
import android.util.Log
import java.util.Locale

/**
 * Background relaying on Android (FR-13, #75): a foreground service of type connectedDevice, which
 * keeps the process, and so the core thread and its Bluetooth Links, running with the screen off.
 * Its ongoing notification says only that Neel is relaying, never anything about a message, and
 * has Stop, which turns the Settings toggle off.
 */
class RelayService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            onStop()
            stopSelf()
            return START_NOT_STICKY
        }
        // In the app's language (#74), which may differ from the phone's: the app sets it as the default locale.
        val strings = createConfigurationContext(Configuration(resources.configuration).apply { setLocale(Locale.getDefault()) })
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, strings.getString(R.string.relay_channel), NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 0, Intent(this, RelayService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_neel)
            .setColor(0xFF0B7A6B.toInt())
            .setContentTitle(strings.getString(R.string.relay_notification))
            .setContentIntent(open)
            .setOngoing(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(Notification.Action.Builder(null, strings.getString(R.string.relay_stop), stop).build())
            .build()
        try {
            startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } catch (e: RuntimeException) {
            // Without a Bluetooth permission Android refuses this type; first launch asks for it.
            Log.w("neel", "background relaying not started", e)
            stopSelf()
        }
        // Not restarted by Android after the process ends: the Core starts with the app.
        return START_NOT_STICKY
    }

    companion object {
        private const val CHANNEL = "relaying"
        private const val ID = 2
        private const val ACTION_STOP = "app.neel.STOP_RELAYING"

        /** What Stop in the notification does besides stopping: set by the App. */
        @Volatile
        var onStop: () -> Unit = {}
    }
}

/** Starts and stops [RelayService] for the App. */
class AndroidBackgroundRelay(private val context: Context) : BackgroundRelay {
    override fun start(onStop: () -> Unit) {
        if (!AndroidRadio.hasPermissions(context)) return
        RelayService.onStop = onStop
        context.startForegroundService(Intent(context, RelayService::class.java))
    }

    override fun stop() {
        context.stopService(Intent(context, RelayService::class.java))
    }
}
