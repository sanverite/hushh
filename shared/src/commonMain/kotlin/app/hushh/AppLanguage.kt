package app.hushh

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidedValue

/**
 * Makes the platform's locale [code] ("en", "hi"), or the phone's own when null, for the strings
 * Compose resources picks. One adapter per platform (#74).
 */
@Composable
internal expect fun appLanguage(code: String?): ProvidedValue<*>
