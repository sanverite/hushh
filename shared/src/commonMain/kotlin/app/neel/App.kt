package app.neel

import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.foundation.interaction.MutableInteractionSource
import neel.shared.generated.resources.nearby_looking
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.height
import neel.shared.generated.resources.ic_qr
import neel.shared.generated.resources.ic_plus
import neel.shared.generated.resources.ic_chat
import neel.shared.generated.resources.ic_people
import neel.shared.generated.resources.ic_settings
import neel.shared.generated.resources.settings_verify
import neel.shared.generated.resources.group_new
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import app.neel.messaging.Appearance
import app.neel.messaging.Chat
import app.neel.messaging.Language
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import app.neel.store.Keystore
import app.neel.identity.Fingerprint
import com.ionspin.kotlin.crypto.LibsodiumInitializer
import kotlinx.coroutines.CoroutineDispatcher
import app.neel.identity.Group
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import app.neel.messaging.MessagingState
import app.neel.mesh.toHex
import kotlinx.coroutines.delay
import androidx.compose.ui.zIndex
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import neel.shared.generated.resources.banner_direct
import neel.shared.generated.resources.banner_group
import neel.shared.generated.resources.banner_invite
import kotlin.time.Clock
import neel.shared.generated.resources.Res
import neel.shared.generated.resources.logo_mark
import neel.shared.generated.resources.group_invited
import neel.shared.generated.resources.group_members
import neel.shared.generated.resources.nearby_count
import neel.shared.generated.resources.bluetooth_off
import neel.shared.generated.resources.notification_direct
import neel.shared.generated.resources.notification_group
import neel.shared.generated.resources.notification_invite
import neel.shared.generated.resources.panic_erasing_body
import neel.shared.generated.resources.panic_erasing_title
import neel.shared.generated.resources.panic_hold_body
import neel.shared.generated.resources.panic_hold_title
import neel.shared.generated.resources.tab_nearby
import neel.shared.generated.resources.tab_people
import neel.shared.generated.resources.tab_settings
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

/** Red is only for Panic Wipe and other danger. */
internal val Danger @Composable get() = MaterialTheme.colorScheme.error

/*
 * The design's Theme colours (design/neel.figcraft): bg, surface (cards and bars), surface2 (bubbles,
 * fields), border, text, textMuted, accent and accentSoft, danger, warning. Warning is tertiary.
 */
private val DarkColors = darkColorScheme(
    primary = Color(0xFF3DD9C1),
    onPrimary = Color(0xFF04211C),
    primaryContainer = Color(0xFF123A35),
    onPrimaryContainer = Color(0xFF3DD9C1),
    secondaryContainer = Color(0xFF123A35),
    onSecondaryContainer = Color(0xFF3DD9C1),
    tertiary = Color(0xFFF5B942),
    tertiaryContainer = Color(0xFF3A2C10),
    error = Color(0xFFFF5A5F),
    onError = Color.White,
    errorContainer = Color(0xFF3A1618),
    background = Color(0xFF0E1116),
    onBackground = Color(0xFFF2F4F8),
    surface = Color(0xFF0E1116),
    onSurface = Color(0xFFF2F4F8),
    onSurfaceVariant = Color(0xFF9AA3B2),
    surfaceContainer = Color(0xFF171B22),
    surfaceContainerHigh = Color(0xFF222833),
    surfaceContainerHighest = Color(0xFF222833),
    outline = Color(0xFF9AA3B2),
    outlineVariant = Color(0xFF2C3340),
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF0B7A6B),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD7F2EC),
    onPrimaryContainer = Color(0xFF0B7A6B),
    secondaryContainer = Color(0xFFD7F2EC),
    onSecondaryContainer = Color(0xFF0B7A6B),
    tertiary = Color(0xFF8A5A00),
    tertiaryContainer = Color(0xFFFFF1D1),
    error = Color(0xFFC8282E),
    onError = Color.White,
    errorContainer = Color(0xFFFBE3E4),
    background = Color(0xFFF7F8FA),
    onBackground = Color(0xFF12161C),
    surface = Color(0xFFF7F8FA),
    onSurface = Color(0xFF12161C),
    onSurfaceVariant = Color(0xFF5B6472),
    surfaceContainer = Color.White,
    surfaceContainerHigh = Color(0xFFEEF0F4),
    surfaceContainerHighest = Color(0xFFEEF0F4),
    outline = Color(0xFF5B6472),
    outlineVariant = Color(0xFFD9DDE5),
)

/**
 * Each platform's type sizes: iOS's large title, 17 pt body and 15 pt subtitles; Android's 22 sp
 * top-bar title and 16 sp body. headlineMedium is a tab's title, titleMedium a row's or bar's title,
 * bodyLarge body text, bodyMedium a row's second line, bodySmall footnotes, labelSmall captions.
 */
private fun typography(ios: Boolean): Typography {
    fun style(size: Int, weight: FontWeight = FontWeight.Normal, line: Int = 0) =
        TextStyle(fontSize = size.sp, fontWeight = weight, lineHeight = if (line > 0) line.sp else TextUnit.Unspecified)
    return if (ios) Typography(
        headlineLarge = style(34, FontWeight.Bold),
        headlineMedium = style(34, FontWeight.Bold),
        headlineSmall = style(22, FontWeight.Bold, 28),
        titleLarge = style(20, FontWeight.SemiBold),
        titleMedium = style(17, FontWeight.SemiBold),
        titleSmall = style(15, FontWeight.SemiBold),
        bodyLarge = style(17, line = 22),
        bodyMedium = style(15, line = 20),
        bodySmall = style(13, line = 18),
        labelLarge = style(17, FontWeight.SemiBold),
        labelMedium = style(13),
        labelSmall = style(11, FontWeight.Medium),
    ) else Typography(
        headlineLarge = style(28, FontWeight.Bold),
        headlineMedium = style(22, FontWeight.SemiBold),
        headlineSmall = style(22, FontWeight.SemiBold, 28),
        titleLarge = style(22),
        titleMedium = style(16, FontWeight.Medium),
        titleSmall = style(14, FontWeight.SemiBold),
        bodyLarge = style(16, line = 22),
        bodyMedium = style(14, line = 20),
        bodySmall = style(12, line = 16),
        labelLarge = style(15, FontWeight.SemiBold),
        labelMedium = style(14, FontWeight.SemiBold),
        labelSmall = style(12, FontWeight.Medium),
    )
}

/** Where the app keeps its sealed store: the platform keystore and a folder. */
class Storage(val keystore: Keystore, val dirPath: String)

/**
 * The one notification (FR-11): the kind of message ("💬 New private message"), with no sender, text or count, for Direct and Group
 * messages, never Nearby. Showing it again replaces it. One adapter per platform.
 */
interface Notifications {
    fun show(text: String)

    /** Set by the adapter when the notification is tapped; the app opens the chat and sets it back. */
    val tapped: MutableStateFlow<Boolean>

    fun clear()
}

/** Keeps the Mesh relaying with the screen off (FR-13): Android's foreground service; none on iOS. */
interface BackgroundRelay {
    /** Starts it, if not running. [onStop] is called when Stop in its notification is pressed. */
    fun start(onStop: () -> Unit)

    fun stop()
}

/** The running Core, kept across activity recreation. Read and written on the main thread only. */
private var processCore: Core? = null

/**
 * The chat the notification was last shown for, so a tap opens it. Held here, in memory only: the
 * notification itself carries no ID, since the OS keeps its contents outside the sealed store.
 */
private var notifiedChat: Chat? = null

/**
 * The app. [coreDispatcher] is the platform's core thread (#70): a serial dispatcher off the main
 * thread, where the Bluetooth adapter calls back too.
 */
@Composable
fun App(
    coreDispatcher: CoroutineDispatcher,
    storage: Storage? = null,
    scanQr: ScanQr? = null,
    notifications: Notifications? = null,
    permissions: Permissions? = null,
    relay: BackgroundRelay? = null,
    shareApp: (() -> Unit)? = null,
    startRadio: StartRadio? = null,
) {
    // The Core, and a Panic Wipe under way, sit outside the screens a language switch rebuilds, so a
    // switch (as a wipe resetting the language) can't cancel the wipe or start a Core during it.
    var core by remember { mutableStateOf<Core?>(null) }
    var erasing by remember { mutableStateOf(false) }
    val wipeScope = rememberCoroutineScope()
    // The process's Core, or a new one: at launch, and once a Panic Wipe has deleted every file.
    suspend fun startCore(): Core {
        if (!LibsodiumInitializer.isInitialized()) LibsodiumInitializer.initialize()
        return processCore ?: Core(coreDispatcher, clock = { Clock.System.now().toEpochMilliseconds() }).also {
            processCore = it
            it.start()
            it.unlock(storage)
        }
    }
    LaunchedEffect(Unit) { core = startCore() }
    val state = core?.messaging?.state?.collectAsState()?.value
    val dark = when (state?.appearance ?: Appearance.Dark) {
        Appearance.System -> isSystemInDarkTheme()
        Appearance.Light -> false
        Appearance.Dark -> true
    }
    Localized(state?.language ?: Language.System) { MaterialTheme(colorScheme = if (dark) DarkColors else LightColors, typography = typography(isIos)) {
    // Draws the theme's background and gives every screen its text colour. A tap outside a text
    // field closes the keyboard: iOS has no back button to do it.
    val focus = LocalFocusManager.current
    val onDrag = remember(focus) { closeKeyboardOnDrag { focus.clearFocus() } }
    Surface(Modifier.fillMaxSize().closeKeyboardOnTap { focus.clearFocus() }.nestedScroll(onDrag), color = MaterialTheme.colorScheme.background) { Box(Modifier.fillMaxSize()) {
        // The radio starts once first launch is done: on iOS, starting it is what asks for Bluetooth.
        LaunchedEffect(core, state?.started) { if (state?.started == true && startRadio != null) core?.startRadio(startRadio) }
        // Notifies only in the background, and opening the app clears it.
        val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
        val foreground = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
        // Says what kind of chat, never who or what (FR-11).
        val directText = stringResource(Res.string.notification_direct)
        val groupText = stringResource(Res.string.notification_group)
        val inviteText = stringResource(Res.string.notification_invite)
        LaunchedEffect(foreground) { if (foreground) notifications?.clear() }
        // Background relaying runs once first launch is done, while Settings has it on. Tried again on
        // each return to the app, as after allowing Bluetooth in system settings, and on a language
        // change, which redraws its notification.
        LaunchedEffect(core, state?.started, state?.backgroundRelay, foreground, state?.language) {
            val running = core ?: return@LaunchedEffect
            if (state?.started == true && state.backgroundRelay) {
                relay?.start { running.post { messaging.setBackgroundRelay(false) } }
            } else if (state != null) {
                relay?.stop()
            }
        }
        val scope = rememberCoroutineScope()
        // The Nickname shown in Settings and on first launch. A change is saved at once and sent in the next announce.
        val me = core?.me?.collectAsState()?.value
        var nickname by remember(me) { mutableStateOf(me?.nickname ?: "") }
        var tab by rememberSaveable { mutableStateOf(Tab.Nearby) }
        var holding by remember { mutableStateOf(false) }
        var verifying by rememberSaveable { mutableStateOf(false) }
        var scanning by rememberSaveable { mutableStateOf(false) }
        // The Direct Message conversation open, by the other person's fingerprint.
        var thread by rememberSaveable { mutableStateOf<String?>(null) }
        // The Group (or invite) open, by group ID in hex; its info screen; picking people for a new Group or to add.
        var group by rememberSaveable { mutableStateOf<String?>(null) }
        var groupInfo by rememberSaveable { mutableStateOf(false) }
        var picking by rememberSaveable { mutableStateOf<Picking?>(null) }
        // Whether [chat] is on screen: its thread, or its Group or invite, with nothing over it.
        fun showing(chat: Chat) = !verifying && picking == null && !groupInfo && when (chat) {
            is Chat.Direct -> group == null && thread == chat.with.hex
            is Chat.Group -> group == chat.id
            is Chat.Invite -> group == chat.id
        }
        // In the background a new message shows the notification; in the foreground the banner,
        // unless its chat is on screen. The banner goes after 4 s, or once its chat is opened.
        var banner by remember { mutableStateOf<Chat?>(null) }
        LaunchedEffect(core, foreground, directText, groupText, inviteText) {
            core?.newMessage = { chat ->
                val text = when (chat) {
                    is Chat.Direct -> directText
                    is Chat.Group -> groupText
                    is Chat.Invite -> inviteText
                }
                if (!foreground) {
                    notifiedChat = chat
                    notifications?.show(text)
                } else scope.launch { if (!showing(chat)) banner = chat }
            }
            core?.messagesExpired = { notifications?.clear() }
        }
        LaunchedEffect(banner) {
            delay(BANNER_MILLIS)
            banner = null
        }
        LaunchedEffect(banner, thread, group, verifying, picking, groupInfo) { if (banner?.let(::showing) == true) banner = null }
        // This phone's code, made again every minute so it is always well inside bitchat's ± 5 min.
        val code by produceState<String?>(null, core, me) {
            while (true) {
                value = core?.ask { identity.myQr()?.url() }
                delay(if (value == null) 1_000 else 60_000)
            }
        }
        val wipe = wipe@{
            val wiped = core ?: return@wipe
            processCore = null
            relay?.stop()
            wipeScope.launch(start = CoroutineStart.UNDISPATCHED) {
                wiped.panicWipe(storage) {
                    notifiedChat = null
                    core = null
                    erasing = true
                    tab = Tab.Nearby
                    verifying = false
                    thread = null
                    group = null
                    groupInfo = false
                    picking = null
                    banner = null
                }
                // Like a fresh install: first launch, with a new Identity. Started here, not from a change
                // of erasing, which can go back to false before any frame notices it.
                core = startCore()
                erasing = false
            }
            Unit
        }
        // Opens [chat] over whatever is on screen: from the banner, or from the notification.
        fun open(chat: Chat) {
            verifying = false
            picking = null
            groupInfo = false
            when (chat) {
                is Chat.Direct -> {
                    group = null
                    thread = chat.with.hex
                }
                is Chat.Group -> group = chat.id
                is Chat.Invite -> group = chat.id
            }
            banner = null
        }
        val tapped = notifications?.tapped?.collectAsState()?.value == true
        LaunchedEffect(tapped, state != null) {
            if (!tapped || state == null) return@LaunchedEffect
            notifiedChat?.let(::open)
            notifiedChat = null
            notifications?.tapped?.value = false
        }
        // Over every screen, below its top bar so the Panic logo and back buttons stay free. Names who
        // it is from or the Group, never the text.
        val shown = banner
        val bannerText = when (shown) {
            is Chat.Direct -> state?.conversations?.get(shown.with)?.nickname?.let { stringResource(Res.string.banner_direct, it) }
            is Chat.Group -> state?.groups?.find { it.id.toHex() == shown.id }?.name?.let { stringResource(Res.string.banner_group, it) }
            is Chat.Invite -> state?.invites?.find { it.groupId.toHex() == shown.id }?.name?.let { stringResource(Res.string.banner_invite, it) }
            null -> null
        }
        if (shown != null && bannerText != null) {
            MessageBanner(
                bannerText,
                onOpen = { open(shown) },
                onDismiss = { banner = null },
                modifier = Modifier.zIndex(1f).align(Alignment.TopCenter).statusBarsPadding().padding(start = 12.dp, end = 12.dp, top = TOP_BAR_HEIGHT),
            )
        }
        // While the logo is held, a red edge round the whole screen: seen even where the hand covers the message.
        if (holding) Box(Modifier.zIndex(2f).fillMaxSize().border(3.dp, Danger.copy(alpha = 0.8f)))
        if (erasing) {
            ErasingScreen()
            return@Surface
        }
        // First launch, and again after Panic Wipe: until Start.
        val firstRun = core
        if (firstRun != null && me != null && state?.started == false) {
            var grants by remember { mutableStateOf(permissions?.asked.orEmpty().associateWith { Grant.Pending }) }
            // Checked again on every return to the app, as after fixing one in system settings.
            LaunchedEffect(foreground) { if (foreground && permissions != null) grants = permissions.check() }
            Box {
                FirstLaunchScreen(
                    nickname, grants, holding,
                    logo = { PanicLogo(holding, { holding = it }, wipe, size = 72.dp) },
                    onNicknameChange = { new ->
                        nickname = new
                        firstRun.post { saveNickname(new) }
                    },
                    onAllow = { permission ->
                        scope.launch {
                            permissions?.request(permission)
                            permissions?.check()?.let { grants = it }
                        }
                    },
                    onFix = { permissions?.openSettings() },
                    onStart = { firstRun.post { messaging.start() } },
                )
            }
            return@Surface
        }
        val running = core
        if (verifying && running != null && me != null) {
            val verifyResult by running.verifyResult.collectAsState()
            val leave = {
                verifying = false
                running.post { clearVerifyResult() }
            }
            NavigationBackHandler(rememberNavigationEventState(NavigationEventInfo.None), onBackCompleted = leave)
            Box {
                VerifyScreen(
                    code, nickname, shortCode(me.identity.peerId.hex), scanning, verifyResult, scanQr,
                    onTab = { scanning = it },
                    onScanned = { text -> running.post { scanned(text) } },
                    onTryAgain = { running.post { clearVerifyResult() } },
                    onBack = leave,
                    holding = holding,
                    logo = { PanicLogo(holding, { holding = it }, wipe) },
                )
            }
            return@Surface
        }
        if (running != null && me != null && state != null && (picking != null || group != null)) {
            val mine = Fingerprint.of(me.identity.noisePublicKey)
            val openGroup = state.groups.find { it.id.toHex() == group }
            val members = running.answer(state, openGroup) {
                openGroup?.members?.map { member -> messaging.person(member.fingerprint).let { if (it.nickname.isEmpty()) it.copy(nickname = member.nickname) else it } }
            }
            fun view(g: Group) = GroupView(g, members.orEmpty(), mine, g.creator == mine)
            val back = {
                when {
                    picking != null -> picking = null
                    groupInfo -> groupInfo = false
                    else -> group = null
                }
            }
            NavigationBackHandler(rememberNavigationEventState(NavigationEventInfo.None), onBackCompleted = back)
            Box(Modifier.fillMaxSize().navigationBarsPadding().imePadding()) {
                val invite = state.invites.find { it.groupId.toHex() == group }
                when {
                    picking != null -> {
                        val already = openGroup?.members?.map { it.fingerprint }.orEmpty()
                        PickPeopleScreen(
                            state.people.filter { it.fingerprint !in already },
                            alreadyIn = if (picking == Picking.Add) already.size else 1,
                            newGroup = picking == Picking.New,
                            onBack = back,
                        ) { name, picked ->
                            if (picking == Picking.New) {
                                scope.launch { running.ask { messaging.createGroup(name, picked) }?.let { group = it.toHex() } }
                            } else if (openGroup != null) {
                                running.post { picked.forEach { messaging.addMember(openGroup.id, it) } }
                            }
                            picking = null
                        }
                    }
                    openGroup != null && groupInfo -> GroupInfoScreen(
                        view(openGroup), back,
                        onAdd = { picking = Picking.Add },
                        onRemove = { member -> running.post { messaging.removeMember(openGroup.id, member) } },
                        onLeave = {
                            running.post { messaging.leaveGroup(openGroup.id) }
                            groupInfo = false
                            group = null
                        },
                    )
                    openGroup != null -> GroupThreadScreen(
                        view(openGroup),
                        state.groupChats[group]?.messages.orEmpty(),
                        state.autoDelete,
                        onBack = back,
                        onInfo = { groupInfo = true },
                        onSeen = { running.post { messaging.groupSeen(openGroup.id) } },
                        onSend = { text -> running.post { messaging.sendGroup(openGroup.id, text) } },
                    )
                    invite != null -> GroupInviteScreen(
                        invite.name, invite.state.members.size,
                        from = running.answer(invite) { messaging.person(invite.from).nickname }.orEmpty()
                            .ifEmpty { invite.state.members.find { it.fingerprint == invite.from }?.nickname.orEmpty() },
                        autoDelete = state.autoDelete,
                        onBack = back,
                        onJoin = { running.post { messaging.joinGroup(invite.groupId) } },
                        onDecline = {
                            running.post { messaging.declineGroup(invite.groupId) }
                            group = null
                        },
                    )
                    // Left, removed or declined meanwhile.
                    else -> LaunchedEffect(Unit) { group = null }
                }
            }
            return@Surface
        }
        val open = thread?.let(::Fingerprint)
        val person = running?.answer(state, open) { open?.let { messaging.person(it) to messaging.outboxFull(it) } }
        if (open != null && running != null && me != null && state != null && person != null) {
            NavigationBackHandler(rememberNavigationEventState(NavigationEventInfo.None), onBackCompleted = { thread = null })
            Box(Modifier.fillMaxSize().navigationBarsPadding().imePadding()) {
                ThreadScreen(
                    person.first,
                    state.conversations[open]?.messages.orEmpty(),
                    person.second,
                    blocked = open in state.blocked,
                    autoDelete = state.autoDelete,
                    onBack = { thread = null },
                    onFavourite = { favourite -> running.post { messaging.setFavourite(open, favourite) } },
                    onBlock = { blocked -> running.post { messaging.setBlocked(open, blocked) } },
                    onVerify = { verifying = true },
                    onShown = { running.post { messaging.markRead(open) } },
                    onSend = { text -> running.post { messaging.sendDirect(open, text) } },
                )
            }
            return@Surface
        }
        Scaffold(
            topBar = {
                Column {
                    TopBar(tab, state?.peerCount ?: 0, holding, { holding = it }, wipe) {
                        if (tab == Tab.People && state != null) {
                            IconButton({ verifying = true }) { NeelIcon(Res.drawable.ic_qr, MaterialTheme.colorScheme.primary, contentDescription = stringResource(Res.string.settings_verify)) }
                            IconButton({ picking = Picking.New }) { NeelIcon(Res.drawable.ic_plus, MaterialTheme.colorScheme.primary, contentDescription = stringResource(Res.string.group_new)) }
                        }
                    }
                    // Off, or not allowed: nothing can be sent or found until it's back.
                    if (state?.radioOn == false) {
                        Banner(BannerKind.Warning, stringResource(Res.string.bluetooth_off), Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp))
                    }
                }
            },
            bottomBar = { BottomBar(tab, peopleDot = state?.anyUnread == true) { tab = it } },
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
                if (running != null && me != null && state != null) {
                    when (tab) {
                        Tab.Nearby -> NearbyScreen(
                            state.visibleNearby, state.sharedNicknames, state.discoverable, state.keepOpenHint, state.nearbyNoticeSeen,
                            connection = when {
                                !state.radioOn -> NearbyConnection.Off
                                state.connectedPhones == 0 -> NearbyConnection.Searching
                                state.catchingUp -> NearbyConnection.CatchingUp
                                else -> NearbyConnection.Connected
                            },
                            // Dismissed until the app restarts.
                            onDismissKeepOpen = { running.post { messaging.keepOpenHint(false) } },
                            onNoticeSeen = { running.post { messaging.nearbyNoticeSeen() } },
                            onAction = { sender, action ->
                                when (action) {
                                    PostAction.MessagePrivately -> thread = sender.hex
                                    PostAction.Favourite -> running.post { messaging.setFavourite(sender, true) }
                                    PostAction.Block -> running.post { messaging.setBlocked(sender, true) }
                                }
                            },
                            onSend = { text -> running.post { messaging.post(text) } },
                        )
                        Tab.People -> PeopleScreen(
                            groupRows(state),
                            state.people,
                            state.unreadDirect,
                            onOpenGroup = { group = it.id },
                            onNewGroup = { picking = Picking.New },
                            onOpen = { thread = it.fingerprint.hex },
                        ) { person, favourite -> running.post { messaging.setFavourite(person.fingerprint, favourite) } }
                        Tab.Settings -> SettingsScreen(
                            nickname, state.appearance, { chosen -> running.post { messaging.setAppearance(chosen) } },
                            state.language, { chosen -> running.post { messaging.setLanguage(chosen) } }, state.autoDelete, { period -> running.post { messaging.setAutoDelete(period) } },
                            // Android only: iOS has no background toggle.
                            backgroundRelay = if (relay != null) state.backgroundRelay else null,
                            onBackgroundRelay = { on -> running.post { messaging.setBackgroundRelay(on) } },
                            onVerify = { verifying = true }, onPanicWipe = wipe, onShareApp = shareApp,
                        ) { new ->
                            nickname = new
                            running.post { saveNickname(new) }
                        }
                    }
                }
                if (holding) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.5f)))
            }
        }
    } } } }
}

private enum class Picking { New, Add }

/** Calls [close] when the finger drags a list, as iPhone apps close the keyboard; a scroll the app makes doesn't count. */
private fun closeKeyboardOnDrag(close: () -> Unit) = object : NestedScrollConnection {
    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (source == NestedScrollSource.UserInput && available.y != 0f) close()
        return Offset.Zero
    }
}

/**
 * Calls [close] on a tap that nothing under it handled, as a tap on a list or empty space. It watches
 * before the screen does, so a list that takes the touch for scrolling can't hide the tap; a button or
 * text field that handles it consumes the lift, and then nothing happens.
 */
private fun Modifier.closeKeyboardOnTap(close: () -> Unit) = pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        // Null when the finger moved away or something consumed the lift.
        val up = waitForUpOrCancellation(PointerEventPass.Final)
        if (up != null) close()
    }
}

/**
 * Shows [content] in [language]'s strings (FR-12, #74): System follows the phone; English and Hindi
 * replace it through the platform's locale, and [key] rebuilds the screens, so a switch needs no restart.
 */
@Composable
private fun Localized(language: Language, content: @Composable () -> Unit) {
    CompositionLocalProvider(appLanguage(language.code)) { key(language) { content() } }
}

/** What the core answers to [question], asked again whenever [keys] change; null until it has. */
@Composable
private fun <T> Core.answer(vararg keys: Any?, question: Core.() -> T): T? =
    produceState<T?>(null, this, *keys) { value = ask(question) }.value

/** People's Groups section: invites first, then Groups, with a dot for unread messages or an invite. */
@Composable
private fun groupRows(state: MessagingState): List<GroupRow> {
    val invites = state.invites.map { invite ->
        val from = invite.state.members.find { it.fingerprint == invite.from }?.nickname.orEmpty()
        GroupRow(invite.groupId.toHex(), invite.name, stringResource(Res.string.group_invited, from), dot = true, invite = true)
    }
    val groups = state.groups.map { group ->
        val id = group.id.toHex()
        GroupRow(id, group.name, stringResource(Res.string.group_members, group.members.size), dot = state.groupChats[id]?.unread == true, invite = false)
    }
    return invites + groups
}

/**
 * Shown beside the logo while it is held, in place of the title: level with it, not below, where the
 * hand covers it. The wipe happens unless they let go.
 */
@Composable
internal fun HoldMessage(modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.Center) {
        Text(stringResource(Res.string.panic_hold_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = Danger)
        Text(stringResource(Res.string.panic_hold_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Shown from the moment the keys are erased until every file is deleted. */
@Composable
private fun ErasingScreen() {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.fillMaxSize().padding(48.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(painterResource(Res.drawable.logo_mark), contentDescription = null, Modifier.size(40.dp), tint = Danger)
            Spacer(Modifier.size(20.dp))
            Text(stringResource(Res.string.panic_erasing_title), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Spacer(Modifier.size(12.dp))
            Text(
                stringResource(Res.string.panic_erasing_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.size(20.dp))
            LinearProgressIndicator(Modifier.fillMaxWidth(), color = Danger)
        }
    }
}

private val Tab.label: StringResource
    get() = when (this) {
        Tab.Nearby -> Res.string.tab_nearby
        Tab.People -> Res.string.tab_people
        Tab.Settings -> Res.string.tab_settings
    }

@Composable
private fun TopBar(tab: Tab, peerCount: Int, holding: Boolean, onHoldingChange: (Boolean) -> Unit, onWipe: () -> Unit, actions: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PanicLogo(holding, onHoldingChange, onWipe)
        Spacer(Modifier.width(6.dp))
        if (holding) return@Row HoldMessage(Modifier.weight(1f))
        Text(stringResource(tab.label), style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
        actions()
        if (tab == Tab.Nearby) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
                Row(Modifier.padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(6.dp).background(MaterialTheme.colorScheme.primary, CircleShape))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (peerCount > 0) stringResource(Res.string.nearby_count, peerCount) else stringResource(Res.string.nearby_looking),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
        }
    }
}

/**
 * The logo: the mark on a rounded tile, [size] wide. Held for 2 s, a red ring fills around it and Panic
 * Wipe runs; letting go early cancels.
 */
@Composable
internal fun PanicLogo(holding: Boolean, onHoldingChange: (Boolean) -> Unit, onWipe: () -> Unit, size: Dp = 32.dp) {
    val progress = remember { Animatable(0f) }
    val setHolding by rememberUpdatedState(onHoldingChange)
    val haptics = LocalHapticFeedback.current
    val danger = Danger
    LaunchedEffect(holding) {
        if (!holding) return@LaunchedEffect progress.snapTo(0f)
        // A light tap each second and a strong one just before the wipe: felt even when the hand hides the screen.
        for (second in 1..HOLD_SECONDS) {
            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
            progress.animateTo(second.toFloat() / HOLD_SECONDS, tween(1_000, easing = LinearEasing))
        }
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        onWipe()
        setHolding(false)
    }
    Box(
        Modifier.size(size + 12.dp)
            .pointerInput(Unit) {
                detectTapGestures(onPress = {
                    setHolding(true)
                    // Also when the gesture is cut off, as by the logo leaving the screen: a hold never
                    // outlives the finger, so a tap can't wipe.
                    try {
                        tryAwaitRelease()
                    } finally {
                        setHolding(false)
                    }
                })
            }
            .drawBehind {
                val stroke = 3.dp.toPx()
                drawArc(danger, -90f, 360f * progress.value, useCenter = false, topLeft = Offset(stroke / 2, stroke / 2),
                    size = Size(this.size.width - stroke, this.size.height - stroke), style = Stroke(stroke))
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(size).background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(size / 4)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(Res.drawable.logo_mark), contentDescription = null, Modifier.size(size * 0.62f), tint = MaterialTheme.colorScheme.primary)
        }
    }
}

private const val HOLD_SECONDS = 2

/** How long the new-message banner stays. */
private const val BANNER_MILLIS = 4_000L

/** Every top bar's height: the 44 dp logo or back button and its padding. */
private val TOP_BAR_HEIGHT = 64.dp

/** The tabs: iOS's tab bar with a hairline above it, Android's navigation bar with its pill. A dot, no count (FR-11), while anything in People is unread. */
@Composable
private fun BottomBar(selected: Tab, peopleDot: Boolean, onSelect: (Tab) -> Unit) {
    val colors = MaterialTheme.colorScheme
    fun Tab.icon() = when (this) {
        Tab.Nearby -> Res.drawable.ic_chat
        Tab.People -> Res.drawable.ic_people
        Tab.Settings -> Res.drawable.ic_settings
    }
    @Composable
    fun Icon(tab: Tab, tint: Color) = BadgedBox(badge = { if (tab == Tab.People && peopleDot) Badge(containerColor = colors.primary) }) { NeelIcon(tab.icon(), tint) }
    if (!isIos) {
        NavigationBar(containerColor = colors.surfaceContainer) {
            Tab.entries.forEach { tab ->
                NavigationBarItem(
                    selected = tab == selected,
                    onClick = { onSelect(tab) },
                    icon = { Icon(tab, if (tab == selected) colors.primary else colors.onSurfaceVariant) },
                    label = { Text(stringResource(tab.label), style = MaterialTheme.typography.labelSmall) },
                    colors = NavigationBarItemDefaults.colors(indicatorColor = colors.secondaryContainer, selectedTextColor = colors.onSurface, unselectedTextColor = colors.onSurfaceVariant),
                )
            }
        }
        return
    }
    Row(
        Modifier.fillMaxWidth().background(colors.surfaceContainer)
            .drawBehind { drawLine(colors.outlineVariant, Offset.Zero, Offset(size.width, 0f), 0.5.dp.toPx()) }
            .navigationBarsPadding(),
    ) {
        Tab.entries.forEach { tab ->
            val tint = if (tab == selected) colors.primary else colors.onSurfaceVariant
            Column(
                Modifier.weight(1f).height(49.dp).clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Tab) { onSelect(tab) }.padding(top = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(tab, tint)
                Spacer(Modifier.height(2.dp))
                Text(stringResource(tab.label), style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp), color = tint)
            }
        }
    }
}
