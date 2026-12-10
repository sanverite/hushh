package app.hushh

import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.material3.FilledIconButton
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.hushh.mesh.NearbyFeed
import app.hushh.mesh.NearbyMessage
import hushh.shared.generated.resources.Res
import hushh.shared.generated.resources.nearby_composer_hint
import hushh.shared.generated.resources.nearby_keep_open
import hushh.shared.generated.resources.nearby_keep_open_dismiss
import hushh.shared.generated.resources.nearby_searching_body
import hushh.shared.generated.resources.nearby_searching_title
import hushh.shared.generated.resources.nearby_send
import hushh.shared.generated.resources.nearby_undiscoverable
import hushh.shared.generated.resources.nearby_undiscoverable_reason
import hushh.shared.generated.resources.nearby_undiscoverable_why
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Instant

@Composable
fun NearbyScreen(
    messages: List<NearbyMessage>,
    discoverable: Boolean,
    keepOpenHint: Boolean,
    onDismissKeepOpen: () -> Unit,
    onSend: (String) -> Unit,
) {
    Column {
        if (!discoverable) UndiscoverableBanner()
        if (keepOpenHint) KeepOpenBanner(onDismissKeepOpen)
        if (messages.isEmpty()) {
            EmptyState(Res.string.nearby_searching_title, Res.string.nearby_searching_body, Modifier.weight(1f))
        } else {
            val listState = rememberLazyListState()
            LaunchedEffect(messages.size) { listState.animateScrollToItem(messages.lastIndex) }
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                state = listState,
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(messages) { MessageBubble(it) }
            }
        }
        Composer(onSend)
    }
}

/** iPhone only: iOS relays less with the app in the background. */
@Composable
private fun KeepOpenBanner(onDismiss: () -> Unit) {
    Surface(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Row(Modifier.padding(12.dp)) {
            Icon(Icons.Outlined.Info, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
            Spacer(Modifier.size(10.dp))
            Column {
                Text(stringResource(Res.string.nearby_keep_open), style = MaterialTheme.typography.bodyMedium)
                Text(
                    stringResource(Res.string.nearby_keep_open_dismiss),
                    Modifier.padding(top = 6.dp).clickable(onClick = onDismiss),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

/** Shown when this phone can't advertise: others can't find it, but it still connects out. */
@Composable
private fun UndiscoverableBanner() {
    val dark = isSystemInDarkTheme()
    val accent = if (dark) Color(0xFFF2B33D) else Color(0xFF8A5A00)
    var why by rememberSaveable { mutableStateOf(false) }
    Surface(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp),
        shape = RoundedCornerShape(12.dp),
        color = if (dark) Color(0xFF3D3218) else Color(0xFFFFF1CC),
    ) {
        Row(Modifier.padding(12.dp)) {
            Icon(Icons.Outlined.Warning, contentDescription = null, tint = accent, modifier = Modifier.size(20.dp))
            Spacer(Modifier.size(10.dp))
            Column {
                Text(stringResource(Res.string.nearby_undiscoverable), style = MaterialTheme.typography.bodyMedium)
                if (why) {
                    Text(
                        stringResource(Res.string.nearby_undiscoverable_reason),
                        Modifier.padding(top = 6.dp),
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else {
                    Text(
                        stringResource(Res.string.nearby_undiscoverable_why),
                        Modifier.padding(top = 6.dp).clickable { why = true },
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = accent,
                    )
                }
            }
        }
    }
}

@Composable
private fun MessageBubble(message: NearbyMessage) {
    Box(Modifier.fillMaxWidth(), contentAlignment = if (message.isMine) Alignment.CenterEnd else Alignment.CenterStart) {
        Surface(
            Modifier.widthIn(max = 280.dp),
            shape = RoundedCornerShape(16.dp),
            color = if (message.isMine) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                if (!message.isMine) {
                    Text(
                        message.nickname,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Text(message.text, style = MaterialTheme.typography.bodyLarge)
                Text(
                    timeOf(message.timestamp),
                    Modifier.align(Alignment.End),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun Composer(onSend: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    val send = {
        onSend(text.trim())
        text = ""
    }
    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
        TextField(
            value = text,
            onValueChange = { if (it.length <= NearbyFeed.MAX_MESSAGE_LENGTH) text = it },
            modifier = Modifier.weight(1f),
            placeholder = { Text(stringResource(Res.string.nearby_composer_hint)) },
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

private fun timeOf(epochMillis: Long): String {
    val time = Instant.fromEpochMilliseconds(epochMillis).toLocalDateTime(TimeZone.currentSystemDefault())
    return "${time.hour.toString().padStart(2, '0')}:${time.minute.toString().padStart(2, '0')}"
}
