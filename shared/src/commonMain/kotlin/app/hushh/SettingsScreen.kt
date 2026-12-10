package app.hushh

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.RadioButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.hushh.messaging.AutoDelete
import hushh.shared.generated.resources.Res
import hushh.shared.generated.resources.auto_delete_day
import hushh.shared.generated.resources.auto_delete_hour
import hushh.shared.generated.resources.auto_delete_week
import hushh.shared.generated.resources.panic_confirm_body
import hushh.shared.generated.resources.panic_confirm_cancel
import hushh.shared.generated.resources.panic_confirm_erase
import hushh.shared.generated.resources.panic_confirm_title
import hushh.shared.generated.resources.settings_panic_wipe
import hushh.shared.generated.resources.settings_panic_wipe_body
import hushh.shared.generated.resources.settings_panic_wipe_tip
import hushh.shared.generated.resources.settings_auto_delete
import hushh.shared.generated.resources.settings_nickname
import hushh.shared.generated.resources.settings_nickname_hint
import hushh.shared.generated.resources.settings_verify
import hushh.shared.generated.resources.settings_verify_body
import org.jetbrains.compose.resources.stringResource

/** A first Settings screen with the Nickname, auto-delete and Panic Wipe; the full screen comes in #73. */
@Composable
fun SettingsScreen(
    nickname: String,
    autoDelete: AutoDelete,
    onAutoDelete: (AutoDelete) -> Unit,
    onVerify: () -> Unit,
    onPanicWipe: () -> Unit,
    onNicknameChange: (String) -> Unit,
) {
    var text by remember(nickname) { mutableStateOf(nickname) }
    var confirming by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    fun save() {
        val trimmed = text.trim()
        if (trimmed.isNotEmpty() && trimmed != nickname) onNicknameChange(trimmed) else text = nickname
    }
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        OutlinedTextField(
            value = text,
            onValueChange = { if (it.encodeToByteArray().size <= MAX_NICKNAME_BYTES) text = it },
            label = { Text(stringResource(Res.string.settings_nickname)) },
            supportingText = { Text(stringResource(Res.string.settings_nickname_hint)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
            modifier = Modifier.fillMaxWidth().onFocusChanged { if (!it.isFocused) save() },
        )
        Spacer(Modifier.size(8.dp))
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onVerify).padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(Res.string.settings_verify), style = MaterialTheme.typography.bodyLarge)
                Text(stringResource(Res.string.settings_verify_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { picking = true }.padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(Res.string.settings_auto_delete), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Text(stringResource(autoDelete.label), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.weight(1f))
        Button(
            onClick = { confirming = true },
            modifier = Modifier.fillMaxWidth().height(56.dp),
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Danger.copy(alpha = 0.16f), contentColor = Danger),
        ) {
            Text(stringResource(Res.string.settings_panic_wipe), fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.size(8.dp))
        Text(stringResource(Res.string.settings_panic_wipe_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.size(8.dp))
        Text(stringResource(Res.string.settings_panic_wipe_tip), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (picking) {
        AlertDialog(
            onDismissRequest = { picking = false },
            title = { Text(stringResource(Res.string.settings_auto_delete)) },
            text = {
                Column {
                    for (period in AutoDelete.entries) {
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                picking = false
                                onAutoDelete(period)
                            }.padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = period == autoDelete, onClick = null)
                            Spacer(Modifier.size(12.dp))
                            Text(stringResource(period.label), style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            },
            confirmButton = {},
        )
    }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            icon = { Icon(Icons.Outlined.Delete, contentDescription = null, tint = Danger) },
            title = { Text(stringResource(Res.string.panic_confirm_title)) },
            text = { Text(stringResource(Res.string.panic_confirm_body)) },
            confirmButton = {
                Button(
                    onClick = {
                        confirming = false
                        onPanicWipe()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Danger, contentColor = Color.White),
                ) { Text(stringResource(Res.string.panic_confirm_erase)) }
            },
            dismissButton = {
                OutlinedButton(onClick = { confirming = false }) { Text(stringResource(Res.string.panic_confirm_cancel)) }
            },
        )
    }
}

/** An announce carries the Nickname in a one-byte-length TLV. */
internal const val MAX_NICKNAME_BYTES = 255

/** "1 h", "24 h" or "7 days". */
internal val AutoDelete.label
    get() = when (this) {
        AutoDelete.Hour -> Res.string.auto_delete_hour
        AutoDelete.Day -> Res.string.auto_delete_day
        AutoDelete.Week -> Res.string.auto_delete_week
    }
