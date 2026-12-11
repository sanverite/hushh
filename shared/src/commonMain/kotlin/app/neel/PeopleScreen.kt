package app.neel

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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.graphics.Color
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
import app.neel.identity.Fingerprint
import app.neel.messaging.Person
import neel.shared.generated.resources.ic_people
import neel.shared.generated.resources.ic_plus
import neel.shared.generated.resources.Res
import neel.shared.generated.resources.group_new
import neel.shared.generated.resources.groups_section
import neel.shared.generated.resources.people_empty_body
import neel.shared.generated.resources.people_empty_title
import neel.shared.generated.resources.people_favourite
import neel.shared.generated.resources.people_section_away
import neel.shared.generated.resources.people_section_nearby
import neel.shared.generated.resources.people_status_away
import neel.shared.generated.resources.people_status_nearby
import neel.shared.generated.resources.people_unfavourite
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
        EmptyState(Res.string.people_empty_title, Res.string.people_empty_body, icon = Res.drawable.ic_people)
        return
    }
    val (reachable, away) = people.partition { it.reachable }
    // Over everyone listed, away too, so two people sharing a Nickname are never drawn alike.
    val shared = people.groupBy { it.nickname }.filterValues { it.size > 1 }.keys
    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
        item { SectionHeader(stringResource(Res.string.groups_section, groups.size), first = true) }
        itemsIndexed(groups, key = { _, it -> "group-" + it.id }) { i, row -> GroupItem(row, first = i == 0, onOpenGroup) }
        item { NewGroupItem(first = groups.isEmpty(), onNewGroup) }
        for ((title, list) in listOf(Res.string.people_section_nearby to reachable, Res.string.people_section_away to away)) {
            if (list.isEmpty()) continue
            item { SectionHeader(stringResource(title, list.size)) }
            itemsIndexed(list, key = { _, it -> it.fingerprint.hex }) { i, person ->
                Person(person, person.nickname in shared, person.fingerprint in unread, i == 0, i == list.lastIndex, onOpen, onFavourite)
            }
        }
    }
}

@Composable
private fun GroupItem(row: GroupRow, first: Boolean, onOpen: (GroupRow) -> Unit) {
    ListRow(
        row.name,
        subtitle = row.detail,
        subtitleColor = if (row.invite) MaterialTheme.colorScheme.primary else Color.Unspecified,
        first = first,
        last = false,
        onClick = { onOpen(row) },
        lead = { GroupIcon() },
    ) {
        if (row.dot) UnreadDot()
        Chevron()
    }
}

@Composable
private fun NewGroupItem(first: Boolean, onNewGroup: () -> Unit) {
    ListRow(
        stringResource(Res.string.group_new),
        first = first,
        titleColor = MaterialTheme.colorScheme.primary,
        onClick = onNewGroup,
        lead = { Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) { NeelIcon(Res.drawable.ic_plus, MaterialTheme.colorScheme.primary) } },
    )
}

@Composable
private fun GroupIcon() {
    Box(Modifier.size(40.dp).background(MaterialTheme.colorScheme.secondaryContainer, CircleShape), contentAlignment = Alignment.Center) {
        NeelIcon(Res.drawable.ic_people, MaterialTheme.colorScheme.primary, 22.dp)
    }
}

/** Someone away is drawn faded. */
@Composable
private fun Person(person: Person, showTag: Boolean, unread: Boolean, first: Boolean, last: Boolean, onOpen: (Person) -> Unit, onFavourite: (Person, Boolean) -> Unit) {
    ListRow(
        person.nickname,
        Modifier.alpha(if (person.reachable) 1f else 0.55f),
        subtitle = stringResource(if (person.reachable) Res.string.people_status_nearby else Res.string.people_status_away),
        first = first,
        last = last,
        tag = if (showTag) person.tag else null,
        verified = person.verified,
        onClick = { onOpen(person) },
        lead = { Avatar(person.nickname) },
    ) {
        if (unread) UnreadDot()
        FavouriteStar(person.favourite) { onFavourite(person, it) }
    }
}
