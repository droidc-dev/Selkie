package io.github.keplersj.selkie.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.focus.focusRequester
import io.github.keplersj.selkie.platform.ContainerTile
import io.github.keplersj.selkie.service.RunRecord
import io.github.keplersj.selkie.trust.Trust
import io.github.keplersj.selkie.trust.TrustLevel
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.keplersj.selkie.engine.Deployment
import io.github.keplersj.selkie.engine.AppEntry
import io.github.keplersj.selkie.engine.SessionChoice
import io.github.keplersj.selkie.service.DesktopState
import io.github.keplersj.selkie.service.Operation
import io.github.keplersj.selkie.service.ServiceState
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Test tag on every control that opens the desktop. */
const val OPEN_DESKTOP_TAG = "open-desktop"

/** Matches the picker's "checked before anything is downloaded": droidc verifies the manifest before pulling layers. */
internal const val SIGNATURE_TIMING = "checked before it was downloaded"

/** Below this width the list and a container are separate screens; from it up they sit side by side. */
private val LIST_DETAIL_WIDTH = 840.dp
/** The detail pane puts Overview in two columns from this width. */
private val DETAIL_COLUMNS_WIDTH = 600.dp

/** A container's tabs. */
enum class ContainerTab(val label: String) { Overview("Overview"), Apps("Apps"), Updates("Updates"), Settings("Settings") }

/** What the list shows about one container. */
data class ContainerSummary(
    val name: String,
    val imageRef: String?,
    val terminals: Int,
    val desktop: Boolean,
    /** Its image was installed without a signature check. */
    val insecure: Boolean = false,
    /** Its registry has another version of the image than this one. */
    val update: Boolean = false,
) {
    val running: Boolean get() = terminals > 0 || desktop
}

/** Containers with an image, in droidc's order. The empty default one Selkie keeps for selection is left out. */
fun summaries(state: ServiceState): List<ContainerSummary> = state.containers.mapNotNull { c ->
    val selected = c.name == state.container
    val ref = c.current?.imageRef ?: if (selected) state.status?.current?.imageRef else null
    if (ref == null) return@mapNotNull null
    ContainerSummary(
        name = c.name,
        imageRef = ref,
        terminals = state.sessions.count { it.container == c.name && it.running },
        desktop = state.desktopContainer == c.name &&
            (state.desktop is DesktopState.Running || state.desktop is DesktopState.Starting),
        update = (c.current?.id?.ifEmpty { null } ?: state.status?.current?.manifestDigest?.takeIf { selected })
            .let { state.news[ref]?.differsFrom(it, state.status?.current?.deployedAt?.takeIf { selected }) == true },
        insecure = if (selected && state.status?.current != null) state.status.current.insecure
            else state.trustLoaded && state.trustMembers.any { it.name == c.name && it.trusted == false },
    )
}

/** "18 Nov" from an RFC 3339 time; the raw text if it doesn't parse. */
fun shortDate(iso: String?): String? = iso?.let {
    runCatching { OffsetDateTime.parse(it).format(DateTimeFormatter.ofPattern("d MMM", Locale.US)) }.getOrDefault(it)
}

/** `https://github.com/projectbluefin/common/...` -> `projectbluefin`. */
internal fun signer(subject: String?): String? = subject?.let {
    Regex("^https://github\\.com/([^/]+)/").find(it)?.groupValues?.get(1) ?: it.takeIf { s -> s.length <= 40 }
}

internal fun plural(n: Int, one: String) = "$n $one" + if (n == 1) "" else "s"

/**
 * Home: the containers. On a phone it is the list, and a container opens on its own screen with tabs.
 * From [LIST_DETAIL_WIDTH] up, the list and the selected container sit side by side.
 */
@Composable
fun HomeScreen(
    state: ServiceState,
    onOpenTerminal: () -> Unit,
    onOpenDesktop: () -> Unit,
    /** Opens the desktop of a container other than the shown one. */
    onOpenDesktopOf: (String) -> Unit = {},
    /** Opens an app inside the desktop; returns why it can't, or null. */
    onOpenInside: (AppEntry) -> String? = { null },
    onConfigureDesktop: () -> Unit,
    onUpgrade: () -> Unit,
    onRollback: () -> Unit,
    onSwitch: () -> Unit,
    onRefresh: () -> Unit,
    onSelectContainer: (String) -> Unit = {},
    /** Opens the new container screen. */
    onNewContainer: () -> Unit = {},
    onRemoveContainer: (name: String, onDone: (String?) -> Unit) -> Unit = { _, _ -> },
    onRootMode: (Boolean) -> Unit = {},
    onDirectLauncher: (Boolean) -> Unit = {},
    /** Opens the selected container's Android files settings. */
    onStorage: () -> Unit = {},
    /** Opens the screen that shows what the selected container reads under `/run/android`. */
    onAndroidState: () -> Unit = {},
    onLogs: () -> Unit = {},
    onAccess: () -> Unit = {},
    /** Opens one of the selected container's apps on its own; returns why it can't, or null. */
    onOpenApp: (AppEntry) -> String? = { null },
    /** False where the navigation rail carries the New container button instead. */
    newInList: Boolean = true,
    /** Told when a phone shows one container on its own screen, so the navigation bar steps aside. */
    onDetailShown: (Boolean) -> Unit = {},
    /** Previews open a container or a tab with these; the app starts on the list. */
    initialDetail: Boolean = false,
    initialTab: ContainerTab = ContainerTab.Overview,
    /** Each new value opens the selected container's own screen, for a link that named it. */
    openDetail: Int = 0,
    free: Long = freeBytes(),
    /** Under the list's heading, such as what driving does in a parked car. */
    listNote: (@Composable () -> Unit)? = null,
    /** Closes a container's desktop, apps and terminals, once the person has said so. */
    onStopContainer: (String) -> Unit = {},
    /** Opens where a container is backed up. */
    onBackup: () -> Unit = {},
    /** Opens a container's files in Android's Files app; null where they aren't offered there. */
    onBrowse: ((String) -> Unit)? = null,
    /** What a container takes on this device, read off the main thread; null while it can't be told. */
    use: suspend (String) -> io.github.keplersj.selkie.storage.ContainerUse? = { null },
    storageUsed: suspend () -> Long? = { null },
    /** The Android folders a container sees as its own, by name. */
    sharedFolders: (String) -> List<String> = { emptyList() },
    /** How many home screen icons open a container's apps. */
    pinned: (String) -> Int = { 0 },
    /** Each new value puts the cursor in the list's search (Ctrl+F). */
    searchRequest: Int = 0,
    onCheckUpdates: () -> Unit = {},
    backgroundChecks: Boolean = true,
    onBackgroundChecks: (Boolean) -> Unit = {},
) {
    var checksOn by remember { mutableStateOf(backgroundChecks) }
    var detail by rememberSaveable { mutableStateOf(initialDetail) }
    LaunchedEffect(openDetail) { if (openDetail > 0) detail = true }
    var tab by rememberSaveable { mutableStateOf(initialTab) }
    var removing by remember { mutableStateOf<String?>(null) }
    var removeError by remember { mutableStateOf<String?>(null) }
    var stopping by remember { mutableStateOf<String?>(null) }
    val list = summaries(state)

    val open: (String) -> Unit = { name ->
        if (name != state.container) { onSelectContainer(name); tab = ContainerTab.Overview }
        detail = true
    }
    val terminal: (String) -> Unit = { name -> if (name != state.container) onSelectContainer(name); onOpenTerminal() }
    val bootContext = androidx.compose.ui.platform.LocalContext.current
    val bootPrefs = remember { bootContext.getSharedPreferences(io.github.keplersj.selkie.service.SessionService.PREFS, android.content.Context.MODE_PRIVATE) }
    var startAtBoot by remember(state.container) {
        mutableStateOf(io.github.keplersj.selkie.platform.StartAtBoot.enabled(bootPrefs, state.container))
    }
    var androidApps by remember(state.container) {
        mutableStateOf(io.github.keplersj.selkie.link.AndroidApps.enabled(bootPrefs, state.container))
    }
    val actions = DetailActions(
        androidApps = androidApps,
        androidAppCount = androidx.compose.runtime.produceState<Int?>(null, androidApps) {
            value = if (!androidApps) null else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { io.github.keplersj.selkie.link.AndroidApps.installed(bootContext).size }.getOrNull() }
        }.value,
        onAndroidApps = { io.github.keplersj.selkie.link.AndroidApps.set(bootPrefs, state.container, it); androidApps = it },
        startAtBoot = startAtBoot,
        onStartAtBoot = { io.github.keplersj.selkie.platform.StartAtBoot.set(bootPrefs, state.container, it); startAtBoot = it },
        onOpenTerminal = onOpenTerminal, onOpenDesktop = onOpenDesktop, onOpenInside = onOpenInside, onConfigureDesktop = onConfigureDesktop,
        onUpgrade = onUpgrade, onRollback = onRollback, onChangeImage = onSwitch,
        onRemove = { removing = state.container }, onRootMode = onRootMode, onDirectLauncher = onDirectLauncher, onRefresh = onRefresh,
        onOpenApp = onOpenApp, onStorage = onStorage, onAndroidState = onAndroidState, onLogs = onLogs, onAccess = onAccess,
        onStop = { stopping = state.container }, onBackup = onBackup,
        onCheck = onCheckUpdates, onUpdatesTab = { tab = ContainerTab.Updates },
        backgroundChecks = checksOn, onBackgroundChecks = { checksOn = it; onBackgroundChecks(it) },
        onBrowse = onBrowse?.let { browse -> { browse(state.container) } },
        sharedFolders = sharedFolders(state.container),
        use = androidx.compose.runtime.produceState<io.github.keplersj.selkie.storage.ContainerUse?>(null, state.container, state.status, detail) {
            value = use(state.container)
        }.value,
    )

    val used = androidx.compose.runtime.produceState<Long?>(null, state.containers, state.operation is Operation.Running) {
        if (state.operation !is Operation.Running) value = storageUsed()
    }.value
    val remove: (String) -> Unit = { name -> removing = name }
    val fold = LocalFold.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= LIST_DETAIL_WIDTH
        val listPane: @Composable (Modifier, Boolean) -> Unit = { m, w ->
            ContainerList(list, state, wide = w, free = free, error = removeError,
                onOpen = open, onTerminal = terminal, onDesktop = { n -> if (n == state.container) onOpenDesktop() else onOpenDesktopOf(n) }, onNew = onNewContainer,
                onRemove = remove, onStop = { stopping = it }, onSetUpDesktop = onConfigureDesktop,
                searchRequest = searchRequest, newButton = newInList, note = listNote, modifier = m, used = used)
        }
        val detailPanel: @Composable (Modifier) -> Unit = { m ->
            Surface(m, shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                BoxWithConstraints {
                    ContainerDetail(state, tab, { tab = it }, actions, wide = true, onBack = null,
                        columns = maxWidth >= DETAIL_COLUMNS_WIDTH)
                }
            }
        }
        when {
            list.isEmpty() && state.statusError == null -> EmptyContainers(free, onNewContainer)
            // Open like a book: the list on one half and the container on the other, nothing across the hinge.
            fold?.book == true -> HingePanes(fold,
                first = { listPane(Modifier.fillMaxSize(), true) },
                second = { detailPanel(Modifier.fillMaxSize().padding(top = 16.dp, start = 12.dp, end = 16.dp, bottom = 16.dp)) })
            wide -> Row(Modifier.fillMaxSize()) {
                listPane(Modifier.width(392.dp).fillMaxHeight(), true)
                detailPanel(Modifier.weight(1f).fillMaxHeight().padding(top = 16.dp, end = 16.dp, bottom = 16.dp))
            }
            detail -> {
                DisposableEffect(Unit) { onDetailShown(true); onDispose { onDetailShown(false) } }
                ContainerDetail(state, tab, { tab = it }, actions, wide = false, onBack = { detail = false })
            }
            else -> listPane(Modifier.fillMaxSize(), false)
        }
    }

    stopping?.let { name ->
        val running = list.firstOrNull { it.name == name }?.takeIf { it.running }
        if (running == null) stopping = null
        else StopContainerDialog(running, onDismiss = { stopping = null }, onConfirm = { stopping = null; onStopContainer(name) })
    }

    removing?.let { name ->
        val summary = list.firstOrNull { it.name == name }
        RemoveDialog(
            yourFiles = androidx.compose.runtime.produceState<Long?>(null, name) { value = use(name)?.yourFiles }.value,
            icons = remember(name) { pinned(name) },
            onBackup = { removing = null; onBackup() },
            name = name,
            summary = summary,
            sharedWith = list.filter { it.name != name && summary?.imageRef != null && it.imageRef == summary.imageRef }
                .map { it.name },
            busy = state.operation is Operation.Running,
            onDismiss = { removing = null },
            onConfirm = {
                removing = null; removeError = null; detail = false
                onRemoveContainer(name) { removeError = it }
            },
        )
    }
}

private class DetailActions(
    val onOpenTerminal: () -> Unit,
    val onOpenDesktop: () -> Unit,
    val onOpenInside: (AppEntry) -> String? = { null },
    val onConfigureDesktop: () -> Unit,
    val onUpgrade: () -> Unit,
    val onRollback: () -> Unit,
    val onChangeImage: () -> Unit,
    val onRemove: () -> Unit,
    val onRootMode: (Boolean) -> Unit,
    val onDirectLauncher: (Boolean) -> Unit = {},
    val onRefresh: () -> Unit,
    val onOpenApp: (AppEntry) -> String?,
    val onStorage: () -> Unit = {},
    val onAndroidState: () -> Unit = {},
    val onLogs: () -> Unit = {},
    val onAccess: () -> Unit = {},
    val onStop: () -> Unit = {},
    val onBackup: () -> Unit = {},
    val onBrowse: (() -> Unit)? = null,
    /** What the selected container takes, once it is known. */
    val use: io.github.keplersj.selkie.storage.ContainerUse? = null,
    val sharedFolders: List<String> = emptyList(),
    /** Whether the selected container starts with the phone, and the switch for it. */
    val startAtBoot: Boolean = false,
    val onStartAtBoot: (Boolean) -> Unit = {},
    /** Whether Android's apps are listed in the selected container's app grid. */
    val androidApps: Boolean = false,
    val onAndroidApps: (Boolean) -> Unit = {},
    /** How many Android apps there are to list; null while they are counted. */
    val androidAppCount: Int? = null,
    val onCheck: () -> Unit = {},
    val onUpdatesTab: () -> Unit = {},
    val backgroundChecks: Boolean = true,
    val onBackgroundChecks: (Boolean) -> Unit = {},
)

/** The desktop belongs to another container. Selkie runs one desktop at a time. */
internal fun desktopElsewhere(state: ServiceState): String? =
    state.desktopContainer?.takeIf { it != state.container && state.desktop !is DesktopState.Stopped }

/**
 * The desktop [name]'s card offers to open, or null: the shown container's as just read, another's as it was last
 * seen. None while a different container's desktop is open.
 */
internal fun desktopOffered(state: ServiceState, name: String): String? {
    if (state.desktop !is DesktopState.Stopped && state.desktopContainer.let { it != null && it != name }) return null
    if (name != state.container || !state.statusLoaded) return state.desktopNames[name]
    return state.graphical?.takeIf { it.configured }?.let { it.name ?: "Desktop" }
}

// ---------------------------------------------------------------- list

@Composable
private fun ContainerList(
    list: List<ContainerSummary>,
    state: ServiceState,
    wide: Boolean,
    free: Long,
    error: String?,
    onOpen: (String) -> Unit,
    onTerminal: (String) -> Unit,
    onDesktop: (String) -> Unit,
    onNew: () -> Unit,
    onRemove: (String) -> Unit,
    onStop: (String) -> Unit,
    onSetUpDesktop: () -> Unit,
    searchRequest: Int,
    newButton: Boolean,
    note: (@Composable () -> Unit)?,
    modifier: Modifier = Modifier,
    /** What Selkie takes on this device; null while it is measured. */
    used: Long? = null,
) {
    val running = list.count { it.running }
    var query by rememberSaveable { mutableStateOf("") }
    val searchFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    // A short list is quicker to read than to search, unless the keyboard shortcut asked for it.
    val searchable = list.size >= SEARCH_FROM || searchRequest > 0 || query.isNotEmpty()
    LaunchedEffect(searchRequest) { if (searchRequest > 0) runCatching { searchFocus.requestFocus() } }
    val shown = if (searchable) matching(list, query) else list
    Box(modifier) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).topInsetInside()
                .padding(start = 16.dp, end = if (wide) 12.dp else 16.dp, top = 8.dp, bottom = if (wide) 24.dp else 104.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.padding(start = 4.dp, top = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Containers", Modifier.semantics { heading() },
                    style = if (wide) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.displaySmall)
                MutedText(listOfNotNull(plural(list.size, "container"), if (running > 0) "$running running" else null,
                    used?.let { "${formatBytes(it)} used" }, "${formatBytes(free)} free").joinToString(" · "))
            }
            if (wide && newButton) {
                Button(onClick = onNew, Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                    Icon(SelkieIcons.Plus, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("New container")
                }
            }
            note?.invoke()
            error?.let { SelkieCard(Modifier.fillMaxWidth(), tone = CardTone.Error) { Text("Could not remove the container: $it") } }
            state.statusError?.let { SelkieCard(Modifier.fillMaxWidth(), tone = CardTone.Error) { Text("Could not read status: $it") } }
            if (searchable) androidx.compose.material3.OutlinedTextField(query, { query = it }, singleLine = true,
                modifier = Modifier.fillMaxWidth().focusRequester(searchFocus),
                shape = RoundedCornerShape(28.dp),
                leadingIcon = { Icon(SelkieIcons.Search, contentDescription = null) },
                trailingIcon = if (query.isEmpty()) null else ({
                    IconButton(onClick = { query = "" }) { Icon(SelkieIcons.Close, contentDescription = "Clear the search") }
                }),
                label = { Text("Search containers") })
            if (shown.isEmpty()) MutedText("No container matches \"$query\".", Modifier.padding(horizontal = 4.dp))
            for (c in shown) {
                ContainerCard(c, state, highlighted = wide && c.name == state.container,
                    onOpen = { onOpen(c.name) }, onTerminal = { onTerminal(c.name) }, onDesktop = { onDesktop(c.name) },
                    onRemove = { onRemove(c.name) }, onStop = { onStop(c.name) }, onSetUpDesktop = onSetUpDesktop,
                    sharedWith = list.filter { it.name != c.name && it.imageRef == c.imageRef }.map { it.name })
            }
        }
        if (!wide && newButton) {
            ExtendedFloatingActionButton(
                onClick = onNew,
                icon = { Icon(SelkieIcons.Plus, contentDescription = null) },
                text = { Text("New container") },
                modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
                shape = RoundedCornerShape(20.dp),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
private fun ContainerCard(
    c: ContainerSummary,
    state: ServiceState,
    highlighted: Boolean,
    onOpen: () -> Unit,
    onTerminal: () -> Unit,
    onDesktop: () -> Unit,
    onRemove: () -> Unit,
    onStop: () -> Unit,
    onSetUpDesktop: () -> Unit,
    /** The other containers made from the same image. */
    sharedWith: List<String>,
) {
    val graphical = state.graphical.takeIf { c.name == state.container && state.statusLoaded }
    val offered = desktopOffered(state, c.name)
    val canDesktop = offered != null
    val terminalFirst = c.name == state.container && state.sessionPick.chosen == SessionChoice.TERMINAL
    val canSetUp = graphical?.configured == false
    val shape = MaterialTheme.shapes.extraLarge
    var menu by remember { mutableStateOf(false) }
    // The same choices as the right-click menu, for screen readers and switch access.
    val menuActions = buildList {
        add(CustomAccessibilityAction("Open a terminal") { onTerminal(); true })
        if (canDesktop) add(CustomAccessibilityAction("Open the desktop") { onDesktop(); true })
        if (canSetUp) add(CustomAccessibilityAction("Set up the desktop") { onSetUpDesktop(); true })
        if (c.running) add(CustomAccessibilityAction("Stop ${c.name}") { onStop(); true })
        add(CustomAccessibilityAction("Remove ${c.name}") { onRemove(); true })
    }
    Box {
    SelkieCard(
        Modifier.fillMaxWidth().clip(shape)
            .onSecondaryClick { menu = true }
            // Touch and hold opens the same menu a right-click does.
            .combinedClickable(onClickLabel = "Open ${c.name}", onLongClickLabel = "Show actions", onLongClick = { menu = true }, onClick = onOpen)
            .semantics { customActions = menuActions },
        tone = if (highlighted) CardTone.Selected else CardTone.Default,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            ImageMark(c.name, c.imageRef)
            Column(Modifier.weight(1f)) {
                Text(c.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                MutedText(imageWithTag(c.imageRef) + if (sharedWith.isEmpty()) "" else " · shares the image with ${sharedWith.joinToString()}")
            }
            if (c.running) StatusChip("Running", tone = ChipTone.Ok) else StatusChip("Stopped")
        }
        val chips = buildList {
            if (c.desktop) add(Triple(graphical?.name ?: state.desktopNames[c.name] ?: "Desktop", SelkieIcons.Desktop, ChipTone.Neutral))
            if (c.terminals > 0) add(Triple(plural(c.terminals, "terminal"), SelkieIcons.Terminal, ChipTone.Neutral))
            if (c.update) add(Triple("Update available", SelkieIcons.Upgrade, ChipTone.Secondary))
            if (c.insecure) add(Triple("Unsigned image", SelkieIcons.Warn, ChipTone.Bad))
        }
        if (chips.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((text, icon, tone) in chips) StatusChip(text, tone = tone, icon = icon)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (canDesktop) {
                val shape = RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp, topEnd = 8.dp, bottomEnd = 8.dp)
                val label: @Composable RowScope.() -> Unit = {
                    Icon(SelkieIcons.Desktop, contentDescription = null, Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp)); Text("Desktop")
                }
                if (terminalFirst) FilledTonalButton(onClick = onDesktop, Modifier.weight(1f).then(if (c.name == state.container) Modifier.testTag(OPEN_DESKTOP_TAG) else Modifier), shape = shape, content = label)
                else Button(onClick = onDesktop, Modifier.weight(1f).then(if (c.name == state.container) Modifier.testTag(OPEN_DESKTOP_TAG) else Modifier), shape = shape, content = label)
            }
            val terminalLabel: @Composable RowScope.() -> Unit = {
                Icon(SelkieIcons.Terminal, contentDescription = null, Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp)); Text("Terminal")
            }
            // Terminal is the card's main action when there's no desktop to open, so it gets the filled style;
            // a tonal button would melt into a selected card.
            if (canDesktop && !terminalFirst) FilledTonalButton(onClick = onTerminal, Modifier.weight(1f),
                shape = RoundedCornerShape(topStart = 8.dp, bottomStart = 8.dp, topEnd = 24.dp, bottomEnd = 24.dp),
                content = terminalLabel)
            else Button(onClick = onTerminal, Modifier.weight(1f), shape = RoundedCornerShape(24.dp), content = terminalLabel)
            if (canSetUp) OutlinedButton(onClick = onSetUpDesktop, Modifier.weight(1f), shape = RoundedCornerShape(24.dp)) {
                Text("Set up desktop")
            }
        }
    }
    // Right-click (mouse or trackpad) opens the container's menu, like on a desktop.
    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
        DropdownMenuItem(text = { Text("Open") }, onClick = { menu = false; onOpen() })
        DropdownMenuItem(text = { Text("Open a terminal") }, onClick = { menu = false; onTerminal() },
            leadingIcon = { Icon(SelkieIcons.Terminal, null) })
        if (canDesktop) DropdownMenuItem(text = { Text("Open the desktop") }, onClick = { menu = false; onDesktop() },
            leadingIcon = { Icon(SelkieIcons.Desktop, null) })
        if (canSetUp) DropdownMenuItem(text = { Text("Set up the desktop") }, onClick = { menu = false; onSetUpDesktop() },
            leadingIcon = { Icon(SelkieIcons.Desktop, null) })
        HorizontalDivider()
        if (c.running) DropdownMenuItem(text = { Text("Stop…") }, onClick = { menu = false; onStop() },
            leadingIcon = { Icon(SelkieIcons.Stop, null) })
        DropdownMenuItem(text = { Text("Remove…") }, onClick = { menu = false; onRemove() },
            leadingIcon = { Icon(SelkieIcons.Trash, null) })
    }
    }
}

/** Calls [onClick] on a secondary (right) button press and keeps it from also counting as a tap. */
private fun Modifier.onSecondaryClick(onClick: () -> Unit): Modifier = composed {
    val current by rememberUpdatedState(onClick)
    pointerInput(Unit) {
        awaitEachGesture {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                event.changes.forEach { it.consume() }
                current()
            }
        }
    }
}

/** No container has an image yet: say what a container is, and make one. */
@Composable
private fun EmptyContainers(free: Long, onNew: () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).topInsetInside().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text("Containers", Modifier.padding(start = 4.dp, top = 8.dp).semantics { heading() },
            style = MaterialTheme.typography.displaySmall)
        Column(
            Modifier.widthIn(max = 480.dp).fillMaxWidth().align(Alignment.CenterHorizontally)
                .padding(horizontal = 16.dp, vertical = 64.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Mark(size = 96.dp) { Icon(SelkieIcons.Containers, contentDescription = null, Modifier.size(44.dp)) }
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("No containers yet", style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
                MutedText("A container is a full Linux system from an image, with its own home folder. " +
                    ImageCatalog.emptyStateLead(),
                    style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
            }
            Button(onClick = onNew, Modifier.fillMaxWidth().heightIn(min = 72.dp), shape = MaterialTheme.shapes.extraLarge) {
                Icon(SelkieIcons.Plus, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("New container", style = MaterialTheme.typography.titleMedium)
            }
            MutedText("Images are a few gigabytes. You have ${formatBytes(free)} free.", textAlign = TextAlign.Center)
        }
    }
}

// ---------------------------------------------------------------- one container

@Composable
private fun ContainerDetail(
    state: ServiceState,
    tab: ContainerTab,
    onTab: (ContainerTab) -> Unit,
    actions: DetailActions,
    wide: Boolean,
    /** Null where the list is beside it. */
    onBack: (() -> Unit)?,
    /** Status and "What works here" side by side; off when the pane is too narrow, as on half a fold. */
    columns: Boolean = wide,
) {
    if (onBack != null) BackHandler(onBack = onBack)
    val cur = state.status?.current
    val running = state.sessions.any { it.container == state.container && it.running } ||
        (state.desktopContainer == state.container && state.desktop !is DesktopState.Stopped)
    Column(Modifier.fillMaxSize()) {
        if (onBack != null) SelkieTopBar(title = null, navIcon = SelkieIcons.Back, navLabel = "Back to containers", onNav = onBack) {
            MoreActions(running, actions, busy = state.operation is Operation.Running)
        }
        Column(
            Modifier.fillMaxSize().pageScroll()
                .padding(horizontal = if (wide) 24.dp else 16.dp, vertical = if (wide) 24.dp else 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                ContainerMark(state.container, size = 64.dp)
                Column(Modifier.weight(1f)) {
                    Text(state.container, Modifier.semantics { heading() },
                        style = if (wide) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.displaySmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (wide && cur != null) Text(cur.imageRef, style = MonoStyle, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    else MutedText(imageTitle(cur?.imageRef) + " · " + if (running) "running" else "stopped")
                }
                if (wide) MoreActions(running, actions, busy = state.operation is Operation.Running)
                // On a foldable's half there's no room beside the name; it stays under More.
                if (wide && LocalFold.current?.book != true) OutlinedButton(onClick = actions.onRemove, enabled = state.operation !is Operation.Running,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                    Icon(SelkieIcons.Trash, contentDescription = null, Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp)); Text("Remove…")
                }
            }
            Tabs(tab, onTab)
            when {
                !state.statusLoaded -> Box(Modifier.fillMaxWidth().padding(32.dp), Alignment.Center) { CircularProgressIndicator() }
                tab == ContainerTab.Overview -> Overview(state, actions, columns)
                tab == ContainerTab.Apps -> AppsTab(state.container, state.apps, state.appsError,
                    installed = cur != null, onOpen = actions.onOpenApp, onOpenInside = actions.onOpenInside,
                    hasDesktop = state.graphical?.configured == true && desktopElsewhere(state) == null)
                tab == ContainerTab.Updates -> Updates(state, actions)
                else -> Settings(state, actions)
            }
        }
    }
}

/** The canvas's pill tabs, read as tabs by TalkBack. */
@Composable
private fun Tabs(tab: ContainerTab, onTab: (ContainerTab) -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (t in ContainerTab.entries) {
            val on = t == tab
            Box(
                Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(24.dp))
                    .background(if (on) cs.secondaryContainer else Color.Transparent)
                    .selectable(selected = on, role = Role.Tab, onClick = { onTab(t) })
                    .padding(horizontal = 14.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(t.label, style = MaterialTheme.typography.labelLarge,
                    color = if (on) cs.onSecondaryContainer else cs.onSurfaceVariant)
            }
        }
    }
}

/** A 72dp button with a title, a second line and a chevron, as on the container overview. */
@Composable
private fun BigAction(
    title: String,
    supporting: String,
    icon: ImageVector,
    primary: Boolean,
    shape: RoundedCornerShape,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val content: @Composable RowScope.() -> Unit = {
        Icon(icon, contentDescription = null)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(supporting, style = MaterialTheme.typography.labelMedium)
        }
        Icon(SelkieIcons.Chevron, contentDescription = null)
    }
    val m = modifier.fillMaxWidth().heightIn(min = 72.dp)
    val pad = PaddingValues(horizontal = 24.dp, vertical = 12.dp)
    if (primary) Button(onClick = onClick, modifier = m, shape = shape, contentPadding = pad, content = content)
    else FilledTonalButton(onClick = onClick, modifier = m, shape = shape, contentPadding = pad, content = content)
}

@Composable
private fun Overview(state: ServiceState, a: DetailActions, wide: Boolean) {
    val cur = state.status?.current
    if (cur == null) {
        SelkieCard(Modifier.fillMaxWidth(), tone = CardTone.Outlined) {
            Text("Nothing is installed in this container", style = MaterialTheme.typography.titleMedium)
            MutedText("Choose an image for it, or remove it.")
            Button(onClick = a.onChangeImage) { Text("Choose image") }
        }
        return
    }
    val graphical = state.graphical
    val terminals = state.sessions.count { it.container == state.container && it.running }
    val other = desktopElsewhere(state)
    val desktopHere = state.desktopContainer == state.container &&
        (state.desktop is DesktopState.Running || state.desktop is DesktopState.Starting)
    val top = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp, bottomStart = 12.dp, bottomEnd = 12.dp)
    val bottom = RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp, bottomStart = 28.dp, bottomEnd = 28.dp)

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when {
            graphical == null -> {}
            graphical.configured && other == null -> BigAction(
                title = if (desktopHere) "Return to desktop" else "Open desktop",
                supporting = ((if (desktopHere) state.desktopSession else null) ?: sessionName(state) ?: "Desktop") +
                    if (desktopHere) " · " + (if (state.desktop is DesktopState.Starting) "starting"
                        else tvRunningFor(state.desktopStartedAt, android.os.SystemClock.elapsedRealtime())) else "",
                icon = SelkieIcons.Desktop, primary = state.sessionPick.chosen != SessionChoice.TERMINAL, shape = top, onClick = a.onOpenDesktop,
                modifier = Modifier.testTag(OPEN_DESKTOP_TAG))
            graphical.configured -> SelkieCard(Modifier.fillMaxWidth(), tone = CardTone.Outlined, shape = top) {
                Text("The desktop is open in $other", style = MaterialTheme.typography.titleMedium)
                MutedText("Selkie shows one desktop at a time. Stop it there to open this one.")
            }
            else -> BigAction("Set up a desktop", "This image doesn't say how to start one",
                SelkieIcons.Desktop, primary = false, shape = top, onClick = a.onConfigureDesktop)
        }
        BigAction(
            title = "Terminals",
            supporting = if (terminals > 0) "$terminals open · return or start another" else "Open a terminal",
            icon = SelkieIcons.Terminal, primary = graphical?.configured != true || state.sessionPick.chosen == SessionChoice.TERMINAL,
            shape = if (graphical == null) RoundedCornerShape(28.dp) else bottom,
            onClick = a.onOpenTerminal)
    }

    if (summaries(state).any { it.name == state.container && it.update }) Group {
        GroupItem("Update available", supporting = "A newer ${imageTitle(cur.imageRef)} was published",
            leading = { Icon(SelkieIcons.Upgrade, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
            trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) }, onClick = a.onUpdatesTab)
    }
    val status: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle("Status")
            Group {
                SignatureItem(cur)
                cur.stats?.let {
                    val files = String.format(Locale.US, "%,d", it.files) + " files"
                    val u = a.use
                    if (u != null) GroupItem("${formatBytes(u.total)} on this device",
                        supporting = "${formatBytes(u.system)} system · ${formatBytes(u.yourFiles)} your files",
                        leading = { Icon(SelkieIcons.Storage, contentDescription = null) })
                    else GroupItem("${formatBytes(it.bytesOnDisk)} on this device", supporting = "System image · $files",
                        leading = { Icon(SelkieIcons.Storage, contentDescription = null) })
                }
                if (state.trustLoaded) AccessItem(Trust.level(state.container, state.trustMembers, state.trustChoices), a.onAccess)
            }
        }
    }
    val works: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle("What works here")
            Group {
                GroupItem("Homebrew, networking and the session bus",
                    leading = { Icon(SelkieIcons.Check, contentDescription = null) })
                GroupItem("sudo asks Selkie first",
                    supporting = "Root commands wait until you allow them on this device",
                    leading = { Icon(SelkieIcons.Root, contentDescription = null) })
                if (state.rootMode) GroupItem("Root mode",
                    supporting = "Runs through this phone's root, sealed off from your other containers",
                    leading = { Icon(SelkieIcons.Root, contentDescription = null) })
                if (!state.rootMode) GroupItem("Flatpak apps run without their own sandbox",
                    supporting = "Android gives apps none to hand out, so a Flatpak can reach what this container can",
                    leading = { Icon(SelkieIcons.Check, contentDescription = null) })
                GroupItem("Podman doesn't work here",
                    supporting = "Containers inside a container need more than Android gives Selkie. Make another container instead.",
                    leading = { Icon(SelkieIcons.Block, contentDescription = null) })
            }
        }
    }
    if (wide) Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Box(Modifier.weight(1f)) { status() }
        Box(Modifier.weight(1f)) { works() }
    } else { status(); works() }

    if (terminals > 0 || desktopHere) {
        OutlinedButton(onClick = a.onStop, Modifier.fillMaxWidth().heightIn(min = 56.dp),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
            Icon(SelkieIcons.Stop, contentDescription = null, Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp)); Text("Stop container…")
        }
        MutedText("Stopping closes " + ContainerTile.closes(RunRecord(state.container, desktopHere, terminals = terminals)) +
            " and the services behind them. It asks first.", Modifier.padding(horizontal = 4.dp))
    }
}

/** Where the container stands with Android, on its Overview; opens the whole answer. */
@Composable
private fun AccessItem(level: TrustLevel, onAccess: () -> Unit) {
    val (title, line) = when (level) {
        TrustLevel.Connected -> "Connected to Android" to "Apps, files, notifications and clipboard are shared"
        TrustLevel.Trusted -> "Not connected to Android" to "Its Linux apps stay inside Selkie"
        TrustLevel.Unsigned -> "Nothing of Android's is shared" to "An unsigned image keeps it that way"
    }
    GroupItem(title, supporting = line, leading = { Icon(SelkieIcons.Open, contentDescription = null) },
        trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) }, onClick = onAccess)
}

/** The container's less common actions, behind one button. */
@Composable
private fun MoreActions(running: Boolean, a: DetailActions, busy: Boolean) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(SelkieIcons.More, contentDescription = "More container actions") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (running) DropdownMenuItem(text = { Text("Stop…") }, onClick = { open = false; a.onStop() },
                leadingIcon = { Icon(SelkieIcons.Stop, null) })
            DropdownMenuItem(text = { Text("Back up") }, onClick = { open = false; a.onBackup() },
                leadingIcon = { Icon(SelkieIcons.Download, null) })
            DropdownMenuItem(text = { Text("Logs") }, onClick = { open = false; a.onLogs() },
                leadingIcon = { Icon(SelkieIcons.Logs, null) })
            DropdownMenuItem(text = { Text("Refresh status") }, onClick = { open = false; a.onRefresh() })
            DropdownMenuItem(text = { Text("Remove…") }, enabled = !busy, onClick = { open = false; a.onRemove() },
                leadingIcon = { Icon(SelkieIcons.Trash, null) })
        }
    }
}

/** Confirms closing everything a container has open. */
@Composable
internal fun StopContainerDialog(c: ContainerSummary, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(SelkieIcons.Stop, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
        title = { Text("Stop ${c.name}?") },
        text = { Text("This closes " + ContainerTile.closes(RunRecord(c.name, c.desktop, terminals = c.terminals)) +
            ", and its background services stop with them. Anything unsaved is lost. Your files stay.") },
        confirmButton = { TextButton(onClick = onConfirm,
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Stop") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Keep running") } },
    )
}

/** From this many containers on, the list has a search field. */
internal const val SEARCH_FROM = 5

/** The containers whose name or image holds every word of [query]. */
internal fun matching(list: List<ContainerSummary>, query: String): List<ContainerSummary> {
    val words = query.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() }
    return list.filter { c -> words.all { it in "${c.name} ${imageTitle(c.imageRef)} ${c.imageRef.orEmpty()}".lowercase(Locale.ROOT) } }
}

@Composable
private fun SignatureItem(d: Deployment) {
    val sig = d.signature
    val cs = MaterialTheme.colorScheme
    when {
        d.insecure || sig?.verified == false -> GroupItem("Unsigned image",
            supporting = "Installed without a signature check, so Selkie can't tell who made it",
            leading = { Icon(SelkieIcons.Warn, contentDescription = null, tint = cs.error) })
        sig?.verified == true -> GroupItem("Trusted image",
            supporting = (signer(sig.subject)?.let { "Signed by $it, " } ?: "Signature ") + SIGNATURE_TIMING,
            leading = { Icon(SelkieIcons.Shield, contentDescription = null, tint = cs.primary) })
        else -> GroupItem("Signature not recorded", supporting = "An older Selkie installed this version",
            leading = { Icon(SelkieIcons.Shield, contentDescription = null) })
    }
}

@Composable
private fun Updates(state: ServiceState, a: DetailActions) {
    val cur = state.status?.current
    val prev = state.status?.previous
    val clipboard = LocalClipboardManager.current
    var confirmRollback by remember { mutableStateOf(false) }
    val busy = state.operation is Operation.Running
    val news = cur?.let { state.news[it.imageRef] }

    if (cur != null && news?.differsFrom(cur.manifestDigest, cur.deployedAt) == true) SelkieCard(Modifier.fillMaxWidth(), tone = CardTone.Selected) {
        Text("Update available", style = MaterialTheme.typography.titleLarge)
        Text("${imageTitle(cur.imageRef)} published a newer version" + (shortDate(news.published.created)?.let { " on $it" } ?: "") +
            ". Your files and settings are kept. If something breaks you can go back to the version you have now.")
        if (news.published.bytes > 0) MutedText("At most ${formatBytes(news.published.bytes)} to download. Parts you already have are skipped.")
        val need = updateNeeds(cur.stats?.bytesOnDisk, news.published.bytes)
        val free = freeBytes()
        if (need != null && mayNotFit(need, free)) Text("This may not fit. The new version is stored beside the one you have, which stays " +
            "so you can go back. That can take ${formatBytes(need)}, and this device has ${formatBytes(free)} free. " +
            "An update that runs out of space stops, and nothing in the container is changed.",
            color = MaterialTheme.colorScheme.error)
        Button(onClick = a.onUpgrade, Modifier.fillMaxWidth().heightIn(min = 56.dp), enabled = !busy) { Text("Update") }
    }

    SectionTitle("Versions on this device")
    Group {
        if (cur == null) GroupItem("Nothing installed", muted = true)
        else GroupItem("In use" + (shortDate(cur.deployedAt)?.let { " · installed $it" } ?: ""),
            supporting = listOfNotNull(cur.shortDigest, cur.stats?.takeIf { it.files > 0 }?.let {
                "${formatBytes(it.bytesOnDisk)} · ${String.format(Locale.US, "%,d", it.files)} files" }).joinToString(" · "),
            leading = { Icon(SelkieIcons.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
            trailing = {
                IconButton(onClick = { clipboard.setText(AnnotatedString(cur.manifestDigest)) }) {
                    Icon(SelkieIcons.Copy, contentDescription = "Copy version id")
                }
            })
        if (prev != null) GroupItem("Previous" + (shortDate(prev.deployedAt)?.let { " · installed $it" } ?: ""),
            supporting = prev.shortDigest + " · kept so you can go back",
            leading = { Icon(SelkieIcons.Rollback, contentDescription = null) },
            trailing = { OutlinedButton(onClick = { confirmRollback = true }, enabled = !busy) { Text("Go back…") } })
    }

    SectionTitle("Image")
    Group {
        if (cur != null) {
            DetailItem("Follows", cur.imageRef, mono = true)
            GroupItem("Check for updates",
                supporting = when {
                    state.checkingUpdates -> "Asking the registry…"
                    '@' in cur.imageRef -> "This image is pinned to one version, so it never changes"
                    news == null -> "Not checked yet"
                    else -> (if (news.differsFrom(cur.manifestDigest, cur.deployedAt)) "" else "You have the newest version · ") +
                        "last checked ${whenText(news.checkedAt).replaceFirstChar { it.lowercase() }}"
                },
                leading = { Icon(SelkieIcons.Upgrade, contentDescription = null) },
                // the whole row checks, not only the small button at its end
                onClick = a.onCheck.takeIf { !state.checkingUpdates && '@' !in cur.imageRef }, onClickLabel = "Check now",
                trailing = {
                    if (state.checkingUpdates) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
                    else TextButton(onClick = a.onCheck, enabled = '@' !in cur.imageRef) { Text("Check now") }
                })
            GroupItem("Check every day",
                supporting = "For every container, on Wi-Fi. Selkie tells you, and never updates by itself.",
                leading = { Icon(SelkieIcons.Bell, contentDescription = null) },
                checked = a.backgroundChecks, onCheckedChange = a.onBackgroundChecks)
            // Works without a check too: a registry that couldn't be asked, or an engine that knows better.
            if (news?.differsFrom(cur.manifestDigest, cur.deployedAt) != true) GroupItem("Update anyway",
                supporting = "Asks the registry again and installs what it has. Your files are kept, and you can go back.",
                leading = { Icon(SelkieIcons.Download, contentDescription = null) },
                trailing = { TextButton(onClick = a.onUpgrade, enabled = !busy) { Text("Update") } })
            if (cur.insecure) GroupItem("Updates aren't checked",
                supporting = "This image was installed without a signature check, so Selkie can't tell who made an update to it.",
                leading = { Icon(SelkieIcons.Warn, contentDescription = null, tint = MaterialTheme.colorScheme.error) })
            else GroupItem("Signed updates only",
                supporting = "An update is checked against the same list. One that isn't signed as this version is, is refused.",
                leading = { Icon(SelkieIcons.Shield, contentDescription = null) })
        }
        GroupItem("Change image",
            supporting = "Move this container to a different image and keep your files",
            leading = { Icon(SelkieIcons.ChangeImage, contentDescription = null) },
            trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) },
            onClick = if (busy) null else a.onChangeImage)
    }

    if (confirmRollback && prev != null) AlertDialog(
        onDismissRequest = { confirmRollback = false },
        icon = { Icon(SelkieIcons.Rollback, contentDescription = null) },
        title = { Text("Go back to ${prev.shortDigest}?") },
        text = { Text("The container moves back to the version installed" +
            (shortDate(prev.deployedAt)?.let { " on $it" } ?: " before this one") +
            ". Your files in /home and /var are kept, and the version in use now stays on this device, so you can change your mind." +
            (openHere(state)?.let { " First, Selkie closes $it in ${state.container}. Anything unsaved there is lost." } ?: "")) },
        confirmButton = { TextButton(onClick = { confirmRollback = false; a.onRollback() }) { Text("Go back") } },
        dismissButton = { TextButton(onClick = { confirmRollback = false }) { Text("Cancel") } },
    )
}

/** What is open in the selected container, as in `the desktop and 2 terminals`; null when nothing is. */
internal fun openHere(state: ServiceState): String? {
    val terminals = state.sessions.count { it.container == state.container && it.running }
    val desktop = state.desktopContainer == state.container &&
        (state.desktop is DesktopState.Running || state.desktop is DesktopState.Starting)
    return listOfNotNull(if (desktop) state.desktopApp?.name ?: "the desktop" else null,
        when (terminals) { 0 -> null; 1 -> "1 terminal"; else -> "$terminals terminals" })
        .joinToString(" and ").ifEmpty { null }
}

@Composable
private fun Settings(state: ServiceState, a: DetailActions) {
    val graphical = state.graphical
    val cs = MaterialTheme.colorScheme
    val busy = state.operation is Operation.Running
    SectionTitle("Desktop")
    Group {
        GroupItem("Desktop session",
            supporting = when {
                graphical == null -> "Install an image first"
                graphical.configured -> (sessionName(state) ?: "Set up") + when {
                    state.graphicalSessions.count { it.runnable } > 1 -> " · ${state.graphicalSessions.count { it.runnable }} to choose from"
                    graphical.source == "override" -> " · chosen by you"
                    else -> " · from the image"
                } + if (usesGpu(graphical.exec)) " · games use the graphics chip" else " · drawn without the graphics chip"
                else -> "Not set up"
            },
            leading = { Icon(SelkieIcons.Desktop, contentDescription = null) },
            trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) },
            onClick = if (graphical != null) a.onConfigureDesktop else null)
    }
    SectionTitle("Files")
    Group {
        GroupItem("Android access",
            supporting = if (!state.trustLoaded) "Everything this container gets from Android, and why"
                else when (Trust.level(state.container, state.trustMembers, state.trustChoices)) {
                    TrustLevel.Connected -> "Connected: apps, files, notifications and clipboard are shared"
                    TrustLevel.Trusted -> "Not connected: its Linux apps stay inside Selkie"
                    TrustLevel.Unsigned -> "Nothing is shared: an image is unsigned"
                },
            leading = { Icon(SelkieIcons.Shield, contentDescription = null) },
            trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) },
            onClick = a.onAccess)
        GroupItem("Android files",
            supporting = if (state.rootMode) "Not offered in root mode: Android's storage doesn't open for a sealed-off container"
                else if (a.sharedFolders.isEmpty()) "Where this container sees your shared storage"
                else a.sharedFolders.joinToString(", "),
            leading = { Icon(SelkieIcons.Storage, contentDescription = null) },
            trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) },
            onClick = if (state.rootMode) null else a.onStorage)
        GroupItem("Android state as files",
            supporting = if (state.rootMode && !state.rootSession) "Not in root mode yet" else "Battery, network and display, for scripts to read",
            leading = { Icon(SelkieIcons.Device, contentDescription = null) },
            trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) },
            onClick = if (state.rootMode && !state.rootSession) null else a.onAndroidState)
        GroupItem("Logs",
            supporting = "The last session, its services, and installs and updates",
            leading = { Icon(SelkieIcons.Logs, contentDescription = null) },
            trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) },
            onClick = a.onLogs)
        GroupItem("Move or back up",
            supporting = "Save ${state.container} to a file outside Selkie",
            leading = { Icon(SelkieIcons.Download, contentDescription = null) },
            trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) },
            onClick = a.onBackup)
    }
    a.use?.let { u ->
        SectionTitle("Storage")
        Group {
            GroupItem("Your files · ${formatBytes(u.yourFiles)}", supporting = "Home and /var. Kept across updates.",
                leading = { Icon(SelkieIcons.Storage, contentDescription = null) },
                trailing = a.onBrowse?.let { browse -> { TextButton(onClick = browse) { Text("Browse") } } })
            GroupItem("System · ${formatBytes(u.system)}", supporting = "The image. Read-only; replaced on update.",
                leading = { Icon(SelkieIcons.Images, contentDescription = null) })
        }
    }
    Group {
        GroupItem("Android apps in the app grid",
            supporting = if (state.rootMode && !state.rootSession) "Not in root mode"
                else (a.androidAppCount?.takeIf { a.androidApps }?.let { "$it Android apps get" } ?: "Each Android app gets") + " an entry in this container's desktop that opens it. Needs Selkie connected " +
                    "to Android; changes when the container next starts.",
            leading = { Icon(SelkieIcons.Apps, contentDescription = null) },
            checked = a.androidApps && (!state.rootMode || state.rootSession),
            onCheckedChange = a.onAndroidApps, enabled = !state.rootMode || state.rootSession)
        GroupItem("Start with the phone",
            supporting = when {
                state.rootMode && !state.rootSession -> "Not in root mode"
                state.rootMode -> "After the phone starts and is unlocked, a terminal opens in the background so this " +
                    "container's services run. Your root manager has to allow Selkie without asking."
                else -> "After the phone starts and is unlocked, a terminal opens in the background so this container's services run"
            },
            leading = { Icon(SelkieIcons.Device, contentDescription = null) },
            checked = a.startAtBoot && (!state.rootMode || state.rootSession),
            onCheckedChange = a.onStartAtBoot, enabled = !state.rootMode || state.rootSession)
    }
    SectionTitle("Administrator (root)")
    Group {
        GroupItem("Commands that run as root ask first",
            supporting = "sudo, su and pkexec show the exact command on this device and wait for you",
            leading = { Icon(SelkieIcons.Shield, contentDescription = null) })
    }
    if (state.suFound || state.rootMode) RootModeItem(state, a.onRootMode)
    if (state.directOffered && !state.rootMode) {
        SectionTitle("Experimental")
        DirectLauncherItem(state, a.onDirectLauncher)
    }
    SectionTitle("Remove")
    Group {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)).background(cs.surfaceContainer)
                .clickable(enabled = !busy, onClick = a.onRemove)
                .heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Icon(SelkieIcons.Trash, contentDescription = null, tint = cs.error)
            Column(Modifier.weight(1f)) {
                Text("Remove container…", style = MaterialTheme.typography.bodyLarge, color = cs.error)
                Text("Deletes its system and your files in it. Asks you to confirm.",
                    style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
            }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        TextButton(onClick = a.onRefresh) { Text("Refresh status") }
    }
}

/** Shown only where an su binary exists (or root mode is already on). The whole row is the switch. */
@Composable
private fun RootModeItem(state: ServiceState, onRootMode: (Boolean) -> Unit) {
    val busy = state.rootProbing || state.operation is Operation.Running
    val blocked = state.sessions.any { it.running && it.container == state.container }
    val enabled = !busy && !blocked
    val cs = MaterialTheme.colorScheme
    Group {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)).background(cs.surfaceContainer)
                .toggleable(value = state.rootMode, enabled = enabled, role = Role.Switch, onValueChange = onRootMode)
                .heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text("Root mode", style = MaterialTheme.typography.bodyLarge)
                Text("Runs this container as real root through Magisk, KernelSU or APatch, without proot: much " +
                    "faster, real file owners and systemd user services. Linux programs then run as root on this device.",
                    style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                if (blocked) Text("Close this container's terminals to change this.",
                    style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                state.rootMessage?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = cs.primary) }
            }
            Switch(checked = state.rootMode, onCheckedChange = null, enabled = enabled)
        }
    }
}

/** Shown where the build has droidc's direct launcher and the container isn't in root mode. The whole row is the switch. */
@Composable
private fun DirectLauncherItem(state: ServiceState, onDirectLauncher: (Boolean) -> Unit) {
    val blocked = state.sessions.any { it.running && it.container == state.container }
    val enabled = state.operation !is Operation.Running && !blocked
    val cs = MaterialTheme.colorScheme
    Group {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)).background(cs.surfaceContainer)
                .toggleable(value = state.directLauncher, enabled = enabled, role = Role.Switch, onValueChange = onDirectLauncher)
                .heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text("Direct launcher", style = MaterialTheme.typography.bodyLarge)
                Text("Runs this container's terminals and root commands without proot, so programs start and open " +
                    "files several times faster. Some programs may not work there: ones that use System V shared " +
                    "memory or sandbox themselves. The desktop and its apps stay on proot. Selkie checks the " +
                    "launcher each time the container starts and uses proot if the check fails.",
                    style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                if (blocked) Text("Close this container's terminals to change this.",
                    style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                state.directNote?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = cs.primary) }
            }
            Switch(checked = state.directLauncher, onCheckedChange = null, enabled = enabled)
        }
    }
}

/** Confirms removing a container, the default one included, and says what goes with it. */
@Composable
private fun RemoveDialog(
    name: String,
    summary: ContainerSummary?,
    sharedWith: List<String>,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    /** The size of its home folder and /var, once it is known. */
    yourFiles: Long? = null,
    /** How many home screen icons open its apps. */
    icons: Int = 0,
    onBackup: () -> Unit = {},
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(SelkieIcons.Trash, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
        title = { Text("Remove $name?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("This can't be undone unless you back it up first. It deletes:")
                RemoveLine(SelkieIcons.Storage, "Everything in its home folder and /var" +
                    (yourFiles?.let { " (${formatBytes(it)} of your files)" } ?: ""))
                if (summary?.running == true) {
                    val what = listOfNotNull(
                        if (summary.desktop) "its desktop" else null,
                        if (summary.terminals > 0) "its " + plural(summary.terminals, "terminal") else null,
                    ).joinToString(" and ")
                    RemoveLine(SelkieIcons.Stop, what.replaceFirstChar { it.uppercase() } + ", which close now")
                }
                if (icons > 0) RemoveLine(SelkieIcons.Apps, if (icons == 1) "Its home screen icon stops working"
                    else "Its $icons home screen icons stop working")
                val image = imageTitle(summary?.imageRef)
                Text(
                    if (sharedWith.isNotEmpty()) "The $image image stays, because ${sharedWith.joinToString()} uses it."
                    else "The $image image is deleted too, unless another container still uses it.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton(onClick = onBackup, Modifier.fillMaxWidth()) { Text("Back up first") }
            }
        },
        confirmButton = {
            Button(onClick = onConfirm, enabled = !busy,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError)) { Text("Remove $name") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun RemoveLine(icon: ImageVector, text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(icon, contentDescription = null, Modifier.size(20.dp))
        Text(text, Modifier.weight(1f))
    }
}

/** The session the selected container starts on this device, by name. */
internal fun sessionName(state: ServiceState): String? =
    SessionChoice.choose(state.graphicalSessions, state.graphical?.id, state.sessionPick)?.title ?: state.graphical?.name
