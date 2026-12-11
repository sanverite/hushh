package app.hushh

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.hushh.identity.Fingerprint
import app.hushh.messaging.Person
import hushh.shared.generated.resources.Res
import hushh.shared.generated.resources.group_new
import hushh.shared.generated.resources.groups_section
import hushh.shared.generated.resources.people_empty_body
import hushh.shared.generated.resources.people_empty_title
import hushh.shared.generated.resources.people_favourite
import hushh.shared.generated.resources.people_section_away
import hushh.shared.generated.resources.people_section_nearby
import hushh.shared.generated.resources.people_status_away
import hushh.shared.generated.resources.people_status_nearby
import hushh.shared.generated.resources.people_unfavourite
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** A row in People's Groups section: a Group, or an invite waiting for Join. */
class GroupRow(val id: String, val name: String, val detail: String, val dot: Boolean, val invite: Boolean)

/** People: Groups and invites, everyone reachable now, then Favourites and people with a conversation who are away, greyed. A dot marks [unread] Direct Messages. */
@Composable
fun PeopleScreen(
    groups: List<GroupRow>,
    people: List<Person>,
    unread: Set<Fingerprint>,
    onOpenGroup: (GroupRow) -> Unit,
    onNewGroup: () -> Unit,
    onOpen: (Person) -> Unit,
    onFavourite: (Person, Boolean) -> Unit,
) {
    if (people.isEmpty() && groups.isEmpty()) {
        EmptyState(Res.string.people_empty_title, Res.string.people_empty_body)
        return
    }
    val (reachable, away) = people.partition { it.reachable }
    // Over everyone listed, away too, so two people sharing a Nickname are never drawn alike.
    val shared = people.groupBy { it.nickname }.filterValues { it.size > 1 }.keys
    LazyColumn {
        item { Section(Res.string.groups_section, groups.size) }
        items(groups, key = { "group-" + it.id }) { GroupItem(it, onOpenGroup) }
        item { NewGroupItem(onNewGroup) }
        if (reachable.isNotEmpty()) {
            item { Section(Res.string.people_section_nearby, reachable.size) }
            items(reachable, key = { it.fingerprint.hex }) { Person(it, it.nickname in shared, it.fingerprint in unread, onOpen, onFavourite) }
        }
        if (away.isNotEmpty()) {
            item { Section(Res.string.people_section_away, away.size) }
            items(away, key = { it.fingerprint.hex }) { Person(it, it.nickname in shared, it.fingerprint in unread, onOpen, onFavourite) }
        }
    }
}

@Composable
private fun GroupItem(row: GroupRow, onOpen: (GroupRow) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onOpen(row) }.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        GroupIcon(MaterialTheme.colorScheme.surfaceContainerHigh)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(row.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(
                row.detail,
                style = MaterialTheme.typography.bodySmall,
                color = if (row.invite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (row.dot) UnreadDot()
    }
}

@Composable
private fun UnreadDot() = Box(Modifier.size(10.dp).background(MaterialTheme.colorScheme.primary, CircleShape))

@Composable
private fun NewGroupItem(onNewGroup: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onNewGroup).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        GroupIcon(MaterialTheme.colorScheme.secondaryContainer)
        Spacer(Modifier.width(14.dp))
        Text(stringResource(Res.string.group_new), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun GroupIcon(color: androidx.compose.ui.graphics.Color) {
    Surface(Modifier.size(44.dp), shape = CircleShape, color = color) {
        Box(contentAlignment = Alignment.Center) { Text("👥", style = MaterialTheme.typography.titleMedium) }
    }
}

@Composable
private fun Section(title: StringResource, count: Int) {
    Text(
        stringResource(title, count).uppercase(),
        Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun Person(person: Person, showTag: Boolean, unread: Boolean, onOpen: (Person) -> Unit, onFavourite: (Person, Boolean) -> Unit) {
    PersonRow(
        person,
        stringResource(if (person.reachable) Res.string.people_status_nearby else Res.string.people_status_away),
        Modifier.clickable { onOpen(person) },
        showTag = showTag,
        dot = true,
    ) {
        if (unread) UnreadDot()
        FavouriteStar(person.favourite) { onFavourite(person, it) }
    }
}
