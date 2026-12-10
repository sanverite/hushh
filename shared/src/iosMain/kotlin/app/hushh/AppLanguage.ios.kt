package app.hushh

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidedValue
import androidx.compose.runtime.staticCompositionLocalOf
import platform.Foundation.NSLocale
import platform.Foundation.NSUserDefaults
import platform.Foundation.preferredLanguages

private const val APPLE_LANGUAGES = "AppleLanguages"

private val Chosen = staticCompositionLocalOf<String?> { null }

/**
 * Sets AppleLanguages for this app, which Compose resources reads its language from; System removes
 * it again, so the phone's languages apply and no preference stays behind.
 */
@Composable
internal actual fun appLanguage(code: String?): ProvidedValue<*> {
    val defaults = NSUserDefaults.standardUserDefaults
    if (code == null) defaults.removeObjectForKey(APPLE_LANGUAGES) else defaults.setObject(listOf(code), APPLE_LANGUAGES)
    return Chosen provides (code ?: NSLocale.preferredLanguages.firstOrNull() as String?)
}
