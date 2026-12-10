package app.hushh

import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import app.hushh.store.AndroidKeystore
import kotlinx.coroutines.android.asCoroutineDispatcher

/** The core thread (#70), one per process: the Mesh, Identity, Messaging and the Bluetooth adapter run on it. */
private val coreThread by lazy { Handler(HandlerThread("core").apply { start() }.looper).asCoroutineDispatcher("core") }

class MainActivity : ComponentActivity() {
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
        // Until first launch asks properly (#72): ask once here. The adapter checks every second,
        // so it starts as soon as they are granted.
        val missing = (AndroidRadio.PERMISSIONS + AndroidNotifications.PERMISSIONS).filter {
            checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {}.launch(missing.toTypedArray())
        }
        val storage = Storage(AndroidKeystore(filesDir), "${filesDir.path}/store")
        val context = applicationContext
        val notifications = AndroidNotifications(context)
        setContent {
            // Every text field asks the keyboard not to learn what is typed (Compose has no option for it).
            InterceptPlatformTextInput({ request, next ->
                next.startInputMethod(object : PlatformTextInputMethodRequest {
                    override fun createInputConnection(outAttributes: EditorInfo) = request.createInputConnection(outAttributes).also {
                        outAttributes.imeOptions = outAttributes.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                    }
                })
            }) {
                App(coreThread, storage, scanQr = { modifier, onScanned -> CameraQrScanner(this, modifier, onScanned) }, notifications) { core, messaging ->
                    AndroidRadio(context, core, messaging).also { it.begin() }
                }
            }
        }
    }
}
