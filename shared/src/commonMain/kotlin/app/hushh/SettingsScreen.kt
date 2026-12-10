package app.hushh

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.hushh.messaging.Appearance
import app.hushh.messaging.AutoDelete
import app.hushh.messaging.Language
import hushh.shared.generated.resources.Res
import hushh.shared.generated.resources.appearance_dark
import hushh.shared.generated.resources.appearance_light
import hushh.shared.generated.resources.appearance_system
import hushh.shared.generated.resources.auto_delete_day
import hushh.shared.generated.resources.auto_delete_hour
import hushh.shared.generated.resources.auto_delete_week
import hushh.shared.generated.resources.language_english
import hushh.shared.generated.resources.language_hindi
import hushh.shared.generated.resources.language_system
import hushh.shared.generated.resources.settings_language
import hushh.shared.generated.resources.panic_confirm_body
import hushh.shared.generated.resources.panic_confirm_cancel
import hushh.shared.generated.resources.panic_confirm_erase
import hushh.shared.generated.resources.panic_confirm_title
import hushh.shared.generated.resources.settings_appearance
import hushh.shared.generated.resources.settings_auto_delete
import hushh.shared.generated.resources.settings_background
import hushh.shared.generated.resources.settings_background_body
import hushh.shared.generated.resources.settings_nickname
import hushh.shared.generated.resources.settings_nickname_body
import hushh.shared.generated.resources.settings_nickname_hint
import hushh.shared.generated.resources.settings_panic_wipe
import hushh.shared.generated.resources.settings_panic_wipe_body
import hushh.shared.generated.resources.settings_panic_wipe_tip
import hushh.shared.generated.resources.settings_save
import hushh.shared.generated.resources.settings_section_app
import hushh.shared.generated.resources.settings_section_you
import hushh.shared.generated.resources.settings_verify
import hushh.shared.generated.resources.settings_verify_body
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/**
 * Settings (design screen 5): You (Nickname, Verify a person), App (Appearance, Language, auto-delete
 * and, on Android, background relaying), then Panic Wipe with its tip.
 */
@Composable
fun SettingsScreen(
    nickname: String,
    appearance: Appearance,
    onAppearance: (Appearance) -> Unit,
    language: Language,
    onLanguage: (Language) -> Unit,
    autoDelete: AutoDelete,
    onAutoDelete: (AutoDelete) -> Unit,
    backgroundRelay: Boolean?,
    onBackgroundRelay: (Boolean) -> Unit,
    onVerify: () -> Unit,
    onPanicWipe: () -> Unit,
    onNicknameChange: (String) -> Unit,
) {
    var confirming by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    var theming by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        SectionTitle(Res.string.settings_section_you)
        SettingRow(
            { Icon(Icons.Outlined.Edit, contentDescription = null) },
            stringResource(Res.string.settings_nickname), stringResource(Res.string.settings_nickname_body), value = nickname,
        ) { editing = true }
        SettingRow(
            { Shield(22.dp, MaterialTheme.colorScheme.onSurfaceVariant) },
            stringResource(Res.string.settings_verify), stringResource(Res.string.settings_verify_body), onClick = onVerify,
        )
        SectionTitle(Res.string.settings_section_app)
        SettingRow(
            { Icon(Icons.Outlined.Settings, contentDescription = null) },
            stringResource(Res.string.settings_appearance), value = stringResource(appearance.label),
        ) { theming = true }
        SettingRow(
            // Devanagari's first letter, standing for the language.
            { Text("अ", style = MaterialTheme.typography.titleMedium) },
            stringResource(Res.string.settings_language), value = stringResource(language.label),
        ) { choosing = true }
        SettingRow(
            { Icon(Icons.Outlined.DateRange, contentDescription = null) },
            stringResource(Res.string.settings_auto_delete), value = stringResource(autoDelete.label),
        ) { picking = true }
        if (backgroundRelay != null) {
            SettingRow(
                { Icon(Icons.Outlined.Refresh, contentDescription = null) },
                stringResource(Res.string.settings_background), stringResource(Res.string.settings_background_body),
                trailing = { Toggle(backgroundRelay, onBackgroundRelay) },
            ) { onBackgroundRelay(!backgroundRelay) }
        }
        HorizontalDivider(Modifier.padding(top = 12.dp))
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            DangerButton(stringResource(Res.string.settings_panic_wipe), { confirming = true })
            Text(stringResource(Res.string.settings_panic_wipe_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(stringResource(Res.string.settings_panic_wipe_tip), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (editing) NicknameSheet(nickname, { editing = false }) {
        editing = false
        onNicknameChange(it)
    }
    if (theming) {
        Sheet(onDismiss = { theming = false }) {
            Text(stringResource(Res.string.settings_appearance), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.size(16.dp))
            SegmentedPicker(Appearance.entries, appearance, { stringResource(it.label) }) {
                theming = false
                onAppearance(it)
            }
        }
    }
    if (choosing) {
        Sheet(onDismiss = { choosing = false }) {
            Text(stringResource(Res.string.settings_language), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.size(16.dp))
            SegmentedPicker(Language.entries, language, { stringResource(it.label) }) {
                choosing = false
                onLanguage(it)
            }
        }
    }
    if (picking) {
        Sheet(onDismiss = { picking = false }) {
            Text(stringResource(Res.string.settings_auto_delete), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.size(16.dp))
            SegmentedPicker(AutoDelete.entries, autoDelete, { stringResource(it.label) }) {
                picking = false
                onAutoDelete(it)
            }
        }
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

@Composable
private fun SectionTitle(title: StringResource) {
    Text(
        stringResource(title).uppercase(),
        Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** A Settings row: icon, title and an optional line under it, then a [value] and a chevron, or [trailing]. */
@Composable
internal fun SettingRow(
    icon: @Composable () -> Unit,
    title: String,
    body: String? = null,
    value: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant) { icon() }
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (body != null) Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (trailing != null) {
            trailing()
        } else {
            if (value != null) {
                Text(value, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Edits the Nickname in a sheet; Save keeps it, at most 255 bytes. */
@Composable
private fun NicknameSheet(nickname: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by remember { mutableStateOf(nickname) }
    fun save() {
        newNickname(text, nickname)?.let(onSave) ?: onDismiss()
    }
    Sheet(onDismiss) {
        OutlinedTextField(
            value = text,
            onValueChange = { if (fitsNickname(it)) text = it },
            label = { Text(stringResource(Res.string.settings_nickname)) },
            supportingText = { Text(stringResource(Res.string.settings_nickname_hint)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { save() }),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.size(16.dp))
        PrimaryButton(stringResource(Res.string.settings_save), ::save)
    }
}

/** An announce carries the Nickname in a one-byte-length TLV. */
private const val MAX_NICKNAME_BYTES = 255

/** Whether [text] fits as a Nickname. */
internal fun fitsNickname(text: String) = text.encodeToByteArray().size <= MAX_NICKNAME_BYTES

/** The Nickname to save from what was typed, trimmed; null to keep [current], as for an empty one. */
internal fun newNickname(text: String, current: String) = text.trim().takeIf { it.isNotEmpty() && it != current }

/** System, Light or Dark. */
internal val Appearance.label
    get() = when (this) {
        Appearance.System -> Res.string.appearance_system
        Appearance.Light -> Res.string.appearance_light
        Appearance.Dark -> Res.string.appearance_dark
    }

/** System, English or हिन्दी: each language in its own script. */
internal val Language.label
    get() = when (this) {
        Language.System -> Res.string.language_system
        Language.English -> Res.string.language_english
        Language.Hindi -> Res.string.language_hindi
    }

/** "1 h", "24 h" or "7 days". */
internal val AutoDelete.label
    get() = when (this) {
        AutoDelete.Hour -> Res.string.auto_delete_hour
        AutoDelete.Day -> Res.string.auto_delete_day
        AutoDelete.Week -> Res.string.auto_delete_week
    }
