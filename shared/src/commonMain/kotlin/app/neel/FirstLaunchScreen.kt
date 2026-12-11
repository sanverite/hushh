package app.neel

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.unit.dp
import neel.shared.generated.resources.ic_battery
import neel.shared.generated.resources.ic_bell
import neel.shared.generated.resources.ic_bluetooth
import neel.shared.generated.resources.ic_check
import neel.shared.generated.resources.Res
import neel.shared.generated.resources.app_name
import neel.shared.generated.resources.first_allow
import neel.shared.generated.resources.first_allow_title
import neel.shared.generated.resources.first_allowed
import neel.shared.generated.resources.first_fix
import neel.shared.generated.resources.first_nickname
import neel.shared.generated.resources.first_start
import neel.shared.generated.resources.first_welcome
import neel.shared.generated.resources.perm_background
import neel.shared.generated.resources.perm_background_denied
import neel.shared.generated.resources.perm_background_why
import neel.shared.generated.resources.perm_bluetooth
import neel.shared.generated.resources.perm_bluetooth_denied
import neel.shared.generated.resources.perm_bluetooth_why
import neel.shared.generated.resources.perm_notifications
import neel.shared.generated.resources.perm_notifications_denied
import neel.shared.generated.resources.perm_notifications_why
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
    holding: Boolean,
    logo: @Composable () -> Unit,
    onNicknameChange: (String) -> Unit,
    onAllow: (Permission) -> Unit,
    onFix: () -> Unit,
    onStart: () -> Unit,
) {
    var text by remember(nickname) { mutableStateOf(nickname) }
    val focus = LocalFocusManager.current
    fun save() {
        newNickname(text, nickname)?.let(onNicknameChange) ?: run { text = nickname }
    }
    Surface(Modifier.fillMaxSize()) { Column(Modifier.statusBarsPadding().navigationBarsPadding()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Column(Modifier.padding(horizontal = 20.dp)) {
                Row(Modifier.padding(top = 16.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    logo()
                    if (holding) HoldMessage(Modifier.padding(start = 6.dp))
                }
                Text(stringResource(Res.string.app_name), style = MaterialTheme.typography.headlineLarge)
                Spacer(Modifier.size(4.dp))
                Text(stringResource(Res.string.first_welcome), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            SectionHeader(stringResource(Res.string.first_nickname))
            TextRow(
                text,
                { if (fitsNickname(it)) text = it },
                stringResource(Res.string.first_nickname),
                onDone = { focus.clearFocus() },
                modifier = Modifier.padding(horizontal = 16.dp).onFocusChanged { if (!it.isFocused) save() },
            )
            SectionHeader(stringResource(Res.string.first_allow_title))
            val entries = grants.entries.toList()
            entries.forEachIndexed { i, (permission, grant) ->
                PermissionRow(permission, grant, i == 0, i == entries.lastIndex, { onAllow(permission) }, onFix)
            }
            Spacer(Modifier.size(20.dp))
        }
        Box(Modifier.padding(16.dp)) {
            // Still startable with something denied, but greyed so the Fix rows stand out.
            PrimaryButton(stringResource(Res.string.first_start), { save(); onStart() }, muted = Grant.Denied in grants.values)
        }
    } }
}

@Composable
private fun PermissionRow(permission: Permission, grant: Grant, first: Boolean, last: Boolean, onAllow: () -> Unit, onFix: () -> Unit) {
    val (title, why, denied) = when (permission) {
        Permission.Bluetooth -> Triple(Res.string.perm_bluetooth, Res.string.perm_bluetooth_why, Res.string.perm_bluetooth_denied)
        Permission.Notifications -> Triple(Res.string.perm_notifications, Res.string.perm_notifications_why, Res.string.perm_notifications_denied)
        Permission.Background -> Triple(Res.string.perm_background, Res.string.perm_background_why, Res.string.perm_background_denied)
    }
    val icon = when (permission) {
        Permission.Bluetooth -> Res.drawable.ic_bluetooth
        Permission.Notifications -> Res.drawable.ic_bell
        Permission.Background -> Res.drawable.ic_battery
    }
    val isDenied = grant == Grant.Denied
    ListRow(
        stringResource(title),
        subtitle = stringResource(if (isDenied) denied else why),
        subtitleColor = if (isDenied) Danger else Color.Unspecified,
        first = first,
        last = last,
        onClick = if (isDenied) onFix else null,
        lead = { LeadIcon(icon, if (isDenied) Danger else if (isIos) Color(0xFF0A84FF) else null) },
    ) {
        when (grant) {
            Grant.Allowed -> NeelIcon(Res.drawable.ic_check, MaterialTheme.colorScheme.primary, contentDescription = stringResource(Res.string.first_allowed))
            Grant.Pending -> PillButton(stringResource(Res.string.first_allow), onAllow)
            Grant.Denied -> RowAction(stringResource(Res.string.first_fix), Danger, onFix)
        }
    }
}
