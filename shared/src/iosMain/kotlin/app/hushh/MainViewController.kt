package app.hushh

import androidx.compose.ui.window.ComposeUIViewController

fun MainViewController() = ComposeUIViewController {
    App(startRadio = { core, feed -> IosRadio(core, feed).also { it.begin() }::handle })
}
