package app.neel

import neel.shared.generated.resources.nearby_quiet_body
import neel.shared.generated.resources.nearby_quiet_title
import neel.shared.generated.resources.nearby_status_catching_up
import neel.shared.generated.resources.nearby_status_searching
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.neel.identity.Fingerprint
import app.neel.messaging.Messaging
import app.neel.messaging.NearbyPost
import neel.shared.generated.resources.Res
import neel.shared.generated.resources.nearby_bytes_left
import neel.shared.generated.resources.nearby_composer_hint
import neel.shared.generated.resources.nearby_block
import neel.shared.generated.resources.nearby_keep_open
import neel.shared.generated.resources.nearby_message_privately
import neel.shared.generated.resources.people_favourite
import neel.shared.generated.resources.nearby_keep_open_dismiss
import neel.shared.generated.resources.nearby_notice
import neel.shared.generated.resources.nearby_notice_got_it
import neel.shared.generated.resources.nearby_searching_body
import neel.shared.generated.resources.nearby_searching_title
import neel.shared.generated.resources.nearby_send
import neel.shared.generated.resources.nearby_undiscoverable
import neel.shared.generated.resources.nearby_undiscoverable_reason
import neel.shared.generated.resources.nearby_undiscoverable_why
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Instant

/** What Nearby tells the user while it waits: Bluetooth off has its own warning. */
enum class NearbyConnection { Off, Searching, CatchingUp, Connected }

/** One quiet line above the posts while no phone is connected yet, or while catching up from one. */
@Composable
private fun StatusLine(connection: NearbyConnection) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.5.dp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(8.dp))
        Text(
            stringResource(if (connection == NearbyConnection.Searching) Res.string.nearby_status_searching else Res.string.nearby_status_catching_up),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
fun NearbyScreen(
    messages: List<NearbyPost>,
    sharedNicknames: Set<String>,
    discoverable: Boolean,
    keepOpenHint: Boolean,
    noticeSeen: Boolean?,
    connection: NearbyConnection,
    onDismissKeepOpen: () -> Unit,
    onNoticeSeen: () -> Unit,
    onAction: (Fingerprint, PostAction) -> Unit,
    onSend: (String) -> Unit,
) {
    if (noticeSeen == false) PublicNotice(onNoticeSeen)
    Column {
        val banner = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp)
        if (!discoverable) {
            var why by rememberSaveable { mutableStateOf(false) }
            val text = stringResource(Res.string.nearby_undiscoverable)
            Banner(
                BannerKind.Warning,
                if (why) text + "\n\n" + stringResource(Res.string.nearby_undiscoverable_reason) else text,
                banner,
                action = if (why) null else stringResource(Res.string.nearby_undiscoverable_why),
            ) { why = true }
        }
        // iPhone only: iOS relays less with the app in the background.
        if (keepOpenHint) {
            Banner(BannerKind.Info, stringResource(Res.string.nearby_keep_open), banner, stringResource(Res.string.nearby_keep_open_dismiss), onDismissKeepOpen)
        }
        if (messages.isEmpty()) {
            when (connection) {
                NearbyConnection.Searching -> EmptyState(Res.string.nearby_searching_title, Res.string.nearby_searching_body, Modifier.weight(1f))
                NearbyConnection.CatchingUp -> EmptyState(Res.string.nearby_status_catching_up, Res.string.nearby_searching_body, Modifier.weight(1f))
                NearbyConnection.Connected -> EmptyState(Res.string.nearby_quiet_title, Res.string.nearby_quiet_body, Modifier.weight(1f))
                NearbyConnection.Off -> Spacer(Modifier.weight(1f))
            }
        } else {
            if (connection == NearbyConnection.Searching || connection == NearbyConnection.CatchingUp) StatusLine(connection)
            val listState = rememberLazyListState()
            LaunchedEffect(messages.size) { listState.animateScrollToItem(messages.lastIndex) }
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                state = listState,
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(messages) { PostBubble(it, it.nickname in sharedNicknames, onAction) }
            }
        }
        Composer(onSend)
    }
}

/** Shown once: Nearby is public. "Got it" stores that it was seen. */
@Composable
private fun PublicNotice(onGotIt: () -> Unit) {
    Sheet(onDismiss = {}) {
        Text(stringResource(Res.string.nearby_notice), style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.size(20.dp))
        PrimaryButton(stringResource(Res.string.nearby_notice_got_it), onGotIt)
    }
}

/** What a long-press on someone's Nearby post offers. */
enum class PostAction { MessagePrivately, Favourite, Block }

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PostBubble(message: NearbyPost, showTag: Boolean, onAction: (Fingerprint, PostAction) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val sender = message.fingerprint
    Box(Modifier.fillMaxWidth(), contentAlignment = if (message.isMine) Alignment.CenterEnd else Alignment.CenterStart) {
        if (sender != null) {
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                for ((action, label) in listOf(
                    PostAction.MessagePrivately to Res.string.nearby_message_privately,
                    PostAction.Favourite to Res.string.people_favourite,
                    PostAction.Block to Res.string.nearby_block,
                )) {
                    DropdownMenuItem(
                        text = { Text(stringResource(label), color = if (action == PostAction.Block) Danger else Color.Unspecified) },
                        onClick = {
                            menu = false
                            onAction(sender, action)
                        },
                    )
                }
            }
        }
        val focus = LocalFocusManager.current
        MessageBubble(
            message.isMine,
            message.text,
            timeOf(message.timestamp),
            // A tap does what a tap on the list does: it closes the keyboard.
            if (sender != null) Modifier.combinedClickable(onClick = { focus.clearFocus() }, onLongClick = { menu = true }) else Modifier,
            nickname = message.nickname,
            tag = if (showTag) message.tag else null,
        )
    }
}

/** The composer every screen shares: it stops at 255 UTF-8 bytes and, near the end, shows what's left. */
@Composable
internal fun Composer(onSend: (String) -> Unit, hint: String = stringResource(Res.string.nearby_composer_hint)) {
    var text by rememberSaveable { mutableStateOf("") }
    val send = {
        onSend(text.trim())
        text = ""
    }
    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
        TextField(
            value = text,
            onValueChange = { if (Messaging.bytesLeft(it) >= 0) text = it },
            modifier = Modifier.weight(1f),
            placeholder = { Text(hint) },
            supportingText = Messaging.bytesLeft(text).takeIf { it <= BYTES_LEFT_SHOWN }?.let { left ->
                { Text(stringResource(Res.string.nearby_bytes_left, left), color = WarningText) }
            },
            shape = RoundedCornerShape(24.dp),
            maxLines = 4,
            // Autocorrect learns from what is typed; this text must not outlive a Panic Wipe.
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
            colors = TextFieldDefaults.colors(
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
            ),
        )
        Spacer(Modifier.size(8.dp))
        FilledIconButton(onClick = send, enabled = text.isNotBlank(), modifier = Modifier.size(52.dp), shape = CircleShape) {
            Icon(Icons.AutoMirrored.Filled.Send, contentDescription = stringResource(Res.string.nearby_send))
        }
    }
}

/** The counter shows once this few bytes are left. */
private const val BYTES_LEFT_SHOWN = 40

internal val WarningText @Composable get() = if (isDark()) Color(0xFFF2B33D) else Color(0xFF8A5A00)

internal fun timeOf(epochMillis: Long): String {
    val time = Instant.fromEpochMilliseconds(epochMillis).toLocalDateTime(TimeZone.currentSystemDefault())
    return "${time.hour.toString().padStart(2, '0')}:${time.minute.toString().padStart(2, '0')}"
}
