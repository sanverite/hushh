package app.hushh

import androidx.compose.runtime.remember
import androidx.compose.ui.window.ComposeUIViewController
import app.hushh.mesh.RadioCommand
import app.hushh.store.IosKeychain
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSUserDomainMask

fun MainViewController() = ComposeUIViewController {
    // Application Support is kept across launches and removed on uninstall; the Keychain is not (FR-10).
    val support = NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, true).first() as String
    val notifications = remember { IosNotifications() }
    App(Storage(IosKeychain(), "$support/hushh/store"), scanQr = { modifier, onScanned -> IosQrScanner(modifier, onScanned) }, notifications) { core, messaging ->
        // An NSObject can't implement a Kotlin interface, so the adapter is wrapped.
        val radio = IosRadio(core, messaging).also { it.begin() }
        object : Radio {
            override fun handle(command: RadioCommand) = radio.handle(command)
            override fun close() = radio.close()
        }
    }
}
