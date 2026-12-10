package app.hushh

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Settings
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
import app.hushh.store.Keystore
import app.hushh.identity.Fingerprint
import app.hushh.identity.Group
import app.hushh.identity.Identity
import app.hushh.identity.IdentityCore
import app.hushh.identity.IdentityEvent
import app.hushh.identity.QrCheck
import app.hushh.identity.Me
import app.hushh.identity.loadOrCreateMe
import app.hushh.identity.randomNickname
import app.hushh.identity.saveMe
import app.hushh.store.Opened
import app.hushh.store.SealedStore
import app.hushh.store.openStore
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.io.files.Path
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import app.hushh.mesh.MeshCore
import app.hushh.messaging.Messaging
import app.hushh.messaging.MessagingState
import app.hushh.mesh.toHex
import app.hushh.mesh.RadioCommand
import com.ionspin.kotlin.crypto.LibsodiumInitializer
import kotlinx.coroutines.delay
import kotlin.time.Clock
import hushh.shared.generated.resources.Res
import hushh.shared.generated.resources.app_logo_letter
import hushh.shared.generated.resources.group_invited
import hushh.shared.generated.resources.group_members
import hushh.shared.generated.resources.nearby_count
import hushh.shared.generated.resources.notification_new_message
import hushh.shared.generated.resources.panic_erasing_body
import hushh.shared.generated.resources.panic_erasing_title
import hushh.shared.generated.resources.panic_hold_hint
import hushh.shared.generated.resources.tab_nearby
import hushh.shared.generated.resources.tab_people
import hushh.shared.generated.resources.tab_settings
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

private val Accent = Color(0xFF3ED6C0)

/** Red is only for Panic Wipe and other danger. */
internal val Danger = Color(0xFFFF5C5C)

private val DarkColors = darkColorScheme(
    primary = Accent,
    onPrimary = Color(0xFF0E1116),
    primaryContainer = Color(0xFF1F4D44),
    onPrimaryContainer = Color(0xFFE6F7F3),
    secondaryContainer = Color(0xFF12332E),
    onSecondaryContainer = Accent,
    background = Color(0xFF0E1116),
    surface = Color(0xFF0E1116),
    surfaceContainer = Color(0xFF171B21),
    surfaceContainerHigh = Color(0xFF1E232B),
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF0E8F7E),
    primaryContainer = Color(0xFFCFF3EC),
    secondaryContainer = Color(0xFFCFF3EC),
    onSecondaryContainer = Color(0xFF0E8F7E),
)

/** Where the app keeps its sealed store: the platform keystore and a folder. */
class Storage(val keystore: Keystore, val dirPath: String)

/**
 * The one notification (FR-11): "New message", with no sender, text or count, for Direct and Group
 * messages, never Nearby. Showing it again replaces it. One adapter per platform.
 */
interface Notifications {
    fun show(text: String)

    fun clear()
}

/** The Mesh core, the Identity and Messaging modules, and the radio. */
private class Mesh(val core: MeshCore, val identity: IdentityCore, val messaging: Messaging, val radio: Radio?) {
    /** Where this phone's Identity was loaded from, once unlocked. */
    var store: SealedStore? = null

    /** This phone's Identity and Nickname; null while the keystore can't be read. */
    var me by mutableStateOf<Me?>(null)

    /** The last scan on the Verify screen, until it is left. */
    var verifyResult by mutableStateOf<VerifyResult?>(null)

    /** Called for each new Direct or Group message; the App shows the notification while in the background. */
    var newMessage: () -> Unit = {}

    /** Called when received messages were auto-deleted: the notification about them goes too. */
    var messagesExpired: () -> Unit = {}

    fun scanned(text: String) {
        verifyResult = when (identity.startVerification(text)) {
            QrCheck.Valid -> VerifyResult.Checking
            QrCheck.ClockWrong -> VerifyResult.ClockWrong
            QrCheck.Invalid -> VerifyResult.NoMatch
        }
        // A code with changed keys clears Verified.
        messaging.refreshPeople()
    }

    fun onIdentityEvent(event: IdentityEvent) {
        val checking = verifyResult == VerifyResult.Checking
        when (event) {
            is IdentityEvent.Verified -> {
                if (checking) verifyResult = VerifyResult.Verified(identity.lookup(event.fingerprint)?.nickname.orEmpty())
            }
            is IdentityEvent.VerificationFailed -> if (checking) verifyResult = VerifyResult.NoMatch
            else -> {}
        }
        messaging.onIdentityEvent(event)
    }
}

private var started: Mesh? = null

/** Held while starting, so an activity recreated meanwhile waits instead of starting a second Mesh. */
private val starting = Mutex()

/** A platform's Bluetooth adapter, started for one core. */
interface Radio {
    /** Called by the core. */
    fun handle(command: RadioCommand)

    /** Drops every Link and stops advertising and scanning for good; later commands are ignored. For Panic Wipe. */
    fun close()
}

/**
 * Starts the platform's Bluetooth adapter for a core. It may report what the Nearby screen shows
 * about the radio through Messaging.
 */
typealias StartRadio = (MeshCore, Messaging) -> Radio

/**
 * Starts the Mesh core with a locked Identity, and the Bluetooth adapter: until [unlock], the Mesh
 * relays other Peers' packets but sends nothing of its own. Without an adapter, no radio.
 */
private suspend fun startMesh(startRadio: StartRadio?): Mesh = starting.withLock { started ?: run {
    LibsodiumInitializer.initialize()
    var mesh: MeshCore? = null
    var holder: Mesh? = null
    var messaging: Messaging? = null
    val identity = IdentityCore(
        send = { to, type, payload -> mesh?.sendToPeer(to, type, payload) },
        events = { holder?.onIdentityEvent(it) },
        blocked = { messaging?.isBlocked(it) == true },
    )
    var radio: Radio? = null
    val core = MeshCore(
        identity::self, identity::sign, identity::verify,
        radio = { radio?.handle(it) },
        events = {
            identity.onMeshEvent(it)
            // Messaging opens Noise messages; Identity handles verification and Group state inside.
            messaging?.onMeshEvent(it)
        },
        pinnedSigningKey = identity::pinnedSigningKey,
    )
    mesh = core
    val built = Messaging(
        core, identity,
        newMessage = { holder?.newMessage?.invoke() },
        messagesExpired = { holder?.messagesExpired?.invoke() },
    ).also { messaging = it }
    radio = startRadio?.invoke(core, built)
    Mesh(core, identity, built, radio).also {
        holder = it
        started = it
    }
} }

/**
 * Unlocks [mesh]'s Identity once the keystore can be read: loads this phone's Identity and Nickname
 * from the sealed store off the main thread, creating them on first launch. Without storage, a fresh
 * Identity per process.
 */
private suspend fun unlock(mesh: Mesh, storage: Storage?) = starting.withLock {
    if (mesh.me != null || started !== mesh) return@withLock
    val (store, me) = withContext(Dispatchers.Default) { openAndLoad(storage) }
    mesh.store = store
    mesh.identity.unlock(me, store)
    mesh.messaging.unlock(store)
    mesh.me = me
}

/**
 * Panic Wipe (FR-10, ADR-0006). At once, on the calling (main) thread: stops the Mesh, zeroes the
 * keys in memory and deletes every keystore item, which leaves every file unreadable; then
 * [onKeysErased], for the UI. Then deletes the files in the background, even if the caller is
 * cancelled. Holds [starting] throughout, so no new Identity is made until the files are gone.
 * Notifications and the foreground service join here when they exist (#67, #75).
 * Start it undispatched, so the lock is taken before anything else can run.
 */
private suspend fun panicWipe(mesh: Mesh, storage: Storage?, onKeysErased: () -> Unit) = starting.withLock {
    started = null
    mesh.radio?.close()
    mesh.me?.identity?.erase()
    mesh.store?.erase()
    storage?.keystore?.deleteAll()
    onKeysErased()
    if (storage != null) withContext(NonCancellable + Dispatchers.Default) { SealedStore.deleteAll(Path(storage.dirPath)) }
}

/** Waits while the keystore is locked: an Identity is never created until the key can be read. */
private suspend fun openAndLoad(storage: Storage?): Pair<SealedStore?, Me> {
    if (storage == null) return null to Me(Identity.generate(), randomNickname())
    while (true) {
        when (val opened = openStore(storage.keystore, Path(storage.dirPath))) {
            is Opened.Ready -> return opened.store to loadOrCreateMe(opened.store)
            Opened.Locked -> delay(1_000)
        }
    }
}

@Composable
fun App(storage: Storage? = null, scanQr: ScanQr? = null, notifications: Notifications? = null, startRadio: StartRadio? = null) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors) {
        var mesh by remember { mutableStateOf<Mesh?>(null) }
        var erasing by remember { mutableStateOf(false) }
        // Starts the Mesh, and again once a Panic Wipe has deleted every file.
        LaunchedEffect(erasing) { if (!erasing) mesh = startMesh(startRadio) }
        LaunchedEffect(mesh) { mesh?.let { unlock(it, storage) } }
        val state = mesh?.messaging?.state?.collectAsState()?.value
        // Notifies only in the background, and opening the app clears it.
        val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
        val foreground = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
        val newMessageText = stringResource(Res.string.notification_new_message)
        LaunchedEffect(foreground) { if (foreground) notifications?.clear() }
        LaunchedEffect(mesh, foreground, newMessageText) {
            mesh?.newMessage = { if (!foreground) notifications?.show(newMessageText) }
            mesh?.messagesExpired = { notifications?.clear() }
        }
        val scope = rememberCoroutineScope()
        // Time reaches the core only through tick, about every 100 ms (the core thread comes in #70).
        LaunchedEffect(mesh) {
            val running = mesh ?: return@LaunchedEffect
            while (true) {
                val now = Clock.System.now().toEpochMilliseconds()
                running.core.tick(now)
                running.identity.tick(now)
                running.messaging.tick(now)
                delay(100)
            }
        }
        // The Nickname shown in Settings. A change is saved at once; announces use it from the next launch.
        val me = mesh?.me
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
        // This phone's code, made again every minute so it is always well inside bitchat's ± 5 min.
        val code by produceState<String?>(null, mesh, me) {
            while (true) {
                value = mesh?.identity?.myQr()?.url()
                delay(if (value == null) 1_000 else 60_000)
            }
        }
        val wipe = wipe@{
            val wiped = mesh ?: return@wipe
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                panicWipe(wiped, storage) {
                    mesh = null
                    erasing = true
                    tab = Tab.Nearby
                    verifying = false
                    thread = null
                    group = null
                    groupInfo = false
                    picking = null
                }
                erasing = false
            }
            Unit
        }
        if (erasing) {
            ErasingScreen()
            return@MaterialTheme
        }
        val running = mesh
        if (verifying && running != null && me != null) {
            val leave = {
                verifying = false
                running.verifyResult = null
            }
            NavigationBackHandler(rememberNavigationEventState(NavigationEventInfo.None), onBackCompleted = leave)
            Box {
                VerifyScreen(
                    code, nickname, shortCode(me.identity.peerId.hex), scanning, running.verifyResult, scanQr,
                    onTab = { scanning = it },
                    onScanned = running::scanned,
                    onTryAgain = { running.verifyResult = null },
                    onBack = leave,
                    logo = { PanicLogo(holding, { holding = it }, wipe) },
                )
                if (holding) HoldHint(Modifier.align(Alignment.TopCenter).statusBarsPadding())
            }
            return@MaterialTheme
        }
        if (running != null && me != null && state != null && (picking != null || group != null)) {
            val mine = Fingerprint.of(me.identity.noisePublicKey)
            val openGroup = state.groups.find { it.id.toHex() == group }
            fun view(g: Group) = GroupView(
                g,
                g.members.map { member -> running.messaging.person(member.fingerprint).let { if (it.nickname.isEmpty()) it.copy(nickname = member.nickname) else it } },
                mine,
                g.creator == mine,
            )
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
                                running.messaging.createGroup(name, picked)?.let { group = it.toHex() }
                            } else if (openGroup != null) {
                                picked.forEach { running.messaging.addMember(openGroup.id, it) }
                            }
                            picking = null
                        }
                    }
                    openGroup != null && groupInfo -> GroupInfoScreen(
                        view(openGroup), back,
                        onAdd = { picking = Picking.Add },
                        onRemove = { running.messaging.removeMember(openGroup.id, it) },
                        onLeave = {
                            running.messaging.leaveGroup(openGroup.id)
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
                        onSeen = { running.messaging.groupSeen(openGroup.id) },
                        onSend = { running.messaging.sendGroup(openGroup.id, it) },
                    )
                    invite != null -> GroupInviteScreen(
                        invite.name, invite.state.members.size,
                        from = running.messaging.person(invite.from).nickname.ifEmpty { invite.state.members.find { it.fingerprint == invite.from }?.nickname.orEmpty() },
                        autoDelete = state.autoDelete,
                        onBack = back,
                        onJoin = { running.messaging.joinGroup(invite.groupId) },
                        onDecline = {
                            running.messaging.declineGroup(invite.groupId)
                            group = null
                        },
                    )
                    // Left, removed or declined meanwhile.
                    else -> LaunchedEffect(Unit) { group = null }
                }
            }
            return@MaterialTheme
        }
        val open = thread?.let(::Fingerprint)
        if (open != null && running != null && me != null && state != null) {
            NavigationBackHandler(rememberNavigationEventState(NavigationEventInfo.None), onBackCompleted = { thread = null })
            Box(Modifier.fillMaxSize().navigationBarsPadding().imePadding()) {
                ThreadScreen(
                    running.messaging.person(open),
                    state.conversations[open]?.messages.orEmpty(),
                    running.messaging.outboxFull(open),
                    blocked = open in state.blocked,
                    autoDelete = state.autoDelete,
                    onBack = { thread = null },
                    onFavourite = { running.messaging.setFavourite(open, it) },
                    onBlock = { running.messaging.setBlocked(open, it) },
                    onVerify = { verifying = true },
                    onShown = { running.messaging.markRead(open) },
                    onSend = { running.messaging.sendDirect(open, it) },
                )
            }
            return@MaterialTheme
        }
        Scaffold(
            topBar = { TopBar(tab, state?.peerCount ?: 0, holding, { holding = it }, wipe) },
            bottomBar = { BottomBar(tab) { tab = it } },
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
                if (running != null && me != null && state != null) {
                    when (tab) {
                        Tab.Nearby -> NearbyScreen(
                            state.visibleNearby, state.sharedNicknames, state.discoverable, state.keepOpenHint, state.nearbyNoticeSeen,
                            // Dismissed until the app restarts.
                            onDismissKeepOpen = { running.messaging.keepOpenHint(false) },
                            onNoticeSeen = running.messaging::nearbyNoticeSeen,
                            onAction = { sender, action ->
                                when (action) {
                                    PostAction.MessagePrivately -> thread = sender.hex
                                    PostAction.Favourite -> running.messaging.setFavourite(sender, true)
                                    PostAction.Block -> running.messaging.setBlocked(sender, true)
                                }
                            },
                            onSend = { running.messaging.post(it) },
                        )
                        Tab.People -> PeopleScreen(
                            groupRows(state),
                            state.people,
                            onOpenGroup = { group = it.id },
                            onNewGroup = { picking = Picking.New },
                            onOpen = { thread = it.fingerprint.hex },
                        ) { person, favourite -> running.messaging.setFavourite(person.fingerprint, favourite) }
                        Tab.Settings -> SettingsScreen(
                            nickname, state.autoDelete, running.messaging::setAutoDelete, onVerify = { verifying = true }, onPanicWipe = wipe,
                        ) { new ->
                            nickname = new
                            val store = running.store ?: return@SettingsScreen
                            scope.launch(Dispatchers.Default) { saveMe(store, Me(me.identity, new)) }
                        }
                    }
                }
                if (holding) HoldHint(Modifier.align(Alignment.TopCenter))
            }
        }
    }
}

private enum class Picking { New, Add }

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

/** Shown while the logo is held: the wipe happens unless they let go. */
@Composable
private fun HoldHint(modifier: Modifier) {
    Surface(modifier.fillMaxWidth().padding(horizontal = 12.dp), shape = RoundedCornerShape(12.dp), color = Danger) {
        Text(
            stringResource(Res.string.panic_hold_hint),
            Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = Color.White,
        )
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
            Surface(Modifier.size(40.dp), shape = CircleShape, color = Danger) {
                Box(contentAlignment = Alignment.Center) {
                    Text(stringResource(Res.string.app_logo_letter), fontWeight = FontWeight.Bold, color = Color.White)
                }
            }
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
private fun TopBar(tab: Tab, peerCount: Int, holding: Boolean, onHoldingChange: (Boolean) -> Unit, onWipe: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PanicLogo(holding, onHoldingChange, onWipe)
        Spacer(Modifier.width(10.dp))
        Text(stringResource(tab.label), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        if (peerCount > 0) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
                Row(Modifier.padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(6.dp).background(MaterialTheme.colorScheme.primary, CircleShape))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        stringResource(Res.string.nearby_count, peerCount),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
        }
    }
}

/** The logo. Held for 2 s, a red ring fills around it and Panic Wipe runs; letting go early cancels. */
@Composable
internal fun PanicLogo(holding: Boolean, onHoldingChange: (Boolean) -> Unit, onWipe: () -> Unit) {
    val progress = remember { Animatable(0f) }
    val setHolding by rememberUpdatedState(onHoldingChange)
    LaunchedEffect(holding) {
        if (!holding) return@LaunchedEffect progress.snapTo(0f)
        progress.animateTo(1f, tween(HOLD_MILLIS, easing = LinearEasing))
        onWipe()
        setHolding(false)
    }
    Box(
        Modifier.size(44.dp)
            .pointerInput(Unit) {
                detectTapGestures(onPress = {
                    setHolding(true)
                    tryAwaitRelease()
                    setHolding(false)
                })
            }
            .drawBehind {
                val stroke = 3.dp.toPx()
                drawArc(Danger, -90f, 360f * progress.value, useCenter = false, topLeft = Offset(stroke / 2, stroke / 2),
                    size = Size(size.width - stroke, size.height - stroke), style = Stroke(stroke))
            },
        contentAlignment = Alignment.Center,
    ) {
        Surface(Modifier.size(32.dp), shape = CircleShape, color = MaterialTheme.colorScheme.primary) {
            Box(contentAlignment = Alignment.Center) {
                Text(stringResource(Res.string.app_logo_letter), fontWeight = FontWeight.Bold)
            }
        }
    }
}

private const val HOLD_MILLIS = 2_000

@Composable
private fun BottomBar(selected: Tab, onSelect: (Tab) -> Unit) {
    NavigationBar {
        Tab.entries.forEach { tab ->
            NavigationBarItem(
                selected = tab == selected,
                onClick = { onSelect(tab) },
                icon = {
                    Icon(
                        when (tab) {
                            Tab.Nearby -> Icons.Outlined.Home
                            Tab.People -> Icons.Outlined.Person
                            Tab.Settings -> Icons.Outlined.Settings
                        },
                        contentDescription = null,
                    )
                },
                label = { Text(stringResource(tab.label)) },
            )
        }
    }
}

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
