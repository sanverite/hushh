package app.hushh

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import app.hushh.store.AndroidKeystore

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // Until first launch asks properly (#72): ask once here. The adapter checks every second,
        // so it starts as soon as they are granted.
        if (!AndroidRadio.hasPermissions(this)) {
            registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {}.launch(AndroidRadio.PERMISSIONS)
        }
        val storage = Storage(AndroidKeystore(filesDir), "${filesDir.path}/store")
        val context = applicationContext
        setContent {
            App(storage) { core, feed -> AndroidRadio(context, core, feed).also { it.begin() }::handle }
        }
    }
}
