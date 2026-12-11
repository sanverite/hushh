package app.neel

import neel.shared.generated.resources.nearby_quiet_body
import neel.shared.generated.resources.nearby_not_saved
import neel.shared.generated.resources.nearby_quiet_title
import neel.shared.generated.resources.nearby_status_catching_up
import neel.shared.generated.resources.nearby_status_searching
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.neel.identity.Fingerprint
import app.neel.messaging.Messaging
import app.neel.messaging.NearbyPost
import neel.shared.generated.resources.ic_block
import neel.shared.generated.resources.ic_chat
import neel.shared.generated.resources.ic_star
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
                NearbyConnection.Searching -> CenterState(stringResource(Res.string.nearby_searching_title), stringResource(Res.string.nearby_searching_body), Modifier.weight(1f), art = { Radar() }) {
                    // Nearby is kept in memory only (FR-3): say so, or an empty Nearby after a restart looks like lost posts.
                    Text(
                        stringResource(Res.string.nearby_not_saved),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
                NearbyConnection.CatchingUp -> CenterState(stringResource(Res.string.nearby_status_catching_up), stringResource(Res.string.nearby_searching_body), Modifier.weight(1f), art = { Radar() })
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
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                itemsIndexed(messages) { i, post ->
                    Column {
                        val before = messages.getOrNull(i - 1)
                        val stretch = startsStretch(before?.timestamp, post.timestamp)
                        if (stretch) Caption(timeOf(post.timestamp))
                        // The name once per run of posts from the same person.
                        val newAuthor = stretch || before?.sender != post.sender || before.nickname != post.nickname
                        PostBubble(post, post.nickname in sharedNicknames, newAuthor, onAction)
                    }
                }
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
private fun PostBubble(message: NearbyPost, showTag: Boolean, showAuthor: Boolean, onAction: (Fingerprint, PostAction) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val sender = message.fingerprint
    val focus = LocalFocusManager.current
    Box(Modifier.fillMaxWidth(), contentAlignment = if (message.isMine) Alignment.CenterEnd else Alignment.CenterStart) {
        MessageBubble(
            message.isMine,
            message.text,
            author = if (!showAuthor) null else if (showTag) "${message.nickname} ${message.tag}" else message.nickname,
            // A tap does what a tap on the list does: it closes the keyboard.
            bubbleModifier = if (sender != null) Modifier.combinedClickable(onClick = { focus.clearFocus() }, onLongClick = { menu = true }) else Modifier,
        )
        if (sender != null) {
            val actions = listOf(
                Triple(PostAction.MessagePrivately, Res.string.nearby_message_privately, Res.drawable.ic_chat),
                Triple(PostAction.Favourite, Res.string.people_favourite, Res.drawable.ic_star),
                Triple(PostAction.Block, Res.string.nearby_block, Res.drawable.ic_block),
            )
            DropdownMenu(
                expanded = menu,
                onDismissRequest = { menu = false },
                shape = RoundedCornerShape(if (isIos) 13.dp else 4.dp),
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                for ((action, label, icon) in actions) {
                    val color = if (action == PostAction.Block) Danger else MaterialTheme.colorScheme.onSurface
                    DropdownMenuItem(
                        text = { Text(stringResource(label), style = MaterialTheme.typography.bodyLarge, color = color) },
                        // iOS puts the icon after the words; Android before.
                        leadingIcon = if (isIos) null else ({ NeelIcon(icon, color) }),
                        trailingIcon = if (isIos) ({ NeelIcon(icon, color, 20.dp) }) else null,
                        onClick = {
                            menu = false
                            onAction(sender, action)
                        },
                    )
                }
            }
        }
    }
}

/** Searching: a dot in two soft rings. */
@Composable
private fun Radar() {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.size(140.dp).background(colors.secondaryContainer.copy(alpha = 0.6f), CircleShape), contentAlignment = Alignment.Center) {
        Box(Modifier.size(90.dp).background(colors.secondaryContainer, CircleShape), contentAlignment = Alignment.Center) {
            Box(Modifier.size(46.dp).background(colors.primary, CircleShape))
        }
    }
}

internal fun timeOf(epochMillis: Long): String {
    val time = Instant.fromEpochMilliseconds(epochMillis).toLocalDateTime(TimeZone.currentSystemDefault())
    return "${time.hour.toString().padStart(2, '0')}:${time.minute.toString().padStart(2, '0')}"
}
