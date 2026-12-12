package app.neel

import android.app.Activity
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

/**
 * Sends the installed APK through the system share sheet (#121), so Neel spreads phone to phone.
 * The APK is copied into the cache first: other apps can't read it where it's installed. Only a
 * single-APK install works on the other phone, which is what Neel ships.
 */
internal fun shareApp(activity: Activity) {
    Thread {
        val copy = File(activity.cacheDir, "share/neel.apk")
        copy.parentFile!!.mkdirs()
        File(activity.applicationInfo.sourceDir).copyTo(copy, overwrite = true)
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.share", copy)
        val send = Intent(Intent.ACTION_SEND)
            .setType("application/vnd.android.package-archive")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        activity.runOnUiThread { activity.startActivity(Intent.createChooser(send, null)) }
    }.start()
}
