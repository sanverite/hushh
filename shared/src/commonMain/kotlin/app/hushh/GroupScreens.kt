package app.hushh

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import app.hushh.identity.Fingerprint
import app.hushh.identity.Group
import app.hushh.identity.GroupWire
import app.hushh.messaging.AutoDelete
import app.hushh.messaging.GroupMessage
import app.hushh.messaging.Messaging
import app.hushh.messaging.Person
import hushh.shared.generated.resources.Res
import hushh.shared.generated.resources.group_add
import hushh.shared.generated.resources.group_add_people
import hushh.shared.generated.resources.group_add_title
import hushh.shared.generated.resources.group_away_note
import hushh.shared.generated.resources.group_create
import hushh.shared.generated.resources.group_decline
import hushh.shared.generated.resources.group_info
import hushh.shared.generated.resources.group_invite_body
import hushh.shared.generated.resources.group_invite_title
import hushh.shared.generated.resources.group_join
import hushh.shared.generated.resources.group_leave
import hushh.shared.generated.resources.group_made
import hushh.shared.generated.resources.group_members
import hushh.shared.generated.resources.group_name_label
import hushh.shared.generated.resources.group_new
import hushh.shared.generated.resources.group_not_all_verified
import hushh.shared.generated.resources.group_people_nearby
import hushh.shared.generated.resources.group_pick
import hushh.shared.generated.resources.group_pick_count
import hushh.shared.generated.resources.group_remove
import hushh.shared.generated.resources.group_see_who
import hushh.shared.generated.resources.group_you
import hushh.shared.generated.resources.people_status_away
import hushh.shared.generated.resources.people_status_nearby
import hushh.shared.generated.resources.thread_back
import hushh.shared.generated.resources.thread_composer_hint
import org.jetbrains.compose.resources.stringResource

/** The people in a Group as the screens show them; [me] is this phone. */
class GroupView(val group: Group, val members: List<Person>, val me: Fingerprint, val isCreator: Boolean)

@Composable
private fun BackHeader(title: String, subtitle: String? = null, onBack: () -> Unit, action: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(Res.string.thread_back))
        }
        Column(Modifier.weight(1f).padding(start = 4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        action()
    }
}

/** A Group conversation: sender Nickname and tag on each message, and only this phone's own sent ✓. */
@Composable
fun GroupThreadScreen(view: GroupView, messages: List<GroupMessage>, autoDelete: AutoDelete, onBack: () -> Unit, onInfo: () -> Unit, onSeen: () -> Unit, onSend: (String) -> Unit) {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val foreground = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    LaunchedEffect(foreground, messages.size) { if (foreground) onSeen() }
    val list = rememberLazyListState()
    LaunchedEffect(messages.size) { if (messages.isNotEmpty()) list.scrollToItem(messages.size + 1) }
    val others = view.members.filter { it.fingerprint != view.me }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        BackHeader(
            view.group.name,
            stringResource(Res.string.group_people_nearby, view.members.size, others.count { it.reachable }),
            onBack,
        ) {
            IconButton(onClick = onInfo) { Icon(Icons.Outlined.Info, contentDescription = stringResource(Res.string.group_info)) }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (others.any { !it.verified }) {
                item { WarningBanner(stringResource(Res.string.group_not_all_verified), stringResource(Res.string.group_see_who), onInfo) }
            }
            item { LockNote(autoDelete) }
            items(messages, key = { it.id }) { GroupBubble(it) }
        }
        Composer(onSend, hint = stringResource(Res.string.thread_composer_hint, view.group.name))
    }
}

@Composable
private fun GroupBubble(message: GroupMessage) {
    val mine = message.from == null
    Box(Modifier.fillMaxWidth(), contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart) {
        Surface(
            Modifier.widthIn(max = 280.dp),
            shape = RoundedCornerShape(16.dp),
            color = if (mine) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                if (!mine) {
                    Row {
                        Text(message.nickname, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                        Text(" " + message.tag, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Text(message.text, style = MaterialTheme.typography.bodyLarge)
                Text(
                    timeOf(message.sentAt) + if (mine) " ✓" else "",
                    Modifier.align(Alignment.End),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** An invite: Join or Decline. Declining sends nothing. */
@Composable
fun GroupInviteScreen(name: String, members: Int, from: String, autoDelete: AutoDelete, onBack: () -> Unit, onJoin: () -> Unit, onDecline: () -> Unit) {
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        BackHeader(name, stringResource(Res.string.group_members, members), onBack)
        Box(Modifier.padding(16.dp)) { LockNote(autoDelete) }
        Spacer(Modifier.weight(1f))
        Surface(Modifier.fillMaxWidth().padding(16.dp), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(Res.string.group_invite_title, from, name), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(stringResource(Res.string.group_invite_body, from), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(onClick = onJoin, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text(stringResource(Res.string.group_join)) }
                OutlinedButton(onClick = onDecline, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text(stringResource(Res.string.group_decline)) }
            }
        }
    }
}

/** The members, with Add and Remove for the creator only, and Leave for anyone. */
@Composable
fun GroupInfoScreen(view: GroupView, onBack: () -> Unit, onAdd: () -> Unit, onRemove: (Fingerprint) -> Unit, onLeave: () -> Unit) {
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        BackHeader(stringResource(Res.string.group_info), onBack = onBack)
        LazyColumn(Modifier.weight(1f)) {
            item {
                Text(view.group.name, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(Res.string.group_members, view.members.size).uppercase(),
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (view.isCreator && view.members.size < GroupWire.MAX_MEMBERS) {
                        TextButton(onClick = onAdd) { Text(stringResource(Res.string.group_add_people)) }
                    }
                }
            }
            items(view.members, key = { it.fingerprint.hex }) { member ->
                val me = member.fingerprint == view.me
                MemberRow(member, me, made = member.fingerprint == view.group.creator) {
                    if (view.isCreator && !me) {
                        TextButton(onClick = { onRemove(member.fingerprint) }) { Text(stringResource(Res.string.group_remove), color = Danger) }
                    }
                }
            }
            item {
                Text(
                    stringResource(Res.string.group_away_note),
                    Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Button(
            onClick = onLeave,
            modifier = Modifier.fillMaxWidth().padding(16.dp).height(52.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Danger.copy(alpha = 0.2f), contentColor = Danger),
        ) { Text(stringResource(Res.string.group_leave)) }
    }
}

@Composable
private fun MemberRow(person: Person, me: Boolean, made: Boolean, trailing: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).alpha(if (person.reachable || me) 1f else 0.5f), verticalAlignment = Alignment.CenterVertically) {
            Surface(Modifier.size(44.dp), shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Box(contentAlignment = Alignment.Center) { Text(person.nickname.take(1).uppercase(), style = MaterialTheme.typography.titleMedium) }
            }
            Spacer(Modifier.width(14.dp))
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(person.nickname, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    if (person.verified) {
                        Spacer(Modifier.width(6.dp))
                        Shield(16.dp, MaterialTheme.colorScheme.primary)
                    }
                }
                val status = when {
                    me -> stringResource(Res.string.group_you) + if (made) " · " + stringResource(Res.string.group_made) else ""
                    person.reachable -> stringResource(Res.string.people_status_nearby)
                    else -> stringResource(Res.string.people_status_away)
                }
                Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        trailing()
    }
}

/**
 * Picks people from People: for a new Group (with a name, 2 or more) or to add to one. The count
 * includes this phone: "3 of 64".
 */
@Composable
fun PickPeopleScreen(people: List<Person>, alreadyIn: Int, newGroup: Boolean, onBack: () -> Unit, onDone: (String, List<Fingerprint>) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var picked by remember { mutableStateOf(setOf<Fingerprint>()) }
    val count = alreadyIn + picked.size
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        BackHeader(stringResource(if (newGroup) Res.string.group_new else Res.string.group_add_title), onBack = onBack)
        if (newGroup) {
            OutlinedTextField(
                name,
                { if (it.length <= 64) name = it },
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                label = { Text(stringResource(Res.string.group_name_label)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
            )
        }
        Row(Modifier.fillMaxWidth().padding(16.dp)) {
            Text(stringResource(Res.string.group_pick).uppercase(), Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(stringResource(Res.string.group_pick_count, count), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        }
        LazyColumn(Modifier.weight(1f)) {
            items(people, key = { it.fingerprint.hex }) { person ->
                MemberRow(person, me = false, made = false) {
                    Checkbox(
                        checked = person.fingerprint in picked,
                        enabled = person.fingerprint in picked || count < GroupWire.MAX_MEMBERS,
                        onCheckedChange = { picked = if (it) picked + person.fingerprint else picked - person.fingerprint },
                    )
                }
            }
        }
        val ready = if (newGroup) name.isNotBlank() && picked.size >= 2 else picked.isNotEmpty()
        Button(onClick = { onDone(name.trim(), picked.toList()) }, enabled = ready, modifier = Modifier.fillMaxWidth().padding(16.dp).height(52.dp)) {
            Text(stringResource(if (newGroup) Res.string.group_create else Res.string.group_add))
        }
    }
}
