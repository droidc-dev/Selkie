package io.github.keplersj.selkie.ui

import io.github.keplersj.selkie.trust.Bridge
import android.view.inputmethod.InputMethodManager
import android.view.SurfaceHolder
import androidx.activity.compose.BackHandler
import androidx.annotation.VisibleForTesting
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import io.github.keplersj.selkie.display.NativeCompositor
import kotlinx.coroutines.delay
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.keplersj.selkie.display.CompositorView
import androidx.compose.ui.platform.LocalConfiguration
import io.github.keplersj.selkie.engine.OnDisplay
import io.github.keplersj.selkie.engine.OnShapeChange
import io.github.keplersj.selkie.engine.SessionChoice
import io.github.keplersj.selkie.engine.SessionEntry
import io.github.keplersj.selkie.engine.ShapeChange
import io.github.keplersj.selkie.service.DesktopState
import io.github.keplersj.selkie.service.SessionService

/**
 * The guest's graphical session, full screen. Starts it at the view's size on first show; leaving the
 * screen keeps it running (Stop ends it). Selkie's own controls float over it for a few seconds at a time.
 */
@Composable
fun DesktopScreen(service: SessionService, onTerminal: () -> Unit = {}, onBack: () -> Unit, immersive: Boolean = true,
                  /** Opens the session chooser, and a container's log, from the card a closed session leaves. */
                  onSessions: () -> Unit = {}, onLogs: (String) -> Unit = {},
                  /** An app that failed on its own is being opened in the whole desktop instead. */
                  onInside: () -> Unit = {},
                  /** Moves the desktop to a display that was connected; whether Android took it. Null where it can't move. */
                  onMoveTo: ((Int) -> Boolean)? = null) {
    val state by service.state.collectAsState()
    val desktop = state.desktop
    var viewRef by remember { mutableStateOf<CompositorView?>(null) }
    var surfaceExists by remember { mutableStateOf(false) }
    var size by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    val ctx = LocalContext.current
    // In an XR panel the system bars aren't over the desktop, so there is nothing to hide.
    if (immersive) ImmersiveMode(fullPanel = state.desktopApp == null &&
        ShapeChange.shapeOf(LocalConfiguration.current) == "phone")
    val keepAwake by service.keepAwake.collectAsState()
    KeepScreenOn(keepAwake != null)
    VisibleGuestSource(service, state.desktopContainer, surfaceExists && desktop is DesktopState.Running)

    val controls = remember { DesktopControlsState() }
    var stopping by remember { mutableStateOf(false) }
    var switching by remember { mutableStateOf(false) }
    // Another session to switch to, only for the whole desktop and only when the image offers one.
    val canSwitch = state.desktopApp == null && desktop is DesktopState.Running &&
        state.desktopContainer == state.container && state.graphicalSessions.count { it.runnable } > 1
    val poke: () -> Unit = controls::show

    // The window's size now: a fold or a display changes it after the session started at [size].
    var viewSize by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    // A fold opening or closing, or a dock or display, can make another session suit the device better.
    val shape = ShapeChange.shapeOf(LocalConfiguration.current)
    var shownShape by remember { mutableStateOf(shape) }
    var reshape by remember { mutableStateOf<Reshape?>(null) }
    LaunchedEffect(shape) {
        if (shape == shownShape) return@LaunchedEffect
        shownShape = shape
        val s = service.state.value
        val c = s.desktopContainer
        reshape = if (c == null || c != s.container || s.desktopApp != null || s.desktop !is DesktopState.Running ||
            service.onShapeChange(c) != OnShapeChange.Ask) null
        else ShapeChange.offer(s.graphicalSessions, s.graphical?.id, s.desktopSessionId, service.pickFor(c, shape))
            ?.let { Reshape(c, shape, s.desktopSession ?: "This session", it) }
    }

    // A display plugged in while the desktop shows here: it can move there, as it is or in a session made for one.
    val displays = remember { mutableStateMapOf<Int, Pair<Int, Int>>() }
    if (onMoveTo != null) ConnectedDisplays { id, w, h -> if (w > 0) displays[id] = w to h else displays.remove(id) }
    val moveTo: (Int, OnDisplay, SessionEntry?) -> Unit = { id, what, offer ->
        val at = displays.remove(id)
        if (what != OnDisplay.Leave && onMoveTo?.invoke(id) == true && what == OnDisplay.Switch && offer != null && at != null)
            service.switchSession(offer.id, at.first, at.second)
    }
    val display = displays.keys.firstOrNull()?.takeIf { desktop is DesktopState.Running && state.desktopApp == null }
    val displayFor = state.desktopContainer
    val remembered = if (display != null && displayFor != null) service.onDisplay(displayFor) else null
    LaunchedEffect(display, remembered) { if (display != null && remembered != null) moveTo(display, remembered, null) }

    // The view's surface usually exists before the compositor: hand it over once the session runs.
    LaunchedEffect(desktop is DesktopState.Running || desktop is DesktopState.Starting, viewRef) {
        viewRef?.attach()
    }
    LaunchedEffect(desktop) { if (desktop is DesktopState.Running) viewRef?.attach() }

    // TV Home and Activity show how the session looked when it was left. Kept in memory only.
    LaunchedEffect(desktop is DesktopState.Running, viewRef) {
        if (desktop !is DesktopState.Running) io.github.keplersj.selkie.display.SessionPreview.clear()
        else while (true) {
            kotlinx.coroutines.delay(5_000)
            viewRef?.let(io.github.keplersj.selkie.display.SessionPreview::take)
        }
    }

    LaunchedEffect(size) {
        val s = size ?: return@LaunchedEffect
        if (service.state.value.desktop is DesktopState.Stopped) service.startDesktop(s.first, s.second)
    }

    // Compose, not the embedded view, owns key focus in this window, so hardware keys (and the test's
    // injected ones) are forwarded to the compositor view from here. Back shows the controls (above).
    val keyFocus = remember { FocusRequester() }
    // Asked again once the session runs: the first request can come before the focus target is attached.
    LaunchedEffect(desktop is DesktopState.Running) { runCatching { keyFocus.requestFocus() } }
    // A controller's sticks come to the window's focused view, which is Compose's, not the Linux screen's.
    val window = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(window) {
        window.setOnGenericMotionListener { _, e -> service.gamepadMotion(e) }
        onDispose { window.setOnGenericMotionListener(null) }
    }
    Box(Modifier.fillMaxSize().background(Color.Black).onSizeChanged {
        if (it.width > 0 && it.height > 0) {
            if (size == null) size = it.width to it.height
            viewSize = it.width to it.height
        }
    }.focusRequester(keyFocus).focusable().onPreviewKeyEvent { viewRef?.dispatchKeyEvent(it.nativeKeyEvent) ?: false }) {
        AndroidView(
            factory = { c ->
                CompositorView(c) { service.compositor() }.also { v ->
                    v.gamepadKey = service::gamepadKey
                    v.gamepadMotion = service::gamepadMotion
                    v.mediaShared = {
                        service.state.value.desktopContainer?.let { service.allows(it, Bridge.MediaControls) } == true
                    }
                    v.clipboardAllowed = {
                        service.state.value.desktopContainer?.let { service.allows(it, Bridge.Clipboard) } == true
                    }
                    v.holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: SurfaceHolder) { surfaceExists = true }
                        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
                        override fun surfaceDestroyed(holder: SurfaceHolder) { surfaceExists = false }
                    })
                    viewRef = v
                }
            },
            modifier = Modifier.fillMaxSize(),
        )
        when (desktop) {
            is DesktopState.Starting -> state.desktopApp?.let { app ->
                androidx.compose.material3.Surface(Modifier.fillMaxSize()) {
                    Box(contentAlignment = Alignment.Center) { AppStarting(app.name, state.desktopContainer, AppStartStep.Services) }
                }
            } ?: Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator()
                Text("Starting the session…", color = Color.White, modifier = Modifier.padding(top = 12.dp))
            }
            is DesktopState.Ended -> SessionEndedCard(desktop.session, desktop.container, desktop.at, desktop.logTail,
                terminals = state.sessions.count { it.container == desktop.container && it.running },
                canChoose = desktop.container == state.container && state.graphicalSessions.count { it.runnable } > 1,
                onStartAgain = {
                    service.dismissDesktopError()
                    size?.let { service.startDesktop(it.first, it.second) }
                },
                onChoose = { service.dismissDesktopError(); onSessions() },
                onShowLog = { onLogs(desktop.container) },
                onBack = { service.dismissDesktopError(); onBack() },
                modifier = Modifier.align(Alignment.Center))
            is DesktopState.Failed -> Card(Modifier.align(Alignment.Center).padding(24.dp).widthIn(max = 640.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(state.desktopApp?.let { "${it.name} stopped" } ?: "The session stopped", style = MaterialTheme.typography.titleMedium)
                    Text(desktop.message)
                    MutedText(failedText(desktop, state.desktopApp?.name,
                        state.sessions.count { it.container == (desktop.container ?: state.container) && it.running }))
                    if (desktop.logTail.isNotBlank()) Text(desktop.logTail,
                        Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState()),
                        style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            // Not dismissed first: that would forget which app was to be opened.
                            size?.let { service.startDesktop(it.first, it.second) }
                        }) { Text("Try again") }
                        if (state.desktopApp != null && state.graphical?.configured == true) TextButton(onClick = {
                            state.desktopApp?.let { app ->
                                if (service.openInside(app) == null) {
                                    onInside()
                                    size?.let { service.startDesktop(it.first, it.second) }
                                }
                            }
                        }) { Text("Open it inside the desktop") }
                        if (state.desktopApp == null && state.graphicalSessions.count { it.runnable } > 1)
                            TextButton(onClick = { service.dismissDesktopError(); onSessions() }) { Text("Choose another session") }
                        TextButton(onClick = { onLogs(desktop.container ?: state.container) }) { Text("Show log") }
                        TextButton(onClick = { service.dismissDesktopError(); onBack() }) { Text("Back") }
                    }
                }
            }
            else -> {}
        }
        if (desktop !is DesktopState.Failed && desktop !is DesktopState.Ended && xrFullSpace()) {
            BackHandler(onBack = onBack)
            XrDesktopOrbiter {
                DesktopControlBar(state.desktopContainer ?: state.container, state.desktopApp?.name, oneRow = true, labelled = true,
                    onSuper = { sendKey(service, KEY_LEFTMETA) },
                    onKeyboard = {
                        viewRef?.let { v ->
                            v.requestFocus()
                            ctx.getSystemService(InputMethodManager::class.java).showSoftInput(v, 0)
                        }
                    },
                    onEsc = { sendKey(service, KEY_ESC) }, onTerminal = onTerminal, onBack = onBack,
                    onStop = { stopping = true }, onHide = null, onSwitch = if (canSwitch) ({ switching = true }) else null)
            }
        } else if (desktop !is DesktopState.Failed && desktop !is DesktopState.Ended) {
            DesktopControlsLayer(controls, paused = stopping || switching, onLeave = onBack) {
                val appOnly = state.desktopApp
                if (appOnly != null) AppPill(appOnly.name, state.desktopContainer ?: state.container,
                    onKeyboard = {
                        poke()
                        viewRef?.let { v ->
                            v.requestFocus()
                            ctx.getSystemService(InputMethodManager::class.java).showSoftInput(v, 0)
                        }
                    }, onBack = onBack, onClose = { stopping = true })
                else DesktopControls(
                    container = state.desktopContainer ?: state.container,
                    size = (desktop as? DesktopState.Running)?.let { it.width to it.height },
                    software = !usesGpu(state.graphical?.exec),
                    onSuper = { poke(); sendKey(service, KEY_LEFTMETA) },
                    onKeyboard = {
                        poke()
                        viewRef?.let { v ->
                            v.requestFocus()
                            ctx.getSystemService(InputMethodManager::class.java).showSoftInput(v, 0)
                        }
                    },
                    onEsc = { poke(); sendKey(service, KEY_ESC) },
                    onTerminal = onTerminal,
                    onBack = onBack,
                    onStop = { stopping = true },
                    onHide = controls::hide,
                    onSwitch = if (canSwitch) ({ switching = true }) else null,
                )
            }
        }
    }

    if (stopping) StopDesktopDialog(state.desktopContainer ?: state.container, app = state.desktopApp?.name,
        onDismiss = { stopping = false; poke() },
        onConfirm = { stopping = false; service.stopDesktop(); onBack() })
    if (switching) SwitchSessionDialog(state.container, state.graphicalSessions, state.sessionPick.formFactor,
        current = state.desktopSessionId ?: service.chosenSession()?.id,
        onDismiss = { switching = false; poke() },
        onSwitch = { id ->
            switching = false
            (viewSize ?: size)?.let { service.switchSession(id, it.first, it.second) }
        })
    if (display != null && displayFor != null && remembered == null) {
        val offer = remember(display) {
            if (displayFor != state.container) null
            else ShapeChange.offer(state.graphicalSessions, state.graphical?.id, state.desktopSessionId, service.pickFor(displayFor, "desktop"))
        }
        DisplayDialog(displayFor, state.desktopSession ?: "this session", offer,
            onLater = { displays.remove(display); poke() },
            onChoose = { what, always ->
                if (always) service.rememberDisplay(displayFor, what)
                moveTo(display, what, offer)
                poke()
            })
    }
    reshape?.let { r ->
        ReshapeDialog(r,
            onKeep = { always ->
                reshape = null
                if (always) service.keepSessionOnShapeChange(r.container)
                poke()
            },
            onSwitch = {
                reshape = null
                (viewSize ?: size)?.let { service.switchSession(r.offer.id, it.first, it.second) }
            })
    }
}

@Composable
internal fun VisibleGuestSource(service: SessionService, container: String?, available: Boolean = true) {
    val source = remember(service) { Any() }
    val activity = androidx.activity.compose.LocalActivity.current
    LifecycleResumeEffect(service, container, available) {
        if (container != null && available) service.guestVisibility.show(source, container)
        // Alt+Tab and other system shortcuts go to the Linux desktop while it has the screen (Android 17).
        val capture = container != null && available && io.github.keplersj.selkie.display.KeyboardCapture.set(activity, true)
        onPauseOrDispose {
            if (capture) io.github.keplersj.selkie.display.KeyboardCapture.set(activity, false)
            service.guestVisibility.hide(source)
        }
    }
}

/** Whether Selkie's controls show over the desktop. [show] also restarts their time on screen. */
@Stable
class DesktopControlsState(showing: Boolean = true) {
    var showing by mutableStateOf(showing)
        private set
    internal var shownAt by mutableIntStateOf(0)
        private set
    fun show() { showing = true; shownAt++ }
    fun hide() { showing = false }
}

/** Says what the tab over a desktop with its controls hidden does, for TalkBack and the tests. */
internal const val SHOW_DESKTOP_CONTROLS = "Show Selkie's controls"

/**
 * The controls over a desktop, and how they come back. They show when the desktop opens, then go after
 * [DESKTOP_CONTROLS_MILLIS] unless [paused]. While they're hidden a small tab stays at the top edge, and
 * tapping it brings them back: touch is otherwise all the guest's, and Back alone isn't enough on a phone,
 * where the edge swipe in immersive mode first reveals the system bars. Back shows them too, and Back
 * while they show calls [onLeave].
 */
@Composable
fun DesktopControlsLayer(
    state: DesktopControlsState,
    paused: Boolean = false,
    onLeave: () -> Unit,
    controls: @Composable () -> Unit,
) {
    LaunchedEffect(state.showing, state.shownAt, paused) {
        if (state.showing && !paused && desktopControlsAutoHide) { delay(DESKTOP_CONTROLS_MILLIS); state.hide() }
    }
    BackHandler {
        when (desktopBack(controlsShowing = state.showing)) {
            DesktopBack.Leave -> onLeave()
            DesktopBack.ShowControls -> state.show()
        }
    }
    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(state.showing, Modifier.fillMaxSize(), enter = fadeIn(), exit = fadeOut()) { controls() }
        // Below a camera cutout at the top of an upright phone, which would otherwise sit over the tab.
        AnimatedVisibility(!state.showing,
            Modifier.align(Alignment.TopCenter).windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Top)),
            enter = fadeIn(), exit = fadeOut()) {
            DesktopControlsTab(onClick = state::show)
        }
    }
}

/** The tab at the top edge of a desktop whose controls are hidden: a small pull-down handle. */
@Composable
internal fun DesktopControlsTab(onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        modifier = Modifier.size(width = 64.dp, height = 28.dp).semantics { contentDescription = SHOW_DESKTOP_CONTROLS },
        shape = RoundedCornerShape(bottomStart = 14.dp, bottomEnd = 14.dp),
        color = cs.surfaceContainerHigh.copy(alpha = 0.85f), contentColor = cs.onSurface, shadowElevation = 2.dp,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(SelkieIcons.Chevron, contentDescription = null, modifier = Modifier.size(18.dp).rotate(90f))
        }
    }
}

internal enum class DesktopBack { Leave, ShowControls }

/** Back on the desktop: the first press shows the controls, a press while they show returns to Selkie. */
internal fun desktopBack(controlsShowing: Boolean): DesktopBack =
    if (controlsShowing) DesktopBack.Leave else DesktopBack.ShowControls

/** Evdev key codes the controls press. */
private const val KEY_ESC = 1
private const val KEY_LEFTMETA = 125

private fun sendKey(service: SessionService, code: Int) {
    service.compositor()?.let { c ->
        c.input(NativeCompositor.KEY, code, true)
        c.input(NativeCompositor.KEY, code, false)
    }
}

/** Whether what runs in a session draws with the device's graphics chip: its command asks for it, as Game mode's does. */
internal fun usesGpu(exec: List<String>?): Boolean = exec.orEmpty().any { "SELKIE_VENUS_SOCKET" in it }

/** How long the controls stay after the desktop opens, or Back or the tab shows them. */
internal const val DESKTOP_CONTROLS_MILLIS = 4_000L

/** Set false by the GUI test, which presses Super long after the controls would have gone. */
@VisibleForTesting
internal var desktopControlsAutoHide = true

/** From this width the controls name the container; below it they keep to the buttons. */
private val CONTROLS_LABEL_WIDTH = 720.dp

/** Below this width the toolbar takes two rows. */
private val CONTROLS_ONE_ROW_WIDTH = 480.dp

/**
 * Selkie's controls over a running desktop (Tablet-Desktop): a floating toolbar at the bottom and the
 * session's size at the top right. They hold only what touch has no other way to do.
 */
@Composable
fun DesktopControls(
    container: String,
    size: Pair<Int, Int>?,
    /** The app shown on its own, or null for the desktop. */
    app: String? = null,
    onSuper: () -> Unit,
    onKeyboard: () -> Unit,
    onEsc: () -> Unit,
    onTerminal: () -> Unit,
    onBack: () -> Unit,
    onStop: () -> Unit,
    onHide: () -> Unit,
    modifier: Modifier = Modifier,
    /** Whether the processor draws it, as every session but Game mode's is. */
    software: Boolean = false,
    /** Opens the session switcher; null when there is no other session to switch to. */
    onSwitch: (() -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    BoxWithConstraints(modifier.fillMaxSize()) {
        val labelled = maxWidth >= CONTROLS_LABEL_WIDTH
        Surface(
            Modifier.align(Alignment.TopEnd).padding(top = 52.dp, end = 24.dp),
            shape = MaterialTheme.shapes.small, color = cs.surfaceContainerHigh, contentColor = cs.onSurface,
        ) {
            Text(listOfNotNull(app, container, size?.let { "${it.first} × ${it.second}" },
                "software rendering".takeIf { software }).joinToString(" · "),
                Modifier.padding(horizontal = 12.dp, vertical = 6.dp), style = MaterialTheme.typography.labelLarge)
        }
        // A phone held upright can't fit one row, so the keys and the ways out stack rather than scroll away.
        DesktopControlBar(container, app, oneRow = maxWidth >= CONTROLS_ONE_ROW_WIDTH, labelled = labelled, onSuper, onKeyboard, onEsc,
            onTerminal, onBack, onStop, onHide,
            Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp, start = 16.dp, end = 16.dp), onSwitch)
    }
}

/** The bar itself: over the desktop, or on an orbiter under its panel on a headset. */
@Composable
internal fun DesktopControlBar(
    container: String, app: String?, oneRow: Boolean, labelled: Boolean,
    onSuper: () -> Unit, onKeyboard: () -> Unit, onEsc: () -> Unit, onTerminal: () -> Unit,
    onBack: () -> Unit, onStop: () -> Unit,
    /** Null where the bar covers nothing and stays. */
    onHide: (() -> Unit)?,
    modifier: Modifier = Modifier,
    onSwitch: (() -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        modifier.semantics { paneTitle = "Selkie desktop controls" },
        shape = RoundedCornerShape(36.dp), color = cs.surfaceContainerHigh, contentColor = cs.onSurface,
        shadowElevation = 6.dp,
    ) {
        val keys: @Composable () -> Unit = {
            FilledTonalButton(onClick = onSuper, Modifier.height(56.dp), shape = RoundedCornerShape(28.dp)) {
                Icon(SelkieIcons.Apps, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Super")
            }
            IconButton(onClick = onKeyboard, Modifier.size(56.dp)) {
                Icon(SelkieIcons.Keyboard, contentDescription = "Show keyboard")
            }
            TextButton(onClick = onEsc, Modifier.height(56.dp), colors = ButtonDefaults.textButtonColors(contentColor = cs.onSurface)) {
                Text("Esc")
            }
            IconButton(onClick = onTerminal, Modifier.size(56.dp)) {
                Icon(SelkieIcons.Terminal, contentDescription = "Open a terminal, keep the desktop running")
            }
            if (onSwitch != null) IconButton(onClick = onSwitch, Modifier.size(56.dp)) {
                Icon(SelkieIcons.Desktop, contentDescription = "Switch session")
            }
        }
        val leave: @Composable () -> Unit = {
            IconButton(onClick = onBack, Modifier.size(56.dp)) {
                Icon(SelkieIcons.Back, contentDescription = "Back to Selkie, keep the desktop running")
            }
            Button(onClick = onStop, Modifier.height(56.dp), shape = RoundedCornerShape(28.dp),
                colors = ButtonDefaults.buttonColors(containerColor = cs.errorContainer, contentColor = cs.onErrorContainer)) {
                Icon(SelkieIcons.Stop, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Stop…")
            }
            if (onHide != null) IconButton(onClick = onHide, Modifier.size(56.dp)) {
                Icon(SelkieIcons.Close, contentDescription = "Hide these controls")
            }
        }
        val gap = Arrangement.spacedBy(4.dp)
        if (!oneRow) Column(Modifier.padding(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = gap) { keys() }
            Box(Modifier.width(240.dp).height(1.dp).background(cs.outlineVariant))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = gap) { leave() }
        } else Row(Modifier.horizontalScroll(rememberScrollState()).padding(8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = gap) {
            if (labelled) Row(Modifier.padding(start = 8.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(32.dp).clip(CircleShape).background(cs.primary), contentAlignment = Alignment.Center) {
                    Icon(SelkieIcons.Containers, contentDescription = null, tint = cs.onPrimary, modifier = Modifier.size(18.dp))
                }
                Text(listOfNotNull("Selkie", container, app).joinToString(" · "), style = MaterialTheme.typography.labelLarge)
            }
            keys()
            Box(Modifier.padding(horizontal = 4.dp).width(1.dp).height(32.dp).background(cs.outlineVariant))
            leave()
        }
    }
}

/** Selkie's controls over one app: whose it is, and the ways out. The app has its own menus for the rest. */
@Composable
internal fun AppPill(app: String, container: String, onKeyboard: () -> Unit, onBack: () -> Unit, onClose: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize()) {
        Surface(Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp, start = 16.dp, end = 16.dp)
            .semantics { paneTitle = "Selkie app controls" },
            shape = RoundedCornerShape(32.dp), color = cs.surfaceContainerHigh, contentColor = cs.onSurface, shadowElevation = 6.dp) {
            Row(Modifier.padding(start = 20.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Selkie · $container · $app", Modifier.weight(1f, fill = false).padding(end = 8.dp),
                    style = MaterialTheme.typography.labelLarge, maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                IconButton(onClick = onKeyboard) { Icon(SelkieIcons.Keyboard, contentDescription = "Show keyboard") }
                IconButton(onClick = onBack) { Icon(SelkieIcons.Back, contentDescription = "Leave, keep the app running") }
                IconButton(onClick = onClose) { Icon(SelkieIcons.Close, contentDescription = "Close $app…") }
            }
        }
    }
}

@Composable
fun StopDesktopDialog(container: String, onDismiss: () -> Unit, onConfirm: () -> Unit, app: String? = null) {
    val cs = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(SelkieIcons.Stop, contentDescription = null) },
        title = { Text(if (app != null) "Close $app?" else "Stop the desktop?") },
        text = { Text(if (app != null) "$app in $container closes, and anything unsaved in it is lost. Its terminals keep running."
            else "Apps open on $container's desktop close, and anything unsaved in them is lost. Its terminals keep running.") },
        confirmButton = {
            Button(onClick = onConfirm, colors = ButtonDefaults.buttonColors(containerColor = cs.error, contentColor = cs.onError)) {
                Text(if (app != null) "Close" else "Stop")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/**
 * Picks another session for the running desktop: those that fit this device first, then the rest.
 * Switching stops this desktop, so it says what closes, as Stop does.
 */
@Composable
fun SwitchSessionDialog(
    container: String,
    sessions: List<SessionEntry>,
    formFactor: String,
    current: String?,
    onDismiss: () -> Unit,
    onSwitch: (String) -> Unit,
) {
    val (fits, others) = SessionChoice.split(sessions, formFactor)
    var picked by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(SelkieIcons.Desktop, contentDescription = null) },
        title = { Text("Switch session?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Apps open on $container's desktop close, and anything unsaved in them is lost. " +
                    "Its terminals keep running.")
                for (e in fits + others) {
                    val selected = (picked ?: current) == e.id
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .selectable(selected = selected, enabled = e.id != current, role = Role.RadioButton,
                            onClick = { picked = e.id }),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        RadioButton(selected = selected, onClick = null, enabled = e.id != current)
                        Column(Modifier.weight(1f)) {
                            Text(e.title, style = MaterialTheme.typography.bodyLarge)
                            val note = when {
                                e.id == current -> "Running now"
                                e in others -> "Made for " + e.formFactors.joinToString(", ") { shapeName(it) }
                                else -> e.comment
                            }
                            if (note != null) Text(note, style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { picked?.let(onSwitch) }, enabled = picked != null && picked != current) {
                Text(sessions.firstOrNull { it.id == picked }?.let { "Switch to ${it.title}" } ?: "Switch")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** The device changed shape under [container]'s desktop, and [offer] suits the new [shape] where [running] doesn't. */
data class Reshape(val container: String, val shape: String, val running: String, val offer: SessionEntry)

/**
 * Asks whether to keep the running session, which resizes to the new screen, or switch to the one made
 * for the new shape. Keeping is chosen to start with, since switching closes the desktop's apps.
 */
@Composable
fun ReshapeDialog(r: Reshape, onKeep: (always: Boolean) -> Unit, onSwitch: () -> Unit) {
    val shape = shapeName(r.shape)
    var switch by remember { mutableStateOf(false) }
    var always by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { onKeep(false) },
        icon = { Icon(SelkieIcons.Desktop, contentDescription = null) },
        title = { Text("Use a session made for this $shape?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("${r.container} is showing ${r.running}, which isn't made for a $shape. ${r.offer.title} is.")
                ReshapeOption("Keep ${r.running}", "It resizes to fit. Nothing closes.", selected = !switch) { switch = false }
                ReshapeOption("Switch to ${r.offer.title}",
                    "Apps open on ${r.container}'s desktop close, and anything unsaved in them is lost.",
                    selected = switch) { switch = true }
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .toggleable(value = always && !switch, enabled = !switch, role = Role.Checkbox,
                        onValueChange = { always = it }),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Checkbox(checked = always && !switch, onCheckedChange = null, enabled = !switch)
                    Text("Always keep the session for ${r.container}", style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = {
            Button(onClick = { if (switch) onSwitch() else onKeep(always) }) {
                Text(if (switch) "Switch to ${r.offer.title}" else "Keep ${r.running}")
            }
        },
        dismissButton = { TextButton(onClick = { onKeep(false) }) { Text("Not now") } },
    )
}

/**
 * A display was connected while [container] shows [running]. Showing it there as it is, is chosen to start
 * with: nothing restarts. [offer] is another session made for a display, when [running] isn't.
 */
@Composable
fun DisplayDialog(container: String, running: String, offer: SessionEntry?, onLater: () -> Unit,
                  onChoose: (OnDisplay, always: Boolean) -> Unit) {
    var what by remember { mutableStateOf(OnDisplay.Show) }
    var always by remember { mutableStateOf(false) }
    val remembers = what != OnDisplay.Switch
    AlertDialog(
        onDismissRequest = onLater,
        icon = { Icon(SelkieIcons.Desktop, contentDescription = null) },
        title = { Text("A display was connected") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("$container is showing $running" + if (offer != null) ", which isn't made for a display." else ".")
                ReshapeOption("Show $running on the display", "Nothing restarts. Your apps stay open.",
                    selected = what == OnDisplay.Show) { what = OnDisplay.Show }
                if (offer != null) ReshapeOption("Switch to ${offer.title}",
                    "It fits the display. $running closes first, and so does everything open in it.",
                    selected = what == OnDisplay.Switch) { what = OnDisplay.Switch }
                ReshapeOption("Leave the display alone", "Everything stays on this device.",
                    selected = what == OnDisplay.Leave) { what = OnDisplay.Leave }
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .toggleable(value = always && remembers, enabled = remembers, role = Role.Checkbox, onValueChange = { always = it }),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Checkbox(checked = always && remembers, onCheckedChange = null, enabled = remembers)
                    Text("Remember this for $container", style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = { Button(onClick = { onChoose(what, always && remembers) }) { Text("Continue") } },
        dismissButton = { TextButton(onClick = onLater) { Text("Not now") } },
    )
}

/**
 * Calls [on] with a display's id and size in pixels when one is connected, and with zeros when it goes. Only
 * displays Android offers for showing something on, and where it lets Selkie open.
 */
@Composable
private fun ConnectedDisplays(on: (id: Int, width: Int, height: Int) -> Unit) {
    val context = LocalContext.current
    val here = LocalView.current.display?.displayId
    val now by rememberUpdatedState(on)
    DisposableEffect(context, here) {
        val manager = context.getSystemService(android.hardware.display.DisplayManager::class.java)
        val listener = object : android.hardware.display.DisplayManager.DisplayListener {
            override fun onDisplayAdded(id: Int) {
                val d = manager.getDisplays(android.hardware.display.DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
                    .firstOrNull { it.displayId == id && id != here } ?: return
                if (io.github.keplersj.selkie.DesktopWindowActivity.allowedOn(context, id)) now(id, d.mode.physicalWidth, d.mode.physicalHeight)
            }
            override fun onDisplayRemoved(id: Int) = now(id, 0, 0)
            override fun onDisplayChanged(id: Int) {}
        }
        manager.registerDisplayListener(listener, android.os.Handler(android.os.Looper.getMainLooper()))
        onDispose { manager.unregisterDisplayListener(listener) }
    }
}

@Composable
private fun ReshapeOption(title: String, body: String, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        RadioButton(selected = selected, onClick = null)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Keeps the screen on while [on] and this screen is showing, as a desktop app playing video asks. */
@Composable
private fun KeepScreenOn(on: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, on) {
        view.keepScreenOn = on
        onDispose { view.keepScreenOn = false }
    }
}

@Composable
private fun ImmersiveMode(fullPanel: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, fullPanel) {
        val window = (view.context as? android.app.Activity)?.window
        val cutoutMode = window?.attributes?.layoutInDisplayCutoutMode
        if (fullPanel) window?.attributes = window?.attributes?.apply {
            layoutInDisplayCutoutMode = if (android.os.Build.VERSION.SDK_INT >= 30)
                android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            else android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        val c = window?.let { WindowCompat.getInsetsController(it, view) }
        c?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        c?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            if (fullPanel && cutoutMode != null) window?.attributes = window?.attributes?.apply {
                layoutInDisplayCutoutMode = cutoutMode
            }
            c?.show(WindowInsetsCompat.Type.systemBars())
        }
    }
}
