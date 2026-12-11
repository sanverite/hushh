package app.neel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import app.neel.messaging.AutoDelete
import app.neel.messaging.DirectMessage
import app.neel.messaging.Person
import app.neel.messaging.Status
import neel.shared.generated.resources.Res
import neel.shared.generated.resources.nearby_block
import neel.shared.generated.resources.people_favourite
import neel.shared.generated.resources.people_unfavourite
import neel.shared.generated.resources.thread_away
import neel.shared.generated.resources.thread_back
import neel.shared.generated.resources.thread_blocked
import neel.shared.generated.resources.thread_composer_hint
import neel.shared.generated.resources.thread_lock
import neel.shared.generated.resources.thread_more
import neel.shared.generated.resources.thread_nearby
import neel.shared.generated.resources.thread_not_sent
import neel.shared.generated.resources.thread_outbox_full
import neel.shared.generated.resources.thread_unblock
import neel.shared.generated.resources.thread_unverified
import neel.shared.generated.resources.thread_unverified_banner
import neel.shared.generated.resources.thread_verified
import neel.shared.generated.resources.thread_verify
import neel.shared.generated.resources.thread_will_send
import org.jetbrains.compose.resources.stringResource

/**
 * A Direct Message conversation. [onShown] is called while its messages are on screen with the app
 * in the foreground, so read receipts go only then.
 */
@Composable
fun ThreadScreen(
    person: Person,
    messages: List<DirectMessage>,
    outboxFull: Boolean,
    blocked: Boolean,
    autoDelete: AutoDelete,
    onBack: () -> Unit,
    onFavourite: (Boolean) -> Unit,
    onBlock: (Boolean) -> Unit,
    onVerify: () -> Unit,
    onShown: () -> Unit,
    onSend: (String) -> Unit,
) {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val foreground = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    LaunchedEffect(foreground, messages.size) { if (foreground) onShown() }
    val list = rememberLazyListState()
    LaunchedEffect(messages.size) { if (messages.isNotEmpty()) list.scrollToItem(messages.size + 1) }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Header(person, blocked, onBack, onFavourite, onBlock)
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            state = list,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (!person.verified) item { Banner(BannerKind.Warning, stringResource(Res.string.thread_unverified_banner), action = stringResource(Res.string.thread_verify), onAction = onVerify) }
            item { LockNote(autoDelete) }
            // Only the last own message says where it stands, unless an earlier one is still waiting or failed.
            val lastOwn = messages.indexOfLast { it.outgoing }
            itemsIndexed(messages, key = { _, it -> it.id }) { i, message ->
                Column {
                    if (startsStretch(messages.getOrNull(i - 1)?.sentAt, message.sentAt)) Caption(timeOf(message.sentAt))
                    val pending = message.outgoing && message.status == Status.Pending
                    MessageBubble(message.outgoing, message.text, pending = pending)
                    if (message.outgoing && (i == lastOwn || pending || message.status == Status.NotSent)) {
                        DeliveryLine(
                            message.status,
                            timeOf(message.sentAt),
                            note = when {
                                pending -> stringResource(Res.string.thread_will_send)
                                message.status == Status.NotSent -> stringResource(Res.string.thread_not_sent)
                                else -> null
                            },
                        )
                    }
                }
            }
        }
        if (blocked) {
            Text(
                stringResource(Res.string.thread_blocked),
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else if (outboxFull) {
            Text(
                stringResource(Res.string.thread_outbox_full),
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = Danger,
            )
        } else {
            Composer(onSend, hint = stringResource(Res.string.thread_composer_hint, person.nickname))
        }
    }
}

@Composable
private fun Header(person: Person, blocked: Boolean, onBack: () -> Unit, onFavourite: (Boolean) -> Unit, onBlock: (Boolean) -> Unit) {
    val where = stringResource(if (person.reachable) Res.string.thread_nearby else Res.string.thread_away)
    val subtitle = if (person.verified) where else stringResource(Res.string.thread_unverified) + " · " + where
    ChatBar(person.nickname, subtitle, onBack, person.verified) {
        FavouriteStar(person.favourite, onFavourite)
        Box {
            var menu by remember { mutableStateOf(false) }
            IconButton(onClick = { menu = true }) {
                Icon(Icons.Filled.MoreVert, contentDescription = stringResource(Res.string.thread_more), tint = if (isIos) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) {
                DropdownMenuItem(
                    text = { Text(stringResource(if (blocked) Res.string.thread_unblock else Res.string.nearby_block), color = if (blocked) Color.Unspecified else Danger) },
                    onClick = {
                        menu = false
                        onBlock(!blocked)
                    },
                )
            }
        }
    }
}

/** The encryption note at the top of a conversation. */
@Composable
internal fun LockNote(autoDelete: AutoDelete) {
    Caption("🔒 " + stringResource(Res.string.thread_lock, stringResource(autoDelete.label)) + ".")
}
