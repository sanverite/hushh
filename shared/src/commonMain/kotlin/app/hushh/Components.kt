package app.hushh

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.hushh.messaging.Person
import app.hushh.messaging.Status
import hushh.shared.generated.resources.Res
import hushh.shared.generated.resources.people_favourite
import hushh.shared.generated.resources.people_unfavourite
import hushh.shared.generated.resources.status_delivered
import hushh.shared.generated.resources.status_not_sent
import hushh.shared.generated.resources.status_pending
import hushh.shared.generated.resources.status_read
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/*
 * The pieces every screen shares (design/BRIEF.md "Components to define", #71). One accent colour,
 * the theme's primary; red only for danger. Touch targets are at least 48 dp, and text wraps rather
 * than clips, so Hindi fits.
 */

/** Whether the app is in its dark theme, which Settings may set apart from the phone's. */
@Composable
internal fun isDark() = MaterialTheme.colorScheme.background.luminance() < 0.5f

/** The smallest touch target: 48 dp on Android, above iOS's 44 pt. */
private val TOUCH = 48.dp

enum class BannerKind { Info, Warning, Danger }

/** A rounded note above a screen's content, with an optional action under the text. */
@Composable
internal fun Banner(kind: BannerKind, text: String, modifier: Modifier = Modifier, action: String? = null, onAction: () -> Unit = {}) {
    val dark = isDark()
    val (background, accent) = when (kind) {
        BannerKind.Info -> MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.primary
        BannerKind.Warning -> (if (dark) Color(0xFF3D3218) else Color(0xFFFFF1CC)) to WarningText
        BannerKind.Danger -> Danger.copy(alpha = 0.16f) to Danger
    }
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), color = background) {
        Row(Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = if (action == null) 12.dp else 0.dp)) {
            Icon(
                if (kind == BannerKind.Info) Icons.Outlined.Info else Icons.Outlined.Warning,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(10.dp))
            Column {
                Text(text, style = MaterialTheme.typography.bodyMedium)
                if (action != null) {
                    Box(Modifier.heightIn(min = TOUCH).clickable(onClick = onAction), contentAlignment = Alignment.CenterStart) {
                        Text(action, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = accent)
                    }
                }
            }
        }
    }
}

/** A bottom sheet with the screen's usual side padding. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Sheet(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 32.dp), content = content)
    }
}

private val ButtonShape = RoundedCornerShape(16.dp)

/** The one main action on a screen, full width. */
@Composable
internal fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Button(onClick, modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = enabled, shape = ButtonShape) {
        Text(text, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
    }
}

@Composable
internal fun SecondaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    OutlinedButton(onClick, modifier.fillMaxWidth().heightIn(min = 52.dp), shape = ButtonShape) {
        Text(text, textAlign = TextAlign.Center)
    }
}

/** Panic Wipe, Leave Group: red, the only red on screen. */
@Composable
internal fun DangerButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Button(
        onClick,
        modifier.fillMaxWidth().heightIn(min = 52.dp),
        shape = ButtonShape,
        colors = ButtonDefaults.buttonColors(containerColor = Danger.copy(alpha = 0.16f), contentColor = Danger),
    ) {
        Text(text, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
    }
}

/** On or off, in the accent colour. */
@Composable
internal fun Toggle(checked: Boolean, onCheckedChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    Switch(
        checked,
        onCheckedChange,
        modifier,
        colors = SwitchDefaults.colors(checkedTrackColor = MaterialTheme.colorScheme.primary),
    )
}

/** Two or three choices side by side, one selected. */
@Composable
internal fun <T> SegmentedPicker(options: List<T>, selected: T, label: @Composable (T) -> String, modifier: Modifier = Modifier, onSelect: (T) -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(Modifier.padding(4.dp)) {
            for (option in options) {
                val on = option == selected
                Box(
                    Modifier.weight(1f).heightIn(min = TOUCH).clip(RoundedCornerShape(10.dp))
                        .background(if (on) MaterialTheme.colorScheme.background else Color.Transparent)
                        .clickable { onSelect(option) }
                        .padding(horizontal = 6.dp, vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label(option),
                        fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (on) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

/** What a screen shows with nothing in it yet. */
@Composable
internal fun EmptyState(title: StringResource, body: StringResource, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(title), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Spacer(Modifier.size(8.dp))
        Text(
            stringResource(body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

/** A person's initial in a circle: never a photo. */
@Composable
internal fun Avatar(nickname: String, size: Int = 44) {
    Surface(Modifier.size(size.dp), shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Box(contentAlignment = Alignment.Center) {
            Text(nickname.take(1).uppercase(), style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
internal fun VerifiedBadge() = Shield(16.dp, MaterialTheme.colorScheme.primary)

/** The tag after a Nickname two people share, as "#3f9a". */
@Composable
internal fun NicknameTag(tag: String) {
    Text(" $tag", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** The Favourite star, a 48 dp button. */
@Composable
internal fun FavouriteStar(favourite: Boolean, onChange: (Boolean) -> Unit) {
    val label = stringResource(if (favourite) Res.string.people_unfavourite else Res.string.people_favourite)
    IconButton(onClick = { onChange(!favourite) }, Modifier.semantics { contentDescription = label }) {
        Text(
            if (favourite) "★" else "☆",
            style = MaterialTheme.typography.titleLarge,
            color = if (favourite) WarningText else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * A person in a list: initial, Nickname with its tag and Verified badge, and a [status] line. Someone
 * [dim] (away) is drawn faded. [trailing] is a star, a checkbox or a Remove button.
 */
@Composable
internal fun PersonRow(
    person: Person,
    status: String,
    modifier: Modifier = Modifier,
    showTag: Boolean = false,
    dim: Boolean = !person.reachable,
    dot: Boolean = false,
    trailing: @Composable () -> Unit = {},
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(Modifier.weight(1f).alpha(if (dim) 0.5f else 1f), verticalAlignment = Alignment.CenterVertically) {
            Avatar(person.nickname)
            Spacer(Modifier.width(14.dp))
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(person.nickname, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    if (showTag) NicknameTag(person.tag)
                    if (person.verified) {
                        Spacer(Modifier.width(6.dp))
                        VerifiedBadge()
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (dot) {
                        val colour = if (person.reachable) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                        Box(Modifier.size(6.dp).background(colour, CircleShape))
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        trailing()
    }
}

/**
 * A message: own on the right in the accent tint, others' on the left with the sender's Nickname
 * (and [tag], when two share it). [note] sits before the time, as "Will send when they're nearby";
 * [status] adds the mark after it, for own Direct Messages.
 */
@Composable
internal fun MessageBubble(
    mine: Boolean,
    text: String,
    time: String,
    modifier: Modifier = Modifier,
    nickname: String? = null,
    tag: String? = null,
    status: Status? = null,
    note: String? = null,
) {
    Box(Modifier.fillMaxWidth(), contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart) {
        Surface(
            modifier.widthIn(max = 280.dp),
            shape = RoundedCornerShape(16.dp),
            color = if (mine) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                if (!mine && nickname != null) {
                    Row {
                        Text(nickname, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                        if (tag != null) NicknameTag(tag)
                    }
                }
                Text(text, style = MaterialTheme.typography.bodyLarge)
                Row(Modifier.align(Alignment.End), verticalAlignment = Alignment.CenterVertically) {
                    val muted = MaterialTheme.colorScheme.onSurfaceVariant
                    if (note != null) {
                        Text(
                            "$note  ",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (status == Status.NotSent) Danger else muted,
                        )
                    }
                    Text(time, style = MaterialTheme.typography.labelSmall, color = muted)
                    if (status != null) {
                        Spacer(Modifier.width(4.dp))
                        StatusIcon(status)
                    }
                }
            }
        }
    }
}

/** Pending (a clock), delivered (a tick), read (two ticks in the accent colour), not sent (red). */
@Composable
internal fun StatusIcon(status: Status) {
    val colour = when (status) {
        Status.Read -> MaterialTheme.colorScheme.primary
        Status.NotSent -> Danger
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val label = stringResource(
        when (status) {
            Status.Pending -> Res.string.status_pending
            Status.Delivered -> Res.string.status_delivered
            Status.Read -> Res.string.status_read
            Status.NotSent -> Res.string.status_not_sent
        },
    )
    Canvas(Modifier.size(14.dp).semantics { contentDescription = label }) {
        val w = size.width
        val stroke = Stroke(w * 0.11f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun tick(dx: Float) = Path().apply {
            moveTo(w * (0.08f + dx), w * 0.52f)
            lineTo(w * (0.3f + dx), w * 0.74f)
            lineTo(w * (0.72f + dx), w * 0.3f)
        }
        when (status) {
            Status.Pending -> {
                drawCircle(colour, w * 0.42f, style = stroke)
                drawPath(Path().apply { moveTo(w * 0.5f, w * 0.26f); lineTo(w * 0.5f, w * 0.5f); lineTo(w * 0.66f, w * 0.62f) }, colour, style = stroke)
            }
            Status.Delivered -> drawPath(tick(0.06f), colour, style = stroke)
            Status.Read -> {
                drawPath(tick(-0.06f), colour, style = stroke)
                drawPath(tick(0.22f), colour, style = stroke)
            }
            Status.NotSent -> {
                drawCircle(colour, w * 0.42f, style = stroke)
                drawLine(colour, Offset(w * 0.5f, w * 0.28f), Offset(w * 0.5f, w * 0.56f), stroke.width, StrokeCap.Round)
                drawCircle(colour, stroke.width * 0.6f, Offset(w * 0.5f, w * 0.72f))
            }
        }
    }
}

/**
 * The in-app banner for a new message while hushh is open (#101): who it is from or which Group, never
 * the text. Tapping it opens the chat; swiping it up dismisses it.
 */
@Composable
internal fun MessageBanner(text: String, onOpen: () -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        modifier.fillMaxWidth()
            .pointerInput(Unit) { detectVerticalDragGestures { _, dragAmount -> if (dragAmount < -8) onDismiss() } }
            .clickable(onClick = onOpen),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 6.dp,
    ) {
        Row(Modifier.heightIn(min = TOUCH).padding(start = 10.dp, end = 12.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(Modifier.size(36.dp), shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Email, contentDescription = null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                }
            }
            Spacer(Modifier.width(12.dp))
            Text(text, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 2)
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
