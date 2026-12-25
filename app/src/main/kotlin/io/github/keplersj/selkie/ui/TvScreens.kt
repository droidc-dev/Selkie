package io.github.keplersj.selkie.ui

import android.content.Context
import android.hardware.input.InputManager
import android.os.SystemClock
import android.view.InputDevice
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.keplersj.selkie.engine.SessionChoice
import io.github.keplersj.selkie.engine.AppEntry
import io.github.keplersj.selkie.engine.unavailableDescription
import io.github.keplersj.selkie.service.DesktopState
import io.github.keplersj.selkie.service.ServiceState
import io.github.keplersj.selkie.service.TvAppRef
import kotlinx.coroutines.delay

// The ten-foot layout from the canvas's TV artboards: tabs along the top, one featured container, and rows
// that the D-pad walks left to right. Focus is a 3dp ring set off from the item, and a slight lift; selection
// is a tint.

/** What is plugged in or paired, for the top row's chips and for whether the desktop can be used. */
data class TvInputs(val gamepad: Boolean = false, val keyboard: Boolean = false, val pointer: Boolean = false)

/** One input device, as [tvInputs] needs it: its InputDevice sources and whether it types letters. */
internal data class InputInfo(val sources: Int, val alphabetic: Boolean = false, val virtual: Boolean = false)

private fun Int.has(source: Int) = this and source == source

/**
 * A remote is a D-pad keyboard, so a keyboard only counts when it types letters. A trackpad or mouse is a
 * pointer; a touchscreen is not one here, since a TV has none and the desktop wants a cursor.
 */
internal fun tvInputs(devices: List<InputInfo>): TvInputs {
    val real = devices.filterNot { it.virtual }
    return TvInputs(
        gamepad = real.any { it.sources.has(InputDevice.SOURCE_GAMEPAD) || it.sources.has(InputDevice.SOURCE_JOYSTICK) },
        keyboard = real.any { it.alphabetic && it.sources.has(InputDevice.SOURCE_KEYBOARD) },
        pointer = real.any { it.sources.has(InputDevice.SOURCE_MOUSE) || it.sources.has(InputDevice.SOURCE_TOUCHPAD) ||
            it.sources.has(InputDevice.SOURCE_MOUSE_RELATIVE) },
    )
}

private fun readInputs(): TvInputs = tvInputs(InputDevice.getDeviceIds().toList().mapNotNull { id ->
    InputDevice.getDevice(id)?.let {
        InputInfo(it.sources, it.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC, it.isVirtual)
    }
})

/** The connected inputs, updated as devices come and go. */
@Composable
fun rememberTvInputs(): TvInputs {
    if (LocalInspectionMode.current) return TvInputs()
    val ctx = LocalContext.current
    var inputs by remember { mutableStateOf(readInputs()) }
    DisposableEffect(ctx) {
        val im = ctx.getSystemService(Context.INPUT_SERVICE) as InputManager
        val listener = object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(deviceId: Int) { inputs = readInputs() }
            override fun onInputDeviceRemoved(deviceId: Int) { inputs = readInputs() }
            override fun onInputDeviceChanged(deviceId: Int) { inputs = readInputs() }
        }
        im.registerInputDeviceListener(listener, null)
        onDispose { im.unregisterInputDeviceListener(listener) }
    }
    return inputs
}

/** The container TV Home features: the one whose desktop runs, else the selected one, else the first. */
/** Categories of apps made for a couch and a remote or gamepad, which open on TV without a pointer. */
private val BIG_SCREEN_CATEGORIES = setOf("Game", "Video", "TV", "Player", "AudioVideo")

/**
 * The entry to open on a TV for [app]: its own big-screen action when it has one (Steam's Big Picture),
 * named after it, otherwise the app itself.
 */
internal fun tvEntry(app: AppEntry): AppEntry {
    val big = app.actions.firstOrNull { a ->
        val key = (a.id + a.name).lowercase().filter { it.isLetter() }
        "bigpicture" in key && a.argv.isNotEmpty()
    } ?: return app
    val name = if (big.name.startsWith(app.name)) big.name else "${app.name} ${big.name}"
    return app.copy(name = name, argv = big.argv, actions = emptyList())
}

/** Whether [app] works with a remote or gamepad alone. */
internal fun bigScreen(app: AppEntry): Boolean =
    app.argv != tvEntry(app).argv || app.categories.any { it in BIG_SCREEN_CATEGORIES }

/** A container's apps for the TV row: those that open on their own, big-screen ones first, at most [max]. */
internal fun tvApps(apps: List<AppEntry>, max: Int = 10): List<AppEntry> =
    apps.filter { appOpen(it) == AppOpen.Alone }
        .sortedWith(compareByDescending<AppEntry> { bigScreen(it) }.thenBy { it.name.lowercase() })
        .take(max)
        .map(::tvEntry)

/** What the TV row shows of a container that isn't the selected one: only apps made for a TV, at most [max]. */
internal fun tvBigApps(apps: List<AppEntry>, max: Int = 4): List<TvAppRef> =
    tvApps(apps.filter(::bigScreen), max).map { TvAppRef(it.id, it.name) }

/** What a TV row card says under an app's name: its container, and what it still needs to be used. */
internal fun tvAppLine(container: String, app: AppEntry, inputs: TvInputs, open: Boolean = false): String =
    if (open) "$container · running" else if (bigScreen(app) || inputs.pointer) "$container · ready" else "$container · needs a pointer"

/** Whether the selected container's desktop is made for a TV, by what its session says, so a remote is enough. */
internal fun tvDesktop(state: ServiceState): Boolean =
    SessionChoice.choose(state.graphicalSessions, state.graphical?.id, state.sessionPick)?.formFactors.orEmpty().contains("tv")

internal fun tvFeatured(state: ServiceState, containers: List<ContainerSummary>): ContainerSummary? =
    containers.firstOrNull { it.desktop } ?: containers.firstOrNull { it.name == state.container } ?: containers.firstOrNull()

/** Whether container [name] uses an image made for a TV. Only the selected container's sessions have been read. */
private fun tvImage(state: ServiceState, name: String): Boolean =
    summaries(state).firstOrNull { it.name == name }?.imageRef
        ?.let { ImageCatalog.tunedForRef(it) }?.fits.orEmpty().contains(DeviceClass.Tv)

/** The line under a container's name on TV: its image and what runs in it. */
internal fun tvStateLine(c: ContainerSummary, starting: Boolean): String {
    val image = imageTitle(c.imageRef)
    val what = when {
        c.desktop && starting -> "desktop starting"
        c.desktop -> "desktop running"
        c.terminals == 1 -> "1 terminal"
        c.terminals > 1 -> "${c.terminals} terminals"
        else -> "stopped"
    }
    return "$image · $what"
}

/** TV overscan: the 5% margin Android TV's guidelines keep clear of the screen's edges. */
internal val TV_H = 48.dp
internal val TV_V = 27.dp

/** A focusable surface for a remote: tinted when [selected], ringed and lifted when focused. */
@Composable
fun TvFocusable(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    shape: Shape = MaterialTheme.shapes.large,
    color: Color = MaterialTheme.colorScheme.surfaceContainer,
    outlined: Boolean = false,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val border = if (outlined) BorderStroke(1.dp, cs.outlineVariant) else null
    Surface(
        onClick = onClick,
        modifier = modifier.graphicsLayer { val s = if (focused) 1.05f else 1f; scaleX = s; scaleY = s }
            .then(if (focused) Modifier.focusRing(shape, cs.onSurface) else Modifier),
        enabled = enabled,
        shape = shape,
        color = if (selected) cs.secondaryContainer else color,
        contentColor = if (selected) cs.onSecondaryContainer else cs.onSurface,
        border = border,
        interactionSource = source,
    ) { content() }
}

/** A 3dp outline of [shape], 3dp clear of the item, drawn outside its bounds. */
private fun Modifier.focusRing(shape: Shape, color: Color): Modifier = drawWithContent {
    drawContent()
    val out = 4.5.dp.toPx()
    val ring = shape.createOutline(Size(size.width + out * 2, size.height + out * 2), layoutDirection, this)
    translate(-out, -out) { drawOutline(ring, color, style = Stroke(3.dp.toPx())) }
}

/** A remote-friendly button: a 52dp pill with an icon and a label, filled when [primary]. */
@Composable
fun TvButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null,
             primary: Boolean = false, enabled: Boolean = true) {
    val cs = MaterialTheme.colorScheme
    TvFocusable(onClick, modifier, shape = RoundedCornerShape(50), enabled = enabled,
        color = if (primary) cs.primary else cs.surfaceContainerHigh) {
        Row(Modifier.heightIn(min = 52.dp).padding(horizontal = 24.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val fg = if (primary) cs.onPrimary else cs.onSurface
            if (icon != null) Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(20.dp))
            Text(text, style = MaterialTheme.typography.labelLarge, color = fg)
        }
    }
}

/** The TV frame: Selkie's name, the sections as focusable tabs and the inputs that are connected, over [content]. */
@Composable
fun TvScaffold(
    section: Section,
    onSection: (Section) -> Unit,
    inputs: TvInputs,
    modifier: Modifier = Modifier,
    onNewContainer: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Column(modifier.fillMaxSize().padding(horizontal = TV_H, vertical = TV_V),
        verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Selkie", Modifier.padding(end = 16.dp), style = MaterialTheme.typography.headlineSmall)
            for (s in Section.entries) {
                TvFocusable(onClick = { onSection(s) }, selected = s == section, shape = RoundedCornerShape(50),
                    color = Color.Transparent,
                    modifier = Modifier.semantics { selected = s == section; role = Role.Tab }) {
                    Text(s.label, Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.titleSmall)
                }
            }
            if (onNewContainer != null) TvFocusable(onNewContainer, shape = RoundedCornerShape(50), outlined = true, color = Color.Transparent) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(SelkieIcons.Plus, contentDescription = null, Modifier.size(18.dp))
                    Text("New container", style = MaterialTheme.typography.titleSmall)
                }
            }
            Spacer(Modifier.weight(1f))
            if (inputs.gamepad) StatusChip("Gamepad connected", tone = ChipTone.Secondary)
            if (inputs.keyboard) StatusChip("Keyboard connected", tone = ChipTone.Secondary, icon = SelkieIcons.Keyboard)
            if (inputs.pointer) StatusChip("Mouse connected", tone = ChipTone.Secondary)
        }
        Box(Modifier.weight(1f).fillMaxWidth()) { content() }
    }
}

/**
 * TV Home: the featured container with a way back into it, the planned big-screen apps row, and every
 * container as a card. Choosing a card features it; Back leaves Selkie as on any TV app's home.
 */
@Composable
fun TvHome(
    state: ServiceState,
    onSelectContainer: (String) -> Unit,
    onOpenDesktop: () -> Unit,
    onOpenTerminal: () -> Unit,
    onStopDesktop: () -> Unit,
    onChangeImage: () -> Unit,
    onNewContainer: () -> Unit,
    modifier: Modifier = Modifier,
    inputs: TvInputs = TvInputs(),
    /** Opens one app on its own; returns why it can't open, or null. */
    onOpenApp: (AppEntry) -> String? = { null },
    /** The time on the clock [ServiceState.desktopStartedAt] uses. */
    clock: () -> Long = SystemClock::elapsedRealtime,
    /** The session as it last looked, or null before it was seen. */
    preview: androidx.compose.ui.graphics.ImageBitmap? = null,
    /** Opens the desktop of a container other than the selected one. */
    onOpenDesktopOf: (String) -> Unit = {},
    /** Opens an app, by desktop ID, of a container other than the selected one; returns why it can't, or null. */
    onOpenAppOf: (String, String) -> String? = { _, _ -> null },
) {
    val containers = summaries(state)
    val featured = tvFeatured(state, containers)
    var stopping by remember { mutableStateOf<String?>(null) }
    var appMessage by remember { mutableStateOf<String?>(null) }
    val first = remember { FocusRequester() }
    var now by remember { mutableLongStateOf(clock()) }
    val timed = state.desktopStartedAt.takeIf { state.desktop is DesktopState.Running }
    LaunchedEffect(timed) {
        while (timed != null) {
            now = clock()
            delay(30_000)
        }
    }
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (featured == null) {
            SelkieCard(Modifier.fillMaxWidth()) {
                Text("No containers yet", style = MaterialTheme.typography.headlineSmall)
                MutedText("Install a bootc image to get a Linux system on this TV.")
                TvButton("New container", onNewContainer, Modifier.focusRequester(first), icon = SelkieIcons.Plus, primary = true)
            }
        } else {
            TvFeatured(featured, state, first, now,
                onResume = {
                    if (featured.name != state.container) onSelectContainer(featured.name)
                    onOpenDesktop()
                },
                onTerminal = {
                    if (featured.name != state.container) onSelectContainer(featured.name)
                    onOpenTerminal()
                },
                onStop = { stopping = featured.name },
                onChangeImage = onChangeImage, preview = preview)
        }

        if (containers.isNotEmpty()) TvAppsRow(state, inputs, appMessage,
            onOpenApp = { app -> appMessage = onOpenApp(app) },
            onOpenDesktop = { appMessage = null; onOpenDesktop() },
            onOpenTerminal = { appMessage = null; onOpenTerminal() },
            otherDesktops = containers.filter { it.name != state.container }.mapNotNull { c -> desktopOffered(state, c.name)?.let { c.name to it } },
            onOpenDesktopOf = { appMessage = null; onOpenDesktopOf(it) },
            otherApps = containers.filter { it.name != state.container }.flatMap { c -> state.tvAppsOf[c.name].orEmpty().map { c.name to it } },
            onOpenAppOf = { name, id -> appMessage = onOpenAppOf(name, id) })

        if (containers.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Containers", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(16.dp), contentPadding = TV_ROW_PADDING) {
                items(containers, key = { it.name }) { c ->
                    TvCard(c.name, tvStateLine(c, state.desktop is DesktopState.Starting),
                        onClick = { onSelectContainer(c.name) }, selected = c.name == featured?.name)
                }
                item(key = "new") {
                    TvFocusable(onClick = onNewContainer, outlined = true, color = Color.Transparent, shape = TV_CARD,
                        modifier = Modifier.width(TV_CARD_WIDTH)) {
                        Row(Modifier.heightIn(min = TV_CARD_HEIGHT).padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Icon(SelkieIcons.Plus, null)
                            Text("New container", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
    }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    stopping?.let { name ->
        StopDesktopDialog(name, onDismiss = { stopping = null }, onConfirm = { stopping = null; onStopDesktop() })
    }
}

/**
 * The selected container's apps, ready to open on their own from the couch: big-screen ones (games, players,
 * Steam's Big Picture) first, then its desktop and terminal, each saying what it still needs.
 */
@Composable
private fun TvAppsRow(
    state: ServiceState,
    inputs: TvInputs,
    message: String?,
    onOpenApp: (AppEntry) -> Unit,
    onOpenDesktop: () -> Unit,
    onOpenTerminal: () -> Unit,
    /** Container and desktop name, for the containers that aren't selected. */
    otherDesktops: List<Pair<String, String>>,
    onOpenDesktopOf: (String) -> Unit,
    /** The other containers' big-screen apps, as they were last seen. */
    otherApps: List<Pair<String, TvAppRef>>,
    onOpenAppOf: (String, String) -> Unit,
) {
    val container = state.container
    val apps = state.apps?.apps?.let(::tvApps)
    val desktop = state.graphical?.takeIf { it.configured }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Big-screen apps", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            MutedText(when {
                state.appsError != null -> "Couldn't read the apps in $container: ${state.appsError}"
                apps == null -> "Reading the apps in $container…"
                apps.isEmpty() -> "Nothing in $container opens on its own yet."
                else -> "From $container. Choose another container below to see its apps."
            })
        }
        val running = state.desktopContainer == container
        LazyRow(horizontalArrangement = Arrangement.spacedBy(16.dp), contentPadding = TV_ROW_PADDING) {
            items(apps.orEmpty(), key = { it.id + it.argv.joinToString(" ") }) { app ->
                TvCard(app.name, tvAppLine(container, app, inputs, running && state.desktopApp?.id == app.id), onClick = { onOpenApp(app) },
                    selected = running && state.desktopApp?.id == app.id) {
                    AppIconView(app, size = 32.dp)
                }
            }
            if (desktop != null) item(key = "desktop") {
                TvCard(desktop.name?.let { "$it desktop" } ?: "Desktop",
                    if (inputs.pointer || tvDesktop(state)) container else "$container · needs a pointer", onClick = onOpenDesktop,
                    selected = running && state.desktopApp == null)
            }
            item(key = "terminal") {
                TvCard("Terminal", if (inputs.keyboard) container else "$container · needs a keyboard",
                    onClick = onOpenTerminal)
            }
            items(otherApps, key = { (name, app) -> "$name: ${app.id}" }) { (name, app) ->
                val open = state.desktopContainer == name && state.desktopApp?.id == app.id
                TvCard(app.name, if (open) "$name · running" else name, onClick = { onOpenAppOf(name, app.id) }, selected = open)
            }
            items(otherDesktops, key = { "desktop of ${it.first}" }) { (name, desktop) ->
                TvCard(if (desktop == "Desktop") desktop else "$desktop desktop", if (inputs.pointer || tvImage(state, name)) name else "$name · needs a pointer",
                    onClick = { onOpenDesktopOf(name) }, selected = state.desktopContainer == name && state.desktopApp == null)
            }
        }
        message?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
        TvUnavailableApps(state.apps?.apps.orEmpty())
    }
}

@Composable
internal fun TvUnavailableApps(apps: List<AppEntry>) {
    val unavailable = apps.filterNot { it.available }
    var show by remember { mutableStateOf(false) }
    if (unavailable.isNotEmpty()) {
        TvButton(if (show) "Hide apps that cannot start" else "Show apps that cannot start (${unavailable.size})",
            onClick = { show = !show })
        if (show) Group {
            for (app in unavailable) GroupItem(app.name, supporting = app.unavailableDescription(),
                leading = { AppIconView(app) })
        }
    }
}

private val TV_CARD = RoundedCornerShape(20.dp)
private val TV_CARD_WIDTH = 220.dp
private val TV_CARD_HEIGHT = 72.dp
private val TV_ROW_PADDING = PaddingValues(horizontal = 8.dp, vertical = 8.dp)

/** A row card: a title and a line under it, with an app's icon when there is one. */
@Composable
private fun TvCard(
    title: String,
    line: String,
    onClick: () -> Unit,
    selected: Boolean = false,
    icon: (@Composable () -> Unit)? = null,
) {
    TvFocusable(onClick = onClick, selected = selected, shape = TV_CARD,
        modifier = Modifier.width(TV_CARD_WIDTH).semantics { this.selected = selected }) {
        Row(Modifier.heightIn(min = TV_CARD_HEIGHT).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            icon?.invoke()
            Column {
                Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                MutedText(line, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/** "running for 42 min", "running for 2 h 5 min"; just "running" when the start isn't known or was a moment ago. */
internal fun tvRunningFor(startedAt: Long?, now: Long): String {
    val minutes = startedAt?.let { (now - it) / 60_000 } ?: 0
    return when {
        minutes < 1 -> "running"
        minutes < 60 -> "running for $minutes min"
        else -> "running for ${minutes / 60} h ${minutes % 60} min"
    }
}

/** The featured container, as the canvas draws it: a large title and its actions, and room for a preview. */
@Composable
private fun TvFeatured(
    c: ContainerSummary,
    state: ServiceState,
    first: FocusRequester,
    now: Long,
    onResume: () -> Unit,
    onTerminal: () -> Unit,
    onStop: () -> Unit,
    onChangeImage: () -> Unit,
    preview: androidx.compose.ui.graphics.ImageBitmap?,
) {
    val starting = state.desktop is DesktopState.Starting
    // The session's name is only known for the selected container's image, or while its desktop runs.
    val desktopName = state.desktopSession?.takeIf { c.desktop }
        ?: state.graphical?.takeIf { it.configured && c.name == state.container }?.name
    val app = state.desktopApp?.name?.takeIf { c.desktop }
    val hasDesktop = c.desktop || desktopName != null
    // At least the artboard's height, and taller when a larger text size needs it.
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).heightIn(min = 148.dp),
        horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        Column(Modifier.weight(1f).fillMaxHeight().padding(start = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically)) {
            Text(app ?: if (c.desktop) desktopName?.let { "$it desktop" } ?: "Desktop" else c.name,
                style = MaterialTheme.typography.displaySmall.copy(lineHeight = 40.sp), maxLines = 1,
                overflow = TextOverflow.Ellipsis)
            MutedText(if (c.desktop) "In the ${c.name} container · " +
                (if (starting) "starting" else tvRunningFor(state.desktopStartedAt, now))
                else tvStateLine(c, starting), style = MaterialTheme.typography.bodyLarge)
            Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                when {
                    c.desktop -> {
                        TvButton("Resume", onResume, Modifier.focusRequester(first), icon = SelkieIcons.Play, primary = true)
                        TvButton("Stop…", onStop, icon = SelkieIcons.Stop)
                    }
                    hasDesktop -> {
                        TvButton("Open desktop", onResume, Modifier.focusRequester(first), icon = SelkieIcons.Desktop, primary = true)
                        TvButton("Terminal", onTerminal, icon = SelkieIcons.Terminal)
                    }
                    else -> {
                        TvButton("Open terminal", onTerminal, Modifier.focusRequester(first), icon = SelkieIcons.Terminal, primary = true)
                        TvButton("Change image", onChangeImage, icon = SelkieIcons.ChangeImage)
                    }
                }
            }
        }
        if (c.desktop) Column(Modifier.width(380.dp).fillMaxHeight()
            .background(SelkieTheme.terminal.background, RoundedCornerShape(24.dp)),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically)) {
            if (preview != null) {
                androidx.compose.foundation.Image(preview, contentDescription = "The session as you left it",
                    Modifier.weight(1f).padding(top = 12.dp).clip(RoundedCornerShape(12.dp)))
                Text("As you left it", Modifier.padding(bottom = 8.dp), style = MaterialTheme.typography.labelMedium,
                    color = SelkieTheme.terminal.dim)
            } else Text("Open the session to see it here", style = MaterialTheme.typography.labelMedium,
                color = SelkieTheme.terminal.dim)
        }
    }
}

/** One of the cards beside the gate. */
@Composable
private fun TvNote(title: String, text: String) {
    SelkieCard(Modifier.fillMaxWidth(), shape = TV_CARD) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        MutedText(text)
    }
}

/**
 * Shown on TV before a desktop opens with no mouse or trackpad: a remote can't move a cursor. Opening anyway
 * still works with a gamepad that sends mouse events, or a pointer connected later.
 */
@Composable
fun TvPointerGate(
    sessionName: String?,
    inputs: TvInputs,
    onPair: () -> Unit,
    onOpenAnyway: () -> Unit,
    modifier: Modifier = Modifier,
    /** The app being opened on its own, or null for the desktop. */
    app: String? = null,
) {
    val first = remember { FocusRequester() }
    var phone by remember { mutableStateOf(false) }
    Row(modifier.fillMaxSize().padding(horizontal = TV_H, vertical = TV_V),
        horizontalArrangement = Arrangement.spacedBy(32.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(app?.let { "$it needs a pointer" } ?: sessionName?.let { "The $it desktop needs a pointer" }
                ?: "This desktop needs a pointer", Modifier.semantics { heading() },
                style = MaterialTheme.typography.headlineMedium)
            MutedText("A remote can't move a mouse cursor. Connect a mouse or trackpad and " +
                (if (app != null) "$app opens" else "the desktop opens") + " on its own." +
                if (inputs.keyboard) " Your keyboard works there too." else "",
                style = MaterialTheme.typography.bodyLarge)
            Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                TvButton("Use my phone as trackpad and keyboard", { phone = true }, icon = SelkieIcons.Device)
                if (phone) MutedText("On your phone, open Selkie, then Settings, then Use as a trackpad and keyboard. Choose Let the " +
                    "TV find this phone there, and pair with it from this TV's Bluetooth settings. This opens by itself once it connects.")
                TvButton("Pair a Bluetooth mouse or keyboard", onPair, Modifier.focusRequester(first),
                    icon = SelkieIcons.Open)
                TvButton("Open anyway", onOpenAnyway)
            }
            MutedText("Inside a session, Back shows Selkie's controls for a few seconds; Back again returns to " +
                "Selkie. The session stays open while Selkie is on screen; if you leave for another app, the TV may close it.")
        }
        Column(Modifier.width(340.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TvNote("Terminal", "Needs a keyboard. With only a remote, Android shows one you steer with the arrows, which is slow.")
            TvNote("Big-screen apps", "Made for a remote or gamepad. They open straight away.")
        }
    }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
}
