package app.neel

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import app.neel.identity.Fingerprint
import app.neel.identity.Group
import app.neel.identity.GroupWire
import app.neel.messaging.AutoDelete
import app.neel.messaging.GroupMessage
import app.neel.messaging.Person
import neel.shared.generated.resources.Res
import neel.shared.generated.resources.group_add
import neel.shared.generated.resources.group_add_title
import neel.shared.generated.resources.group_away_note
import neel.shared.generated.resources.group_create
import neel.shared.generated.resources.group_decline
import neel.shared.generated.resources.group_info
import neel.shared.generated.resources.group_invite_body
import neel.shared.generated.resources.group_invite_title
import neel.shared.generated.resources.group_join
import neel.shared.generated.resources.group_leave
import neel.shared.generated.resources.group_made
import neel.shared.generated.resources.group_members
import neel.shared.generated.resources.group_name_label
import neel.shared.generated.resources.group_new
import neel.shared.generated.resources.group_not_all_verified
import neel.shared.generated.resources.group_people_nearby
import neel.shared.generated.resources.group_pick
import neel.shared.generated.resources.group_pick_count
import neel.shared.generated.resources.group_need_more
import neel.shared.generated.resources.group_pick_one_more
import neel.shared.generated.resources.group_remove
import neel.shared.generated.resources.group_see_who
import neel.shared.generated.resources.group_you
import neel.shared.generated.resources.ic_info
import neel.shared.generated.resources.ic_people
import neel.shared.generated.resources.ic_plus
import neel.shared.generated.resources.panic_confirm_cancel
import neel.shared.generated.resources.people_status_away
import neel.shared.generated.resources.people_status_nearby
import neel.shared.generated.resources.thread_composer_hint
import org.jetbrains.compose.resources.stringResource

/** The people in a Group as the screens show them; [me] is this phone. */
class GroupView(val group: Group, val members: List<Person>, val me: Fingerprint, val isCreator: Boolean)

/** A Group conversation: who sent each message above it, and the time between stretches. */
@Composable
fun GroupThreadScreen(view: GroupView, messages: List<GroupMessage>, autoDelete: AutoDelete, onBack: () -> Unit, onInfo: () -> Unit, onSeen: () -> Unit, onSend: (String) -> Unit) {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val foreground = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    LaunchedEffect(foreground, messages.size) { if (foreground) onSeen() }
    val list = rememberLazyListState()
    LaunchedEffect(messages.size) { if (messages.isNotEmpty()) list.scrollToItem(messages.size + 1) }
    val others = view.members.filter { it.fingerprint != view.me }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        ChatBar(view.group.name, stringResource(Res.string.group_people_nearby, view.members.size, others.count { it.reachable }), onBack) {
            IconButton(onClick = onInfo) {
                NeelIcon(Res.drawable.ic_info, if (isIos) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface, contentDescription = stringResource(Res.string.group_info))
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (others.any { !it.verified }) {
                item { Banner(BannerKind.Warning, stringResource(Res.string.group_not_all_verified), action = stringResource(Res.string.group_see_who), onAction = onInfo) }
            }
            item { LockNote(autoDelete) }
            itemsIndexed(messages, key = { _, it -> it.id }) { i, message ->
                Column {
                    val before = messages.getOrNull(i - 1)
                    val stretch = startsStretch(before?.sentAt, message.sentAt)
                    if (stretch) Caption(timeOf(message.sentAt))
                    val mine = message.from == null
                    // The name once per run of messages from the same person.
                    val newAuthor = stretch || before?.from != message.from
                    MessageBubble(mine, message.text, author = if (newAuthor) listOfNotNull(message.nickname, message.tag).joinToString(" ") else null)
                }
            }
        }
        Composer(onSend, hint = stringResource(Res.string.thread_composer_hint, view.group.name))
    }
}

/** An invite: Join or Decline. Declining sends nothing. */
@Composable
fun GroupInviteScreen(name: String, members: Int, from: String, autoDelete: AutoDelete, onBack: () -> Unit, onJoin: () -> Unit, onDecline: () -> Unit) {
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        BackBar(name, onBack)
        Column(Modifier.weight(1f).padding(horizontal = 24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(88.dp).background(MaterialTheme.colorScheme.secondaryContainer, CircleShape), contentAlignment = Alignment.Center) {
                NeelIcon(Res.drawable.ic_people, MaterialTheme.colorScheme.primary, 40.dp)
            }
            Spacer(Modifier.height(16.dp))
            Text(stringResource(Res.string.group_invite_title, from, name), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
            Spacer(Modifier.height(4.dp))
            Text(stringResource(Res.string.group_members, members), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(12.dp))
            Text(stringResource(Res.string.group_invite_body, from), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            LockNote(autoDelete)
        }
        Column(Modifier.padding(16.dp)) {
            PrimaryButton(stringResource(Res.string.group_join), onJoin)
            SecondaryButton(stringResource(Res.string.group_decline), onDecline)
        }
    }
}

/** The members, with Add and Remove for the creator only, and Leave for anyone. */
@Composable
fun GroupInfoScreen(view: GroupView, onBack: () -> Unit, onAdd: () -> Unit, onRemove: (Fingerprint) -> Unit, onLeave: () -> Unit) {
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        BackBar(stringResource(Res.string.group_info), onBack)
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(72.dp).background(MaterialTheme.colorScheme.secondaryContainer, CircleShape), contentAlignment = Alignment.Center) {
                        NeelIcon(Res.drawable.ic_people, MaterialTheme.colorScheme.primary, 34.dp)
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(view.group.name, style = MaterialTheme.typography.headlineSmall)
                    Text(stringResource(Res.string.group_members, view.members.size), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            item { SectionHeader(stringResource(Res.string.group_members, view.members.size)) }
            val canAdd = view.isCreator && view.members.size < GroupWire.MAX_MEMBERS
            itemsIndexed(view.members, key = { _, it -> it.fingerprint.hex }) { i, member ->
                val me = member.fingerprint == view.me
                MemberRow(member, me, made = member.fingerprint == view.group.creator, first = i == 0, last = i == view.members.lastIndex && !canAdd) {
                    if (view.isCreator && !me) RowAction(stringResource(Res.string.group_remove), Danger) { onRemove(member.fingerprint) }
                }
            }
            if (canAdd) {
                item {
                    ListRow(
                        stringResource(Res.string.group_add_title),
                        first = false,
                        titleColor = MaterialTheme.colorScheme.primary,
                        onClick = onAdd,
                        lead = { Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) { NeelIcon(Res.drawable.ic_plus, MaterialTheme.colorScheme.primary) } },
                    )
                }
            }
            item { ListFooter(stringResource(Res.string.group_away_note)) }
            item {
                Spacer(Modifier.height(24.dp))
                ListRow(stringResource(Res.string.group_leave), titleColor = Danger, centered = isIos, onClick = onLeave)
            }
        }
    }
}

@Composable
private fun MemberRow(person: Person, me: Boolean, made: Boolean, first: Boolean, last: Boolean, trailing: @Composable RowScope.() -> Unit) {
    val status = when {
        me -> stringResource(Res.string.group_you) + if (made) " · " + stringResource(Res.string.group_made) else ""
        person.reachable -> stringResource(Res.string.people_status_nearby)
        else -> stringResource(Res.string.people_status_away)
    }
    ListRow(
        person.nickname,
        Modifier.alpha(if (!person.reachable && !me) 0.55f else 1f),
        subtitle = status,
        first = first,
        last = last,
        verified = person.verified,
        lead = { Avatar(person.nickname) },
        trailing = trailing,
    )
}

/**
 * Picks people from People: for a new Group (with a name, 2 or more) or to add to one. The count
 * includes this phone: "3 of 64". iOS shows it as a sheet with Cancel; Android full screen with ✕.
 */
@Composable
fun PickPeopleScreen(people: List<Person>, alreadyIn: Int, newGroup: Boolean, onBack: () -> Unit, onDone: (String, List<Fingerprint>) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var picked by remember { mutableStateOf(setOf<Fingerprint>()) }
    val count = alreadyIn + picked.size
    val ready = if (newGroup) name.isNotBlank() && picked.size >= 2 else picked.isNotEmpty()
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        BackBar(
            stringResource(if (newGroup) Res.string.group_new else Res.string.group_add_title),
            onBack,
            cancel = stringResource(Res.string.panic_confirm_cancel),
            action = stringResource(if (newGroup) Res.string.group_create else Res.string.group_add),
            actionEnabled = ready,
            onAction = { onDone(name.trim(), picked.toList()) },
        )
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 24.dp)) {
            // Create stays grey until it can work, so say why.
            if (newGroup && people.size < 2) {
                item { Banner(BannerKind.Info, stringResource(Res.string.group_need_more), Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp)) }
            }
            if (newGroup) {
                item {
                    SectionHeader(stringResource(Res.string.group_name_label), first = true)
                    TextRow(name, { if (it.length <= 64) name = it }, stringResource(Res.string.group_name_label))
                }
            }
            item {
                Row(Modifier.fillMaxWidth().padding(end = 32.dp), verticalAlignment = Alignment.Bottom) {
                    Box(Modifier.weight(1f)) { SectionHeader(stringResource(Res.string.group_pick), first = !newGroup) }
                    Text(stringResource(Res.string.group_pick_count, count), Modifier.padding(bottom = 7.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
            }
            itemsIndexed(people, key = { _, it -> it.fingerprint.hex }) { i, person ->
                val on = person.fingerprint in picked
                val enabled = on || count < GroupWire.MAX_MEMBERS
                MemberRow(person, me = false, made = false, first = i == 0, last = i == people.lastIndex) {
                    Checkbox(
                        checked = on,
                        enabled = enabled,
                        onCheckedChange = { picked = if (it) picked + person.fingerprint else picked - person.fingerprint },
                        colors = CheckboxDefaults.colors(checkedColor = MaterialTheme.colorScheme.primary),
                    )
                }
            }
            if (newGroup && people.size >= 2 && picked.size == 1) {
                item { ListFooter(stringResource(Res.string.group_pick_one_more)) }
            }
        }
    }
}

/** A text field drawn as one row of a grouped card, as for a Group's name or a Nickname. */
@Composable
internal fun TextRow(
    value: String,
    onValueChange: (String) -> Unit,
    hint: String,
    onDone: (() -> Unit)? = null,
    modifier: Modifier = Modifier.padding(horizontal = 16.dp),
    fill: Color = MaterialTheme.colorScheme.surfaceContainer,
) {
    val colors = MaterialTheme.colorScheme
    BasicTextField(
        value,
        onValueChange,
        modifier.fillMaxWidth().clip(RoundedCornerShape(if (isIos) 10.dp else 16.dp)).background(fill),
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
        cursorBrush = SolidColor(colors.primary),
        singleLine = true,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = if (onDone != null) ImeAction.Done else ImeAction.Default),
        keyboardActions = KeyboardActions(onDone = { onDone?.invoke() }),
        decorationBox = { field ->
            Box(Modifier.heightIn(min = if (isIos) 44.dp else 56.dp).padding(horizontal = 16.dp), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) Text(hint, style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant)
                field()
            }
        },
    )
}
