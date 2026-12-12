package app.neel

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import app.neel.store.AndroidKeystore
import kotlinx.coroutines.android.asCoroutineDispatcher

/** The core thread (#70), one per process: the Mesh, Identity, Messaging and the Bluetooth adapter run on it. */
private val coreThread by lazy { Handler(HandlerThread("core").apply { start() }.looper).asCoroutineDispatcher("core") }

class MainActivity : ComponentActivity() {
    private lateinit var notifications: AndroidNotifications

    @OptIn(ExperimentalComposeUiApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // Recents keeps no picture of a chat, which would outlive a Panic Wipe. Below Android 13 only
        // FLAG_SECURE does that, and it also blocks screenshots.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            setRecentsScreenshotEnabled(false)
        } else {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        // First launch asks for these. The adapter checks every second, so it starts once Bluetooth is granted.
        val permissions = AndroidPermissions(this)
        val storage = Storage(AndroidKeystore(filesDir), "${filesDir.path}/store")
        val context = applicationContext
        notifications = AndroidNotifications(context)
        tappedNotification(intent)
        setContent {
            // Every text field asks the keyboard not to learn what is typed (Compose has no option for it).
            InterceptPlatformTextInput({ request, next ->
                next.startInputMethod(object : PlatformTextInputMethodRequest {
                    override fun createInputConnection(outAttributes: EditorInfo) = request.createInputConnection(outAttributes).also {
                        outAttributes.imeOptions = outAttributes.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                    }
                })
            }) {
                App(coreThread, storage, scanQr = { modifier, onScanned -> CameraQrScanner(this, modifier, onScanned) }, notifications, permissions, AndroidBackgroundRelay(context), shareApp = { shareApp(this) }) { core, messaging ->
                    AndroidRadio(context, core, messaging).also { it.begin() }
                }
            }
        }
    }

    // A tap on the notification while the app is already open.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        tappedNotification(intent)
    }

    private fun tappedNotification(intent: Intent?) {
        if (intent?.getBooleanExtra(AndroidNotifications.FROM_NOTIFICATION, false) != true) return
        notifications.tapped.value = true
        // Not again if the activity is recreated, as on rotation.
        intent.removeExtra(AndroidNotifications.FROM_NOTIFICATION)
    }
}
