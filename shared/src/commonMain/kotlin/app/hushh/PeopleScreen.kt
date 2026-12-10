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
import app.hushh.messaging.Person
import hushh.shared.generated.resources.Res
import hushh.shared.generated.resources.people_empty_body
import hushh.shared.generated.resources.people_empty_title
import hushh.shared.generated.resources.people_favourite
import hushh.shared.generated.resources.people_section_favourites
import hushh.shared.generated.resources.people_section_nearby
import hushh.shared.generated.resources.people_status_away
import hushh.shared.generated.resources.people_status_nearby
import hushh.shared.generated.resources.people_unfavourite
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** People: everyone reachable now, then Favourites who are away, greyed. */
@Composable
fun PeopleScreen(people: List<Person>, onOpen: (Person) -> Unit, onFavourite: (Person, Boolean) -> Unit) {
    if (people.isEmpty()) {
        EmptyState(Res.string.people_empty_title, Res.string.people_empty_body)
        return
    }
    val (reachable, away) = people.partition { it.reachable }
    val shared = reachable.groupBy { it.nickname }.filterValues { it.size > 1 }.keys
    LazyColumn {
        if (reachable.isNotEmpty()) {
            item { Section(Res.string.people_section_nearby, reachable.size) }
            items(reachable, key = { it.fingerprint.hex }) { PersonRow(it, it.nickname in shared, onOpen, onFavourite) }
        }
        if (away.isNotEmpty()) {
            item { Section(Res.string.people_section_favourites, away.size) }
            items(away, key = { it.fingerprint.hex }) { PersonRow(it, false, onOpen, onFavourite) }
        }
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
private fun PersonRow(person: Person, showTag: Boolean, onOpen: (Person) -> Unit, onFavourite: (Person, Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onOpen(person) }.padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(Modifier.weight(1f).alpha(if (person.reachable) 1f else 0.5f), verticalAlignment = Alignment.CenterVertically) {
            Surface(Modifier.size(44.dp), shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Box(contentAlignment = Alignment.Center) {
                    Text(person.nickname.take(1).uppercase(), style = MaterialTheme.typography.titleMedium)
                }
            }
            Spacer(Modifier.width(14.dp))
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(person.nickname, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    if (showTag) {
                        Text(
                            person.tag,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (person.verified) {
                        Spacer(Modifier.width(6.dp))
                        Shield(16.dp, MaterialTheme.colorScheme.primary)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val dot = if (person.reachable) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                    Box(Modifier.size(6.dp).background(dot, CircleShape))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        stringResource(if (person.reachable) Res.string.people_status_nearby else Res.string.people_status_away),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        val label = stringResource(if (person.favourite) Res.string.people_unfavourite else Res.string.people_favourite)
        IconButton(onClick = { onFavourite(person, !person.favourite) }, Modifier.semantics { contentDescription = label }) {
            Text(
                if (person.favourite) "★" else "☆",
                style = MaterialTheme.typography.titleLarge,
                color = if (person.favourite) WarningText else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
