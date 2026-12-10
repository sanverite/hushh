package app.hushh

import androidx.compose.ui.window.ComposeUIViewController
import app.hushh.store.IosKeychain
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSUserDomainMask

fun MainViewController() = ComposeUIViewController {
    // Application Support is kept across launches and removed on uninstall; the Keychain is not (FR-10).
    val support = NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, true).first() as String
    App(Storage(IosKeychain(), "$support/hushh/store")) { core, feed -> IosRadio(core, feed).also { it.begin() }::handle }
}
