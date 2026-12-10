package app.hushh

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.CoreBluetooth.CBCentralManager
import platform.CoreBluetooth.CBCentralManagerDelegateProtocol
import platform.CoreBluetooth.CBCentralManagerOptionShowPowerAlertKey
import platform.CoreBluetooth.CBManager
import platform.CoreBluetooth.CBManagerAuthorizationAllowedAlways
import platform.CoreBluetooth.CBManagerAuthorizationNotDetermined
import platform.Foundation.NSURL
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationOpenSettingsURLString
import platform.UserNotifications.UNAuthorizationOptionAlert
import platform.UserNotifications.UNAuthorizationOptionSound
import platform.UserNotifications.UNAuthorizationStatusAuthorized
import platform.UserNotifications.UNAuthorizationStatusNotDetermined
import platform.UserNotifications.UNUserNotificationCenter
import platform.darwin.NSObject
import kotlin.coroutines.resume

/**
 * First launch's permissions on iOS (#72): Bluetooth and Notifications; iOS has no background
 * toggle. Asking for Bluetooth makes a short-lived CBCentralManager, which shows the system prompt.
 */
@OptIn(ExperimentalForeignApi::class)
class IosPermissions : Permissions {
    private val center = UNUserNotificationCenter.currentNotificationCenter()

    /** Held while the Bluetooth prompt is up: iOS answers through its delegate. */
    private var asking: CBCentralManager? = null

    override val asked = listOf(Permission.Bluetooth, Permission.Notifications)

    override suspend fun check(): Map<Permission, Grant> {
        val bluetooth = when (CBManager.authorization) {
            CBManagerAuthorizationAllowedAlways -> Grant.Allowed
            CBManagerAuthorizationNotDetermined -> Grant.Pending
            else -> Grant.Denied
        }
        val status = suspendCancellableCoroutine { done ->
            center.getNotificationSettingsWithCompletionHandler { settings -> done.resume(settings?.authorizationStatus) }
        }
        val notifications = when (status) {
            UNAuthorizationStatusAuthorized -> Grant.Allowed
            UNAuthorizationStatusNotDetermined -> Grant.Pending
            else -> Grant.Denied
        }
        return mapOf(Permission.Bluetooth to bluetooth, Permission.Notifications to notifications)
    }

    override suspend fun request(permission: Permission) {
        when (permission) {
            Permission.Bluetooth -> {
                val answered = CompletableDeferred<Unit>()
                val delegate = object : NSObject(), CBCentralManagerDelegateProtocol {
                    override fun centralManagerDidUpdateState(central: CBCentralManager) {
                        if (CBManager.authorization != CBManagerAuthorizationNotDetermined) answered.complete(Unit)
                    }
                }
                asking = CBCentralManager(delegate, null, mapOf<Any?, Any>(CBCentralManagerOptionShowPowerAlertKey to false))
                answered.await()
                asking = null
            }
            Permission.Notifications -> suspendCancellableCoroutine { done ->
                center.requestAuthorizationWithOptions(UNAuthorizationOptionAlert or UNAuthorizationOptionSound) { _, _ -> done.resume(Unit) }
            }
            Permission.Background -> {}
        }
    }

    override fun openSettings() {
        NSURL.URLWithString(UIApplicationOpenSettingsURLString)?.let {
            UIApplication.sharedApplication.openURL(it, emptyMap<Any?, Any>(), null)
        }
    }
}
