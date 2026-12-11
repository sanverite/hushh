package app.neel

import kotlinx.coroutines.flow.MutableStateFlow
import platform.UserNotifications.UNMutableNotificationContent
import platform.UserNotifications.UNNotificationResponse
import platform.UserNotifications.UNUserNotificationCenterDelegateProtocol
import platform.darwin.NSObject
import platform.UserNotifications.UNNotificationRequest
import platform.UserNotifications.UNNotificationSound
import platform.UserNotifications.UNUserNotificationCenter

/**
 * The notification adapter for iOS: one notification, replaced each time by using the same identifier.
 * First launch asks for permission (IosPermissions).
 */
class IosNotifications : Notifications {
    private val center = UNUserNotificationCenter.currentNotificationCenter()
    override val tapped = MutableStateFlow(false)

    // Kept here: the center holds its delegate weakly. An NSObject can't implement Notifications.
    private val delegate = object : NSObject(), UNUserNotificationCenterDelegateProtocol {
        override fun userNotificationCenter(
            center: UNUserNotificationCenter,
            didReceiveNotificationResponse: UNNotificationResponse,
            withCompletionHandler: () -> Unit,
        ) {
            tapped.value = true
            withCompletionHandler()
        }
    }

    init {
        center.delegate = delegate
    }

    override fun show(text: String) {
        val content = UNMutableNotificationContent().apply {
            setTitle("Neel")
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
