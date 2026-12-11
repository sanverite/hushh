package app.neel

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.neel.messaging.Messaging
import app.neel.messaging.Status
import neel.shared.generated.resources.Res
import neel.shared.generated.resources.ic_arrow_back
import neel.shared.generated.resources.ic_arrow_up
import neel.shared.generated.resources.ic_back
import neel.shared.generated.resources.app_name
import neel.shared.generated.resources.banner_now
import neel.shared.generated.resources.logo_mark
import neel.shared.generated.resources.ic_chevron
import neel.shared.generated.resources.ic_clock
import neel.shared.generated.resources.ic_close
import neel.shared.generated.resources.ic_info
import neel.shared.generated.resources.ic_send
import neel.shared.generated.resources.ic_shield
import neel.shared.generated.resources.ic_star
import neel.shared.generated.resources.ic_star_filled
import neel.shared.generated.resources.ic_warning
import neel.shared.generated.resources.nearby_bytes_left
import neel.shared.generated.resources.nearby_composer_hint
import neel.shared.generated.resources.nearby_send
import neel.shared.generated.resources.people_favourite
import neel.shared.generated.resources.people_unfavourite
import neel.shared.generated.resources.status_delivered
import neel.shared.generated.resources.status_not_sent
import neel.shared.generated.resources.status_read
import neel.shared.generated.resources.thread_back
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

/*
 * The pieces every screen shares (design/neel.figcraft, #112). Neel's own look is the same on both
 * platforms: grouped cards, bubbles, the composer, the teal accent and red only for danger. The
 * system parts follow [isIos]: iOS's back chevron, centred titles, chevrons and switch; Android's
 * arrow, start-aligned titles, segmented buttons and switch. Touch targets are at least 44 pt / 48 dp.
 */

/** Whether the app is in its dark theme, which Settings may set apart from the phone's. */
@Composable
internal fun isDark() = MaterialTheme.colorScheme.background.luminance() < 0.5f

/** Warnings: amber text and icons. */
internal val WarningText @Composable get() = MaterialTheme.colorScheme.tertiary

/** One of the design's icons, tinted. */
@Composable
internal fun NeelIcon(icon: DrawableResource, tint: Color = LocalContentColor.current, size: Dp = 24.dp, contentDescription: String? = null, modifier: Modifier = Modifier) =
    Icon(painterResource(icon), contentDescription, modifier.size(size), tint = tint)

/** Above a group of rows: iOS's grey capitals, Android's accent label. */
@Composable
internal fun SectionHeader(text: String, first: Boolean = false) {
    if (isIos) {
        Text(
            text.uppercase(),
            Modifier.padding(start = 32.dp, end = 32.dp, top = if (first) 14.dp else 22.dp, bottom = 7.dp),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    } else {
        Text(
            text,
            Modifier.padding(start = 32.dp, end = 32.dp, top = if (first) 8.dp else 20.dp, bottom = 8.dp),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

/** Grey text under a group of rows. */
@Composable
internal fun ListFooter(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier.fillMaxWidth().padding(start = 32.dp, end = 32.dp, top = 7.dp),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** What leads a row: iOS's coloured tile, Android's plain icon. [color] is the tile, or the icon on Android. */
@Composable
internal fun LeadIcon(icon: DrawableResource, color: Color? = null) {
    if (isIos) {
        Box(
            Modifier.size(29.dp).background(color ?: MaterialTheme.colorScheme.primary, RoundedCornerShape(7.dp)),
            contentAlignment = Alignment.Center,
        ) { NeelIcon(icon, Color.White, 19.dp) }
    } else {
        NeelIcon(icon, color ?: MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** iOS's chevron after a row that opens something; Android shows none. */
@Composable
internal fun Chevron() {
    if (isIos) NeelIcon(Res.drawable.ic_chevron, MaterialTheme.colorScheme.outlineVariant, 20.dp)
}

/**
 * A row of a grouped card. Rows of one card sit one after another, the [first] and [last] rounding
 * the card's corners, with an inset divider between them. [tag] and [verified] follow the title.
 */
@Composable
internal fun ListRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    first: Boolean = true,
    last: Boolean = true,
    tag: String? = null,
    verified: Boolean = false,
    titleColor: Color = Color.Unspecified,
    subtitleColor: Color = Color.Unspecified,
    centered: Boolean = false,
    onClick: (() -> Unit)? = null,
    lead: (@Composable () -> Unit)? = null,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val radius = if (isIos) 10.dp else 16.dp
    val top = if (first) radius else 0.dp
    val bottom = if (last) radius else 0.dp
    val divider = MaterialTheme.colorScheme.outlineVariant
    val hairline = if (isIos) 0.5.dp else 1.dp
    Row(
        modifier.padding(horizontal = 16.dp).fillMaxWidth()
            .clip(RoundedCornerShape(top, top, bottom, bottom))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(start = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (lead != null) {
            lead()
            Spacer(Modifier.width(if (isIos) 12.dp else 16.dp))
        }
        Row(
            Modifier.weight(1f)
                .heightIn(min = if (isIos) (if (subtitle != null) 60.dp else 44.dp) else (if (subtitle != null) 72.dp else 56.dp))
                .drawBehind {
                    if (!last) drawLine(divider, Offset(0f, size.height - hairline.toPx() / 2), Offset(size.width, size.height - hairline.toPx() / 2), hairline.toPx())
                }
                .padding(end = 16.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = if (centered) Arrangement.Center else Arrangement.Start,
        ) {
            Column(if (centered) Modifier else Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        title,
                        style = if (lead == null && subtitle == null) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.titleMedium,
                        color = titleColor,
                        fontWeight = if (subtitle == null) FontWeight.Normal else null,
                    )
                    if (tag != null) NicknameTag(tag)
                    if (verified) VerifiedBadge()
                }
                if (subtitle != null) {
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (subtitleColor == Color.Unspecified) MaterialTheme.colorScheme.onSurfaceVariant else subtitleColor,
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), content = trailing)
        }
    }
}

/** A short accent action at the end of a row, as Allow or Join. */
@Composable
internal fun PillButton(text: String, onClick: () -> Unit) {
    Box(
        Modifier.heightIn(min = 44.dp).clickable(onClick = onClick, role = Role.Button),
        contentAlignment = Alignment.Center,
    ) {
        Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
            Text(
                text,
                Modifier.padding(horizontal = if (isIos) 12.dp else 16.dp, vertical = if (isIos) 5.dp else 8.dp),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

/** An accent or red word at the end of a row, as Fix or Remove. */
@Composable
internal fun RowAction(text: String, color: Color, onClick: () -> Unit) {
    Box(Modifier.heightIn(min = 44.dp).clickable(onClick = onClick, role = Role.Button).padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.titleSmall, color = color)
    }
}

enum class BannerKind { Info, Warning, Danger }

/** A rounded note at the top of a screen's content, with an optional action at its end. */
@Composable
internal fun Banner(kind: BannerKind, text: String, modifier: Modifier = Modifier, action: String? = null, onAction: () -> Unit = {}) {
    val colors = MaterialTheme.colorScheme
    val (background, accent, icon) = when (kind) {
        BannerKind.Info -> Triple(colors.secondaryContainer, colors.primary, Res.drawable.ic_info)
        BannerKind.Warning -> Triple(colors.tertiaryContainer, colors.tertiary, Res.drawable.ic_shield)
        BannerKind.Danger -> Triple(colors.errorContainer, colors.error, Res.drawable.ic_warning)
    }
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(if (isIos) 12.dp else 16.dp), color = background) {
        Row(Modifier.padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = if (action == null) 12.dp else 0.dp)) {
            NeelIcon(icon, accent, 20.dp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(text, style = MaterialTheme.typography.bodyMedium)
                if (action != null) {
                    Box(Modifier.heightIn(min = 36.dp).clickable(onClick = onAction, role = Role.Button), contentAlignment = Alignment.CenterStart) {
                        Text(action, style = MaterialTheme.typography.titleSmall, color = accent)
                    }
                }
            }
        }
    }
}

/** A bottom sheet: iOS's smaller corner radius, Android's own. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Sheet(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    if (isIos) {
        ModalBottomSheet(onDismissRequest = onDismiss, shape = RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp), containerColor = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 32.dp), content = content)
        }
    } else {
        ModalBottomSheet(onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 32.dp), content = content)
        }
    }
}

private val ButtonShape @Composable get() = RoundedCornerShape(if (isIos) 14.dp else 24.dp)

/** The one main action on a screen, full width. [muted] greys it while it isn't ready yet. */
@Composable
internal fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, muted: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Button(
        onClick,
        modifier.fillMaxWidth().heightIn(min = if (isIos) 50.dp else 48.dp),
        enabled = enabled,
        shape = ButtonShape,
        colors = if (muted) ButtonDefaults.buttonColors(colors.surfaceContainerHigh, colors.onSurfaceVariant) else ButtonDefaults.buttonColors(),
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
    }
}

/** A second action: accent text, no fill, as Decline or Done. */
@Composable
internal fun SecondaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary) {
    TextButton(onClick, modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(text, style = MaterialTheme.typography.labelLarge, color = color, textAlign = TextAlign.Center)
    }
}

/** On or off: iOS's switch, Android's own. */
@Composable
internal fun Toggle(checked: Boolean, onCheckedChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    if (isIos) {
        Box(
            modifier.size(51.dp, 31.dp).clip(CircleShape)
                .background(if (checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh)
                .clickable(role = Role.Switch) { onCheckedChange(!checked) }
                .padding(2.dp),
            contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart,
        ) { Box(Modifier.size(27.dp).shadow(2.dp, CircleShape).background(Color.White, CircleShape)) }
    } else {
        Switch(checked, onCheckedChange, modifier, colors = SwitchDefaults.colors(checkedTrackColor = MaterialTheme.colorScheme.primary))
    }
}

/** Two or three choices side by side, one selected: iOS's segmented control, Android's segmented buttons. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun <T> SegmentedPicker(options: List<T>, selected: T, label: @Composable (T) -> String, modifier: Modifier = Modifier, onSelect: (T) -> Unit) {
    if (!isIos) {
        SingleChoiceSegmentedButtonRow(modifier.fillMaxWidth()) {
            options.forEachIndexed { i, option ->
                SegmentedButton(option == selected, { onSelect(option) }, SegmentedButtonDefaults.itemShape(i, options.size)) { Text(label(option)) }
            }
        }
        return
    }
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(9.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(Modifier.padding(2.dp)) {
            for (option in options) {
                val on = option == selected
                Box(
                    Modifier.weight(1f).heightIn(min = 32.dp).clip(RoundedCornerShape(7.dp))
                        .background(if (on) MaterialTheme.colorScheme.surfaceContainer else Color.Transparent)
                        .clickable(role = Role.Tab) { onSelect(option) }
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(label(option), style = MaterialTheme.typography.labelMedium, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium, textAlign = TextAlign.Center)
                }
            }
        }
    }
}

/** A round picture for an empty or result screen: an [icon] on a soft circle. */
@Composable
internal fun ArtCircle(icon: DrawableResource, tint: Color = MaterialTheme.colorScheme.primary, background: Color = MaterialTheme.colorScheme.secondaryContainer) {
    Box(Modifier.size(88.dp).background(background, CircleShape), contentAlignment = Alignment.Center) { NeelIcon(icon, tint, 40.dp) }
}

/** A screen's centred message: a picture, a title, a line under it, and any [actions]. */
@Composable
internal fun CenterState(title: String, body: String, modifier: Modifier = Modifier, art: (@Composable () -> Unit)? = null, actions: @Composable ColumnScope.() -> Unit = {}) {
    Column(
        modifier.fillMaxSize().padding(horizontal = 36.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (art != null) {
            art()
            Spacer(Modifier.height(16.dp))
        }
        Text(title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        Spacer(Modifier.height(20.dp))
        actions()
    }
}

/** What a screen shows with nothing in it yet. */
@Composable
internal fun EmptyState(title: StringResource, body: StringResource, modifier: Modifier = Modifier, icon: DrawableResource? = null) =
    CenterState(stringResource(title), stringResource(body), modifier, art = icon?.let { { ArtCircle(it) } })

/** A person's initial in a circle: never a photo. */
@Composable
internal fun Avatar(nickname: String, size: Int = 40) {
    Box(Modifier.size(size.dp).background(MaterialTheme.colorScheme.secondaryContainer, CircleShape), contentAlignment = Alignment.Center) {
        Text(
            nickname.take(1).uppercase(),
            style = MaterialTheme.typography.titleMedium.copy(fontSize = MaterialTheme.typography.titleMedium.fontSize * (size / 40f)),
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

/** The Verified mark after a Nickname. */
@Composable
internal fun VerifiedBadge() {
    Text(" ✓", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
}

/** The tag after a Nickname two people share, as "#3f9a". */
@Composable
internal fun NicknameTag(tag: String) {
    Text(" $tag", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Normal, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** The Favourite star, a 48 dp button: filled accent when on. */
@Composable
internal fun FavouriteStar(favourite: Boolean, onChange: (Boolean) -> Unit) {
    val label = stringResource(if (favourite) Res.string.people_unfavourite else Res.string.people_favourite)
    IconButton(onClick = { onChange(!favourite) }, Modifier.semantics { contentDescription = label }) {
        NeelIcon(
            if (favourite) Res.drawable.ic_star_filled else Res.drawable.ic_star,
            if (favourite) MaterialTheme.colorScheme.primary else if (isIos) MaterialTheme.colorScheme.outlineVariant else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** A dot for something unread. */
@Composable
internal fun UnreadDot() = Box(Modifier.size(10.dp).background(MaterialTheme.colorScheme.primary, CircleShape))

/**
 * A message: own on the right in the accent colour, others' on the left with who sent it above.
 * [bubbleModifier] goes on the bubble itself, as a long-press.
 */
@Composable
internal fun MessageBubble(mine: Boolean, text: String, modifier: Modifier = Modifier, author: String? = null, pending: Boolean = false, bubbleModifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(), horizontalAlignment = if (mine) Alignment.End else Alignment.Start) {
        if (!mine && author != null) {
            Text(author, Modifier.padding(start = 12.dp, bottom = 3.dp), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Normal, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val colors = MaterialTheme.colorScheme
        Surface(
            bubbleModifier.widthIn(max = 280.dp),
            shape = RoundedCornerShape(if (isIos) 18.dp else 20.dp),
            // Not sent yet: the soft accent, so it reads as waiting.
            color = when {
                mine && pending -> colors.secondaryContainer
                mine -> colors.primary
                else -> colors.surfaceContainerHigh
            },
        ) {
            Text(
                text,
                Modifier.padding(horizontal = if (isIos) 12.dp else 14.dp, vertical = if (isIos) 8.dp else 10.dp),
                style = MaterialTheme.typography.bodyLarge,
                color = if (mine && !pending) colors.onPrimary else colors.onSurface,
            )
        }
    }
}

/** Under an own Direct Message: "Read 18:46", or why it is still waiting. Red when not sent. */
@Composable
internal fun DeliveryLine(status: Status, time: String, note: String? = null) {
    val color = if (status == Status.NotSent) Danger else MaterialTheme.colorScheme.onSurfaceVariant
    Row(Modifier.fillMaxWidth().padding(top = 3.dp, end = 4.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
        if (note != null) {
            NeelIcon(Res.drawable.ic_clock, color, 13.dp)
            Spacer(Modifier.width(4.dp))
            Text(note, style = MaterialTheme.typography.labelSmall, color = color)
        } else {
            val label = when (status) {
                Status.Read -> Res.string.status_read
                Status.NotSent -> Res.string.status_not_sent
                else -> Res.string.status_delivered
            }
            Text("${stringResource(label)} $time", style = MaterialTheme.typography.labelSmall, color = color)
        }
    }
}

/** A grey line centred in a conversation: a time, or the encryption note. */
@Composable
internal fun Caption(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier.fillMaxWidth().padding(vertical = 6.dp, horizontal = 24.dp),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
}

/** Whether a message sent at [at] starts a new stretch, after [before]: the conversation shows its time then. */
internal fun startsStretch(before: Long?, at: Long) = before == null || at - before >= STRETCH_MILLIS

/** Messages closer together than this share one time caption. */
private const val STRETCH_MILLIS = 15 * 60_000L

/**
 * The composer every screen shares: it stops at 255 UTF-8 bytes and, near the end, shows what's left.
 * iOS: an outlined field with the send button inside; Android: a filled field and a round send button.
 */
@Composable
internal fun Composer(onSend: (String) -> Unit, hint: String = stringResource(Res.string.nearby_composer_hint)) {
    var text by rememberSaveable { mutableStateOf("") }
    val colors = MaterialTheme.colorScheme
    val canSend = text.isNotBlank()
    val send = {
        if (canSend) {
            onSend(text.trim())
            text = ""
        }
    }
    val left = Messaging.bytesLeft(text)
    val sendLabel = stringResource(Res.string.nearby_send)
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = if (isIos) 6.dp else 8.dp), verticalAlignment = Alignment.Bottom) {
        BasicTextField(
            value = text,
            onValueChange = { if (Messaging.bytesLeft(it) >= 0) text = it },
            modifier = Modifier.weight(1f),
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
            cursorBrush = SolidColor(colors.primary),
            // Autocorrect learns from what is typed; this text must not outlive a Panic Wipe.
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
            maxLines = 6,
            decorationBox = { field ->
                Row(
                    Modifier.heightIn(min = if (isIos) 36.dp else 48.dp)
                        .then(
                            if (isIos) Modifier.border(1.dp, colors.outlineVariant, RoundedCornerShape(18.dp))
                            else Modifier.background(colors.surfaceContainerHigh, RoundedCornerShape(24.dp)),
                        )
                        .padding(start = if (isIos) 14.dp else 20.dp, end = if (isIos) 4.dp else 16.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    Box(Modifier.weight(1f).padding(vertical = if (isIos) 7.dp else 13.dp)) {
                        if (text.isEmpty()) Text(hint, style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        field()
                    }
                    if (left <= BYTES_LEFT_SHOWN) {
                        Text(
                            stringResource(Res.string.nearby_bytes_left, left),
                            Modifier.padding(start = 8.dp, bottom = if (isIos) 10.dp else 15.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = WarningText,
                        )
                    }
                    if (isIos) {
                        Box(
                            Modifier.padding(start = 6.dp, bottom = 4.dp).size(28.dp).alpha(if (canSend) 1f else 0.4f)
                                .background(colors.primary, CircleShape)
                                .clickable(enabled = canSend, role = Role.Button, onClick = send)
                                .semantics { contentDescription = sendLabel },
                            contentAlignment = Alignment.Center,
                        ) { NeelIcon(Res.drawable.ic_arrow_up, colors.onPrimary, 18.dp) }
                    }
                }
            },
        )
        if (!isIos) {
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier.size(48.dp).alpha(if (canSend) 1f else 0.4f).background(colors.primary, CircleShape)
                    .clickable(enabled = canSend, role = Role.Button, onClick = send)
                    .semantics { contentDescription = sendLabel },
                contentAlignment = Alignment.Center,
            ) { NeelIcon(Res.drawable.ic_send, colors.onPrimary) }
        }
    }
}

/** The counter shows once this few bytes are left. */
private const val BYTES_LEFT_SHOWN = 40

/**
 * A pushed screen's bar. iOS: the back chevron (or a [cancel] word) and a centred title; Android:
 * the back arrow (or ✕ for [cancel]) and the title at the start. [action] is a word at the end, as
 * Create; [trailing] an icon there instead.
 */
@Composable
internal fun BackBar(
    title: String,
    onBack: () -> Unit,
    cancel: String? = null,
    action: String? = null,
    actionEnabled: Boolean = true,
    onAction: () -> Unit = {},
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val backLabel = stringResource(Res.string.thread_back)
    val colors = MaterialTheme.colorScheme
    @Composable
    fun Action() {
        if (action != null) {
            TextButton(onAction, enabled = actionEnabled) {
                Text(action, style = MaterialTheme.typography.labelLarge, color = if (actionEnabled) colors.primary else colors.onSurfaceVariant)
            }
        }
    }
    if (isIos) {
        Box(Modifier.fillMaxWidth().height(44.dp).padding(horizontal = 4.dp)) {
            Row(Modifier.align(Alignment.CenterStart), verticalAlignment = Alignment.CenterVertically) {
                if (cancel != null) {
                    TextButton(onBack) { Text(cancel, style = MaterialTheme.typography.bodyLarge, color = colors.primary) }
                } else {
                    IconButton(onBack) { NeelIcon(Res.drawable.ic_back, colors.primary, 28.dp, backLabel) }
                }
            }
            Text(title, Modifier.align(Alignment.Center).padding(horizontal = 96.dp), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(Modifier.align(Alignment.CenterEnd), verticalAlignment = Alignment.CenterVertically) {
                Action()
                trailing()
            }
        }
    } else {
        Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onBack) { NeelIcon(if (cancel != null) Res.drawable.ic_close else Res.drawable.ic_arrow_back, colors.onSurface, contentDescription = cancel ?: backLabel) }
            Text(title, Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Action()
            trailing()
        }
    }
}

/**
 * A conversation's bar: who it is with and where they are. iOS: the avatar centred, the name and
 * [subtitle] in one small line under it; Android: back, avatar, then name over [subtitle].
 */
@Composable
internal fun ChatBar(name: String, subtitle: String, onBack: () -> Unit, verified: Boolean = false, actions: @Composable RowScope.() -> Unit = {}) {
    val colors = MaterialTheme.colorScheme
    val backLabel = stringResource(Res.string.thread_back)
    if (isIos) {
        Box(
            Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 4.dp).drawBehind {
                drawLine(colors.outlineVariant, Offset(0f, size.height), Offset(size.width, size.height), 0.5.dp.toPx())
            },
        ) {
            IconButton(onBack, Modifier.align(Alignment.CenterStart)) { NeelIcon(Res.drawable.ic_back, colors.primary, 28.dp, backLabel) }
            Column(Modifier.align(Alignment.Center).padding(horizontal = 96.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Avatar(name, 30)
                Text(
                    "$name${if (verified) " ✓" else ""}",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(subtitle, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Row(Modifier.align(Alignment.CenterEnd), verticalAlignment = Alignment.CenterVertically, content = actions)
        }
    } else {
        Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onBack) { NeelIcon(Res.drawable.ic_arrow_back, colors.onSurface, contentDescription = backLabel) }
            Avatar(name)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (verified) VerifiedBadge()
                }
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1)
            }
            Row(verticalAlignment = Alignment.CenterVertically, content = actions)
        }
    }
}

/**
 * The in-app banner for a new message while Neel is open (#101): who it is from or which Group, never
 * the text. Tapping it opens the chat; swiping it up dismisses it.
 */
@Composable
internal fun MessageBanner(text: String, onOpen: () -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        modifier.fillMaxWidth()
            .pointerInput(Unit) { detectVerticalDragGestures { _, dragAmount -> if (dragAmount < -8) onDismiss() } }
            .clickable(onClick = onOpen),
        shape = RoundedCornerShape(if (isIos) 20.dp else 16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 8.dp,
    ) {
        // As the system's notification looks: the app icon, "Neel" and "now" over who it is from.
        Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(38.dp).background(Color(0xFF0A1715), RoundedCornerShape(9.dp)), contentAlignment = Alignment.Center) {
                Icon(painterResource(Res.drawable.logo_mark), contentDescription = null, Modifier.size(26.dp), tint = Color.Unspecified)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row {
                    Text(stringResource(Res.string.app_name), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(stringResource(Res.string.banner_now), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(text, style = MaterialTheme.typography.titleSmall, maxLines = 2)
            }
        }
    }
}
