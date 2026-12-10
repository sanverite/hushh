package app.hushh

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
import androidx.compose.foundation.lazy.items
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
import app.hushh.messaging.AutoDelete
import app.hushh.messaging.DirectMessage
import app.hushh.messaging.Person
import app.hushh.messaging.Status
import hushh.shared.generated.resources.Res
import hushh.shared.generated.resources.nearby_block
import hushh.shared.generated.resources.people_favourite
import hushh.shared.generated.resources.people_unfavourite
import hushh.shared.generated.resources.thread_away
import hushh.shared.generated.resources.thread_back
import hushh.shared.generated.resources.thread_blocked
import hushh.shared.generated.resources.thread_composer_hint
import hushh.shared.generated.resources.thread_lock
import hushh.shared.generated.resources.thread_more
import hushh.shared.generated.resources.thread_nearby
import hushh.shared.generated.resources.thread_not_sent
import hushh.shared.generated.resources.thread_outbox_full
import hushh.shared.generated.resources.thread_unblock
import hushh.shared.generated.resources.thread_unverified
import hushh.shared.generated.resources.thread_unverified_banner
import hushh.shared.generated.resources.thread_verified
import hushh.shared.generated.resources.thread_verify
import hushh.shared.generated.resources.thread_will_send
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
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!person.verified) item { Banner(BannerKind.Warning, stringResource(Res.string.thread_unverified_banner), action = stringResource(Res.string.thread_verify), onAction = onVerify) }
            item { LockNote(autoDelete) }
            items(messages, key = { it.id }) {
                MessageBubble(
                    it.outgoing,
                    it.text,
                    timeOf(it.sentAt),
                    nickname = person.nickname,
                    status = if (it.outgoing) it.status else null,
                    note = when {
                        it.outgoing && it.status == Status.Pending -> stringResource(Res.string.thread_will_send)
                        it.status == Status.NotSent -> stringResource(Res.string.thread_not_sent)
                        else -> null
                    },
                )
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
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(Res.string.thread_back))
        }
        Avatar(person.nickname, size = 40)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(person.nickname, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                if (person.verified) {
                    Spacer(Modifier.width(6.dp))
                    VerifiedBadge()
                }
            }
            val trust = stringResource(if (person.verified) Res.string.thread_verified else Res.string.thread_unverified)
            val where = stringResource(if (person.reachable) Res.string.thread_nearby else Res.string.thread_away)
            Text(
                "$trust · $where",
                style = MaterialTheme.typography.bodySmall,
                color = if (person.verified) MaterialTheme.colorScheme.primary else WarningText,
            )
        }
        FavouriteStar(person.favourite, onFavourite)
        Box {
            var menu by remember { mutableStateOf(false) }
            IconButton(onClick = { menu = true }) {
                Icon(Icons.Filled.MoreVert, contentDescription = stringResource(Res.string.thread_more))
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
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

@Composable
internal fun LockNote(autoDelete: AutoDelete) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Text(
            "🔒  " + stringResource(Res.string.thread_lock, stringResource(autoDelete.label)),
            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

