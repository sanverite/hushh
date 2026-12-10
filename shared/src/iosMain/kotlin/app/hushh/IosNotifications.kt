package app.hushh

import platform.UserNotifications.UNMutableNotificationContent
import platform.UserNotifications.UNNotificationRequest
import platform.UserNotifications.UNNotificationSound
import platform.UserNotifications.UNUserNotificationCenter

/**
 * The notification adapter for iOS: one notification, replaced each time by using the same identifier.
 * First launch asks for permission (IosPermissions).
 */
class IosNotifications : Notifications {
    private val center = UNUserNotificationCenter.currentNotificationCenter()

    override fun show(text: String) {
        val content = UNMutableNotificationContent().apply {
            setTitle("hushh")
            setBody(text)
            setSound(UNNotificationSound.defaultSound)
        }
        center.addNotificationRequest(UNNotificationRequest.requestWithIdentifier(ID, content, null), null)
    }

    override fun clear() {
        center.removeAllDeliveredNotifications()
        center.removeAllPendingNotificationRequests()
    }

    private companion object {
        const val ID = "new-message"
    }
}
