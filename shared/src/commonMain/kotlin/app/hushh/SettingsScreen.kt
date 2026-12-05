package app.hushh

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import hushh.shared.generated.resources.Res
import hushh.shared.generated.resources.settings_nickname
import hushh.shared.generated.resources.settings_nickname_hint
import org.jetbrains.compose.resources.stringResource

/** A first Settings screen with only the Nickname; the full screen comes in #73. */
@Composable
fun SettingsScreen(nickname: String, onNicknameChange: (String) -> Unit) {
    var text by remember(nickname) { mutableStateOf(nickname) }
    val focus = LocalFocusManager.current
    fun save() {
        val trimmed = text.trim()
        if (trimmed.isNotEmpty() && trimmed != nickname) onNicknameChange(trimmed) else text = nickname
    }
    Column(Modifier.padding(16.dp)) {
        OutlinedTextField(
            value = text,
            onValueChange = { if (it.encodeToByteArray().size <= MAX_NICKNAME_BYTES) text = it },
            label = { Text(stringResource(Res.string.settings_nickname)) },
            supportingText = { Text(stringResource(Res.string.settings_nickname_hint)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
            modifier = Modifier.fillMaxWidth().onFocusChanged { if (!it.isFocused) save() },
        )
    }
}

/** An announce carries the Nickname in a one-byte-length TLV. */
private const val MAX_NICKNAME_BYTES = 255
