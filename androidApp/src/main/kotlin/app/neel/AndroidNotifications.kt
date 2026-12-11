package app.neel

import kotlinx.coroutines.flow.MutableStateFlow
import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

/** The notification adapter for Android: one channel, one notification, replaced each time. */
class AndroidNotifications(private val context: Context) : Notifications {
    private val manager = context.getSystemService(NotificationManager::class.java)
    override val tapped = MutableStateFlow(false)

    init {
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.notification_channel), NotificationManager.IMPORTANCE_HIGH),
        )
    }

    override fun show(text: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val open = PendingIntent.getActivity(
            context, 0,
            // Only that it came from here: which chat stays in memory, never in the OS's copy.
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(FROM_NOTIFICATION, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_neel)
            .setColor(0xFF0B7A6B.toInt())
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(text)
            .setContentIntent(open)
            .setAutoCancel(true)
            // Nothing about the message on the lock screen either: there is nothing more to hide.
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .build()
        manager.notify(ID, notification)
    }

    override fun clear() = manager.cancelAll()

    companion object {
        /** Set on the intent a tap opens. */
        const val FROM_NOTIFICATION = "from_notification"
        private const val CHANNEL = "messages"
        private const val ID = 1

        /** Asked with the Bluetooth permissions; Android 13 needs it to show anything. */
        val PERMISSIONS: Array<String> =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) arrayOf(Manifest.permission.POST_NOTIFICATIONS) else emptyArray()
    }
}
