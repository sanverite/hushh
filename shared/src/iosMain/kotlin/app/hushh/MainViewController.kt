package app.hushh

import androidx.compose.runtime.remember
import androidx.compose.ui.window.ComposeUIViewController
import app.hushh.mesh.RadioCommand
import app.hushh.store.IosKeychain
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSUserDomainMask
import platform.darwin.dispatch_async
import platform.darwin.dispatch_queue_create
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlin.coroutines.CoroutineContext

/** The core thread (#70), one per process: a serial queue where the Mesh, Identity, Messaging and CoreBluetooth run. */
private val coreQueue = dispatch_queue_create("app.hushh.core", null)

private object CoreThread : CoroutineDispatcher() {
    override fun dispatch(context: CoroutineContext, block: Runnable) = dispatch_async(coreQueue) { block.run() }
}

fun MainViewController() = ComposeUIViewController {
    // Application Support is kept across launches and removed on uninstall; the Keychain is not (FR-10).
    val support = NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, true).first() as String
    val notifications = remember { IosNotifications() }
    val permissions = remember { IosPermissions() }
    App(CoreThread, Storage(IosKeychain(), "$support/hushh/store"), scanQr = { modifier, onScanned -> IosQrScanner(modifier, onScanned) }, notifications, permissions) { core, messaging ->
        // An NSObject can't implement a Kotlin interface, so the adapter is wrapped.
        val radio = IosRadio(core, messaging, coreQueue).also { it.begin() }
        object : Radio {
            override fun handle(command: RadioCommand) = radio.handle(command)
            override fun close() = radio.close()
        }
    }
}
