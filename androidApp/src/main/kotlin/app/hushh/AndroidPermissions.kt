package app.hushh

import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.CompletableDeferred

/**
 * First launch's permissions on Android (#72): Bluetooth (with Location below Android 12),
 * Notifications (Android 13 and up), and running in the background, which is the battery
 * optimisation exemption that keeps the relay running with the screen off. A permission asked for
 * in this process and still not granted counts as denied. Create it in onCreate: the prompts are
 * registered there.
 */
class AndroidPermissions(private val activity: ComponentActivity) : Permissions {
    private val power = activity.getSystemService(PowerManager::class.java)
    private val requested = mutableSetOf<Permission>()
    private var answered: CompletableDeferred<Unit>? = null

    private val prompt = activity.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answered?.complete(Unit) }
    private val exemption = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { answered?.complete(Unit) }

    override val asked = listOf(Permission.Bluetooth, Permission.Notifications, Permission.Background)

    override suspend fun check() = asked.associateWith { permission ->
        when {
            granted(permission) -> Grant.Allowed
            permission in requested -> Grant.Denied
            else -> Grant.Pending
        }
    }

    @SuppressLint("BatteryLife") // hushh relays for others with the screen off (FR-13), the exemption's purpose
    override suspend fun request(permission: Permission) {
        requested += permission
        val done = CompletableDeferred<Unit>().also { answered = it }
        when (permission) {
            Permission.Bluetooth -> prompt.launch(AndroidRadio.PERMISSIONS)
            Permission.Notifications -> {
                if (AndroidNotifications.PERMISSIONS.isEmpty()) return
                prompt.launch(AndroidNotifications.PERMISSIONS)
            }
            Permission.Background -> exemption.launch(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${activity.packageName}")),
            )
        }
        done.await()
    }

    override fun openSettings() {
        activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${activity.packageName}")))
    }

    private fun granted(permission: Permission) = when (permission) {
        Permission.Bluetooth -> AndroidRadio.hasPermissions(activity)
        Permission.Notifications -> AndroidNotifications.PERMISSIONS.all { activity.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
        Permission.Background -> power.isIgnoringBatteryOptimizations(activity.packageName)
    }
}
