package app.hushh

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import hushh.shared.generated.resources.Res
import hushh.shared.generated.resources.app_name
import hushh.shared.generated.resources.first_allow
import hushh.shared.generated.resources.first_allow_title
import hushh.shared.generated.resources.first_allowed
import hushh.shared.generated.resources.first_fix
import hushh.shared.generated.resources.first_nickname
import hushh.shared.generated.resources.first_start
import hushh.shared.generated.resources.first_welcome
import hushh.shared.generated.resources.perm_background
import hushh.shared.generated.resources.perm_background_denied
import hushh.shared.generated.resources.perm_background_why
import hushh.shared.generated.resources.perm_bluetooth
import hushh.shared.generated.resources.perm_bluetooth_denied
import hushh.shared.generated.resources.perm_bluetooth_why
import hushh.shared.generated.resources.perm_notifications
import hushh.shared.generated.resources.perm_notifications_denied
import hushh.shared.generated.resources.perm_notifications_why
import org.jetbrains.compose.resources.stringResource

/** What first launch asks for. Bluetooth includes Location where Android needs it to scan. */
enum class Permission { Bluetooth, Notifications, Background }

enum class Grant { Pending, Allowed, Denied }

/** The platform's permission prompts and its settings page, one adapter per platform (#72). */
interface Permissions {
    /** What this platform asks for, in order: Background is Android only. */
    val asked: List<Permission>

    /** Where each permission stands now. */
    suspend fun check(): Map<Permission, Grant>

    /** Shows the system prompt for [permission]; returns once it is answered. */
    suspend fun request(permission: Permission)

    /** Opens this app's page in system settings, where a denied permission is fixed. */
    fun openSettings()
}

/**
 * First launch (FR-1, design screen 1): the welcome line, the Nickname with an edit pencil, and a
 * row per permission with Allow, or Fix once denied. Start leads to Nearby.
 */
@Composable
fun FirstLaunchScreen(
    nickname: String,
    grants: Map<Permission, Grant>,
    logo: @Composable () -> Unit,
    onNicknameChange: (String) -> Unit,
    onAllow: (Permission) -> Unit,
    onFix: () -> Unit,
    onStart: () -> Unit,
) {
    var text by remember(nickname) { mutableStateOf(nickname) }
    val focus = LocalFocusManager.current
    fun save() {
        val trimmed = text.trim()
        if (trimmed.isNotEmpty() && trimmed != nickname) onNicknameChange(trimmed) else text = nickname
    }
    Surface(Modifier.fillMaxSize()) { Column(Modifier.statusBarsPadding().navigationBarsPadding().padding(horizontal = 20.dp)) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Row(Modifier.padding(top = 16.dp, bottom = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                logo()
                Spacer(Modifier.width(10.dp))
                Text(stringResource(Res.string.app_name), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            }
            Text(stringResource(Res.string.first_welcome), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.size(20.dp))
            OutlinedTextField(
                value = text,
                onValueChange = { if (it.encodeToByteArray().size <= MAX_NICKNAME_BYTES) text = it },
                label = { Text(stringResource(Res.string.first_nickname)) },
                trailingIcon = { Icon(Icons.Outlined.Edit, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
                modifier = Modifier.fillMaxWidth().onFocusChanged { if (!it.isFocused) save() },
            )
            Text(
                stringResource(Res.string.first_allow_title).uppercase(),
                Modifier.padding(top = 24.dp, bottom = 10.dp),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                for ((permission, grant) in grants) PermissionRow(permission, grant, { onAllow(permission) }, onFix)
            }
            Spacer(Modifier.size(20.dp))
        }
        val denied = Grant.Denied in grants.values
        Box(Modifier.padding(bottom = 16.dp)) {
            if (denied) SecondaryButton(stringResource(Res.string.first_start), { save(); onStart() })
            else PrimaryButton(stringResource(Res.string.first_start), { save(); onStart() })
        }
    } }
}

@Composable
private fun PermissionRow(permission: Permission, grant: Grant, onAllow: () -> Unit, onFix: () -> Unit) {
    val (title, why, denied) = when (permission) {
        Permission.Bluetooth -> Triple(Res.string.perm_bluetooth, Res.string.perm_bluetooth_why, Res.string.perm_bluetooth_denied)
        Permission.Notifications -> Triple(Res.string.perm_notifications, Res.string.perm_notifications_why, Res.string.perm_notifications_denied)
        Permission.Background -> Triple(Res.string.perm_background, Res.string.perm_background_why, Res.string.perm_background_denied)
    }
    val isDenied = grant == Grant.Denied
    Surface(
        Modifier.fillMaxWidth().then(if (isDenied) Modifier.clickable(onClick = onFix) else Modifier),
        shape = RoundedCornerShape(14.dp),
        color = if (isDenied) Danger.copy(alpha = 0.08f) else MaterialTheme.colorScheme.surfaceContainer,
        border = if (isDenied) BorderStroke(1.dp, Danger) else null,
    ) {
        Row(Modifier.heightIn(min = 72.dp).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    stringResource(if (isDenied) denied else why),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isDenied) Danger else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(12.dp))
            when (grant) {
                Grant.Allowed -> {
                    val label = stringResource(Res.string.first_allowed)
                    Surface(Modifier.size(36.dp), shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(Icons.Outlined.Check, contentDescription = label, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                        }
                    }
                }
                Grant.Pending -> SmallButton(stringResource(Res.string.first_allow), onAllow, MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.onPrimary)
                Grant.Denied -> SmallButton(stringResource(Res.string.first_fix), onFix, Danger.copy(alpha = 0.16f), Danger)
            }
        }
    }
}

@Composable
private fun SmallButton(text: String, onClick: () -> Unit, background: Color, content: Color) {
    Button(
        onClick,
        Modifier.heightIn(min = 48.dp),
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(containerColor = background, contentColor = content),
    ) { Text(text, fontWeight = FontWeight.SemiBold) }
}
