package app.hushh

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import app.hushh.store.AndroidKeystore

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val storage = Storage(AndroidKeystore(filesDir), "${filesDir.path}/store")
        setContent { App(storage) }
    }
}
