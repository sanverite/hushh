package app.neel

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.neel.messaging.Appearance
import app.neel.messaging.AutoDelete
import app.neel.messaging.Language
import neel.shared.generated.resources.Res
import neel.shared.generated.resources.appearance_dark
import neel.shared.generated.resources.appearance_light
import neel.shared.generated.resources.appearance_system
import neel.shared.generated.resources.auto_delete_day
import neel.shared.generated.resources.auto_delete_hour
import neel.shared.generated.resources.auto_delete_week
import neel.shared.generated.resources.ic_bluetooth
import neel.shared.generated.resources.ic_globe
import neel.shared.generated.resources.ic_info
import neel.shared.generated.resources.ic_share
import neel.shared.generated.resources.ic_pencil
import neel.shared.generated.resources.ic_settings
import neel.shared.generated.resources.ic_qr
import neel.shared.generated.resources.ic_timer
import neel.shared.generated.resources.ic_wipe
import neel.shared.generated.resources.language_english
import neel.shared.generated.resources.language_hindi
import neel.shared.generated.resources.language_system
import neel.shared.generated.resources.panic_confirm_body
import neel.shared.generated.resources.panic_confirm_cancel
import neel.shared.generated.resources.panic_confirm_erase
import neel.shared.generated.resources.panic_confirm_title
import neel.shared.generated.resources.settings_appearance
import neel.shared.generated.resources.settings_auto_delete
import neel.shared.generated.resources.settings_background
import neel.shared.generated.resources.settings_background_body
import neel.shared.generated.resources.settings_language
import neel.shared.generated.resources.settings_nickname
import neel.shared.generated.resources.settings_nickname_hint
import neel.shared.generated.resources.settings_open_source
import neel.shared.generated.resources.settings_open_source_body
import neel.shared.generated.resources.settings_panic_wipe
import neel.shared.generated.resources.settings_panic_wipe_body
import neel.shared.generated.resources.settings_panic_wipe_tip
import neel.shared.generated.resources.settings_save
import neel.shared.generated.resources.settings_section_about
import neel.shared.generated.resources.settings_share
import neel.shared.generated.resources.settings_share_body
import neel.shared.generated.resources.settings_share_button
import neel.shared.generated.resources.settings_share_note
import neel.shared.generated.resources.settings_section_app
import neel.shared.generated.resources.settings_section_you
import neel.shared.generated.resources.settings_verify
import neel.shared.generated.resources.settings_verify_body
import org.jetbrains.compose.resources.DrawableResource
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
    // Android only: sends the installed app (#121). iOS can't share an app, so it's null there.
    onShareApp: (() -> Unit)?,
    onNicknameChange: (String) -> Unit,
) {
    var confirming by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    var theming by remember { mutableStateOf(false) }
    var crediting by remember { mutableStateOf(false) }
    var sharing by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        SectionHeader(stringResource(Res.string.settings_section_you), first = true)
        SettingRow(Res.drawable.ic_pencil, colors.primary, stringResource(Res.string.settings_nickname), nickname, last = false) { editing = true }
        // iOS shows only the title here: the line under it is Android's.
        SettingRow(Res.drawable.ic_qr, colors.primary, stringResource(Res.string.settings_verify), if (isIos) null else stringResource(Res.string.settings_verify_body), first = false, onClick = onVerify)
        SectionHeader(stringResource(Res.string.settings_section_app))
        SettingRow(Res.drawable.ic_settings, Color(0xFF8E8E93), stringResource(Res.string.settings_appearance), stringResource(appearance.label), last = false) { theming = true }
        SettingRow(Res.drawable.ic_globe, Color(0xFF0A84FF), stringResource(Res.string.settings_language), stringResource(language.label), first = false, last = false) { choosing = true }
        SettingRow(Res.drawable.ic_timer, Color(0xFFFF9F0A), stringResource(Res.string.settings_auto_delete), stringResource(autoDelete.label), first = false, last = backgroundRelay == null) { picking = true }
        if (backgroundRelay != null) {
            ListRow(
                stringResource(Res.string.settings_background),
                subtitle = stringResource(Res.string.settings_background_body),
                first = false,
                onClick = { onBackgroundRelay(!backgroundRelay) },
                lead = { LeadIcon(Res.drawable.ic_bluetooth) },
            ) { Toggle(backgroundRelay, onBackgroundRelay) }
        }
        SectionHeader(stringResource(Res.string.settings_section_about))
        if (onShareApp != null) SettingRow(Res.drawable.ic_share, colors.primary, stringResource(Res.string.settings_share), stringResource(Res.string.settings_share_body), last = false) { sharing = true }
        SettingRow(Res.drawable.ic_info, Color(0xFF8E8E93), stringResource(Res.string.settings_open_source), null, first = onShareApp == null) { crediting = true }
        Spacer(Modifier.height(if (isIos) 34.dp else 24.dp))
        ListRow(
            stringResource(Res.string.settings_panic_wipe),
            titleColor = Danger,
            centered = isIos,
            onClick = { confirming = true },
            lead = if (isIos) null else ({ LeadIcon(Res.drawable.ic_wipe, Danger) }),
        )
        ListFooter(stringResource(Res.string.settings_panic_wipe_body) + "\n\n" + stringResource(Res.string.settings_panic_wipe_tip))
    }
    if (crediting) OpenSourceSheet { crediting = false }
    if (sharing && onShareApp != null) ShareSheet({ sharing = false }) {
        sharing = false
        onShareApp()
    }
    if (editing) NicknameSheet(nickname, { editing = false }) {
        editing = false
        onNicknameChange(it)
    }
    if (theming) {
        PickerSheet(Res.string.settings_appearance, Appearance.entries, appearance, { stringResource(it.label) }, { theming = false }, onAppearance)
    }
    if (choosing) {
        PickerSheet(Res.string.settings_language, Language.entries, language, { stringResource(it.label) }, { choosing = false }, onLanguage)
    }
    if (picking) {
        PickerSheet(Res.string.settings_auto_delete, AutoDelete.entries, autoDelete, { stringResource(it.label) }, { picking = false }, onAutoDelete)
    }
    if (confirming) {
        PanicConfirm({ confirming = false }) {
            confirming = false
            onPanicWipe()
        }
    }
}

/** A sheet with one choice to make, as Appearance. Choosing closes it. */
@Composable
private fun <T> PickerSheet(title: StringResource, options: List<T>, selected: T, label: @Composable (T) -> String, onDismiss: () -> Unit, onPick: (T) -> Unit) {
    Sheet(onDismiss) {
        Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.size(16.dp))
        SegmentedPicker(options, selected, label) {
            onDismiss()
            onPick(it)
        }
    }
}

/**
 * Asks before Panic Wipe. iOS: an action sheet at the bottom, the red action over Cancel; Android: a
 * dialog with Cancel and the red action.
 */
@Composable
private fun PanicConfirm(onCancel: () -> Unit, onErase: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    if (!isIos) {
        AlertDialog(
            onDismissRequest = onCancel,
            icon = { NeelIcon(Res.drawable.ic_wipe, Danger) },
            title = { Text(stringResource(Res.string.panic_confirm_title), style = MaterialTheme.typography.headlineSmall) },
            text = { Text(stringResource(Res.string.panic_confirm_body), style = MaterialTheme.typography.bodyMedium) },
            containerColor = colors.surfaceContainerHigh,
            confirmButton = { TextButton(onErase) { Text(stringResource(Res.string.panic_confirm_erase), color = Danger) } },
            dismissButton = { TextButton(onCancel) { Text(stringResource(Res.string.panic_confirm_cancel), color = colors.primary) } },
        )
        return
    }
    Dialog(onCancel, DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().clickable(onClick = onCancel).navigationBarsPadding().padding(8.dp), verticalArrangement = Arrangement.Bottom) {
            val card = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(colors.surfaceContainerHigh)
            Column(card) {
                Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(Res.string.panic_confirm_title), style = MaterialTheme.typography.titleSmall, color = colors.onSurfaceVariant)
                    Spacer(Modifier.height(4.dp))
                    Text(stringResource(Res.string.panic_confirm_body), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
                }
                HorizontalDivider(thickness = 0.5.dp, color = colors.outlineVariant)
                SheetButton(stringResource(Res.string.panic_confirm_erase), Danger, FontWeight.Normal, onErase)
            }
            Spacer(Modifier.height(8.dp))
            Box(card) { SheetButton(stringResource(Res.string.panic_confirm_cancel), colors.primary, FontWeight.SemiBold, onCancel) }
        }
    }
}

@Composable
private fun SheetButton(text: String, color: Color, weight: FontWeight, onClick: () -> Unit) {
    Box(Modifier.fillMaxWidth().height(57.dp).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 20.sp), fontWeight = weight, color = color)
    }
}

/**
 * A Settings row. iOS: a coloured [tile] icon, the title and the [value] at the end with a chevron;
 * Android: a plain icon and the value under the title.
 */
@Composable
private fun SettingRow(icon: DrawableResource, tile: Color, title: String, value: String?, first: Boolean = true, last: Boolean = true, onClick: () -> Unit) {
    ListRow(
        title,
        subtitle = if (isIos) null else value,
        first = first,
        last = last,
        onClick = onClick,
        lead = { LeadIcon(icon, if (isIos) tile else null) },
    ) {
        if (isIos) {
            if (value != null) Text(value, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            Chevron()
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
        Text(stringResource(Res.string.settings_nickname), style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.size(12.dp))
        TextRow(text, { if (fitsNickname(it)) text = it }, stringResource(Res.string.settings_nickname), ::save, Modifier, MaterialTheme.colorScheme.surfaceContainerHigh)
        Text(
            stringResource(Res.string.settings_nickname_hint),
            Modifier.padding(top = 8.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.size(16.dp))
        PrimaryButton(stringResource(Res.string.settings_save), ::save)
    }
}

/** How the other person installs Neel, then Share, which opens the system share sheet (#121). */
@Composable
private fun ShareSheet(onDismiss: () -> Unit, onShare: () -> Unit) {
    Sheet(onDismiss) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(56.dp).background(MaterialTheme.colorScheme.secondaryContainer, CircleShape), contentAlignment = Alignment.Center) {
                NeelIcon(Res.drawable.ic_share, MaterialTheme.colorScheme.primary, 30.dp)
            }
            Text(stringResource(Res.string.settings_share), Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleLarge)
            Text(
                stringResource(Res.string.settings_share_note),
                Modifier.padding(top = 8.dp, bottom = 24.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        PrimaryButton(stringResource(Res.string.settings_share_button), onShare)
    }
}

/** The projects Neel is built on, each with its licence, then each licence's full text (#122). */
@Composable
private fun OpenSourceSheet(onDismiss: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val byFile = openSource.groupBy { it.licenceFile }
    val texts by produceState(emptyMap<String, String>()) { value = byFile.keys.associateWith { Res.readBytes(it).decodeToString() } }
    Sheet(onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(stringResource(Res.string.settings_open_source), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(Res.string.settings_open_source_body), Modifier.padding(top = 4.dp, bottom = 8.dp), style = MaterialTheme.typography.bodySmall, color = muted)
            for (project in openSource) {
                Text(project.name, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyLarge)
                Text("${project.licence} · ${project.url}", style = MaterialTheme.typography.bodySmall, color = muted)
            }
            for ((file, projects) in byFile) {
                HorizontalDivider(Modifier.padding(vertical = 16.dp))
                Text(projects.joinToString { it.name }, style = MaterialTheme.typography.titleSmall)
                Text(texts[file].orEmpty(), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = muted)
            }
        }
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
