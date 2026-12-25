package io.github.keplersj.selkie.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewOutlineProvider
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient
import io.github.keplersj.selkie.R
import io.github.keplersj.selkie.service.SessionService
import kotlinx.coroutines.launch

/** Termux terminal-view client: keyboard state, pinch zoom, copy/paste. */
class SelkieTerminalClient(private val context: Context) : TerminalViewClient, TerminalSessionClient {
    var view: TerminalView? = null
    @Volatile var ctrl = false
    @Volatile var alt = false
    var onToggleChange: () -> Unit = {}
    private val prefs = context.getSharedPreferences("selkie", Context.MODE_PRIVATE)

    fun initialSize() = (TerminalSettings.size(prefs) * context.resources.displayMetrics.scaledDensity).toInt()

    // --- TerminalViewClient ---
    override fun onScale(scale: Float): Float {
        if (scale < 0.9f || scale > 1.1f) {
            TerminalSettings.setSize(prefs, TerminalSettings.scaledSize(TerminalSettings.size(prefs), scale))
            view?.setTextSize(initialSize())
            return 1.0f
        }
        return scale
    }
    override fun onSingleTapUp(e: MotionEvent) {
        view?.let {
            it.requestFocus()
            context.getSystemService(InputMethodManager::class.java).showSoftInput(it, 0)
        }
    }
    override fun shouldBackButtonBeMappedToEscape() = false
    override fun shouldEnforceCharBasedInput() = true
    override fun shouldUseCtrlSpaceWorkaround() = false
    override fun isTerminalViewSelected() = true
    override fun copyModeChanged(copyMode: Boolean) {}
    /** Ctrl+Shift+T, V and C, as terminals on a desktop: plain Ctrl keys belong to the shell. */
    override fun onKeyDown(keyCode: Int, e: KeyEvent, session: TerminalSession): Boolean {
        if (!e.isCtrlPressed || !e.isShiftPressed) return false
        when (keyCode) {
            KeyEvent.KEYCODE_T -> onNewTab()
            KeyEvent.KEYCODE_V -> paste(session)
            else -> return false
        }
        return true
    }
    var onNewTab: () -> Unit = {}

    /** Ctrl with the scroll wheel changes the text size, one step a notch. */
    fun onScroll(e: MotionEvent): Boolean {
        if (e.actionMasked != MotionEvent.ACTION_SCROLL || e.metaState and KeyEvent.META_CTRL_ON == 0) return false
        val by = e.getAxisValue(MotionEvent.AXIS_VSCROLL)
        if (by != 0f) {
            TerminalSettings.setSize(prefs, TerminalSettings.scaledSize(TerminalSettings.size(prefs), if (by > 0) 1.1f else 1 / 1.1f))
            view?.setTextSize(initialSize())
        }
        return true
    }
    override fun onKeyUp(keyCode: Int, e: KeyEvent) = false
    override fun onLongPress(event: MotionEvent) = false
    // Ctrl/Alt from the extra-keys row are one-shot: consumed when read.
    override fun readControlKey(): Boolean = ctrl.also { if (it) { ctrl = false; onToggleChange() } }
    override fun readAltKey(): Boolean = alt.also { if (it) { alt = false; onToggleChange() } }
    override fun readShiftKey() = false
    override fun readFnKey() = false
    override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession) = false
    override fun onEmulatorSet() {}

    // --- TerminalSessionClient ---
    override fun onTextChanged(s: TerminalSession) { view?.onScreenUpdated() }
    override fun onTitleChanged(s: TerminalSession) {}
    override fun onSessionFinished(s: TerminalSession) {}
    override fun onCopyTextToClipboard(s: TerminalSession, text: String?) {
        context.getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText("terminal", text ?: ""))
    }
    override fun onPasteTextFromClipboard(s: TerminalSession?) { paste(s) }
    fun paste(s: TerminalSession?) {
        val cm = context.getSystemService(ClipboardManager::class.java)
        val t = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
        if (!t.isNullOrEmpty()) (s ?: view?.currentSession)?.emulator?.paste(t)
    }
    override fun onBell(s: TerminalSession) {}
    override fun onColorsChanged(s: TerminalSession) { view?.invalidate() }
    override fun onTerminalCursorStateChange(state: Boolean) {}
    override fun getTerminalCursorStyle(): Int? = null
    override fun logError(tag: String?, message: String?) {}
    override fun logWarn(tag: String?, message: String?) {}
    override fun logInfo(tag: String?, message: String?) {}
    override fun logDebug(tag: String?, message: String?) {}
    override fun logVerbose(tag: String?, message: String?) {}
    override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) {}
    override fun logStackTrace(tag: String?, e: Exception?) {}
}

/**
 * One terminal tab: the container it runs in and its title. [home] is the container Home is showing;
 * [ended] is a shell that has exited, whose tab stays until it is closed.
 */
@Immutable
data class TerminalTab(val container: String, val title: String, val home: Boolean, val ended: Boolean = false) {
    /** What the tab says: an ended shell's last title would read like a live one. */
    val label: String get() = "$container · ${if (ended) "ended" else title}".take(32)
}

/**
 * Which of the open terminals, by their [containers], the screen starts on for [home]: its first whose
 * shell still runs, or none. An ended tab takes no typing, so a Terminal button that landed on one
 * would look broken; with only ended ones a new shell is opened.
 */
internal fun firstTerminalOf(home: String, containers: List<String?>, running: List<Boolean> = containers.map { true }): Int? =
    containers.indices.firstOrNull { containers[it] == home && running.getOrElse(it) { true } }

@Composable
fun TerminalScreen(service: SessionService, onBack: () -> Unit, initialSession: String? = null,
                   /** Opens the root request that waits for this container's answer. */
                   onRootRequest: (io.github.keplersj.selkie.service.RootRequest) -> Unit = {}) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val client = remember { SelkieTerminalClient(ctx) }
    val prefs = remember { ctx.getSharedPreferences("selkie", Context.MODE_PRIVATE) }
    val extraKeys = remember { TerminalSettings.selectedKeys(prefs) }
    var sessions by remember { mutableStateOf(service.terminalSessions()) }
    // Activity opens a terminal by its id; everywhere else starts on the shown container's first, and opens
    // one below when it has none: another container's tab is not what its Terminal button was asked for.
    var current by remember { mutableStateOf<TerminalSession?>(initialSession?.let { service.terminalSession(it) }
        ?: firstTerminalOf(service.state.value.container, sessions.map(service::containerOf),
            sessions.map { it.isRunning })?.let(sessions::get)) }
    var ctrlOn by remember { mutableStateOf(false) }
    var altOn by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    client.onToggleChange = { ctrlOn = client.ctrl; altOn = client.alt }
    val state = service.state.collectAsState().value
    val homeContainer = state.container
    val asking = state.rootRequests.firstOrNull { it.container == current?.let(service::containerOf) }
    VisibleGuestSource(service, current?.let { service.containerOf(it) })

    DisposableEffect(service) {
        service.uiSessionClient = client
        onDispose { service.uiSessionClient = null; client.view = null }
    }
    fun open() = scope.launch {
        try {
            val s = service.openSession()
            sessions = service.terminalSessions(); current = s
        } catch (e: Exception) { error = e.message }
    }
    client.onNewTab = { open() }
    LaunchedEffect(Unit) { if (current == null) open() }
    // Shared files' paths, put at the prompt of the terminal that was opened for them.
    LaunchedEffect(current) {
        val s = current ?: return@LaunchedEffect
        while (s.emulator == null) kotlinx.coroutines.delay(100)
        service.takePaste(s)?.let { s.emulator.paste(it) }
    }

    TerminalLayout(
        tabs = sessions.map { s ->
            val c = service.containerOf(s) ?: homeContainer
            TerminalTab(c, s.title ?: s.mSessionName ?: "bash", home = c == homeContainer, ended = !s.isRunning)
        },
        selected = sessions.indexOf(current),
        onSelect = { current = sessions[it] },
        onBack = onBack,
        onNew = { open() },
        onClose = {
            current?.let { service.closeSession(it) }
            sessions = service.terminalSessions(); current = sessions.firstOrNull()
            if (current == null) onBack()
        },
        onPaste = { client.paste(current) },
        onShowKeyboard = {
            client.view?.let { v -> v.requestFocus(); ctx.getSystemService(InputMethodManager::class.java).showSoftInput(v, 0) }
        },
        error = error,
        ctrlOn = ctrlOn, altOn = altOn,
        onCtrl = { client.ctrl = !client.ctrl; ctrlOn = client.ctrl },
        onAlt = { client.alt = !client.alt; altOn = client.alt },
        send = { seq -> current?.write(seq) },
        appCursor = { current?.emulator?.isCursorKeysApplicationMode == true },
        extraKeys = extraKeys,
        rootAsker = asking?.via, onRootRequest = { asking?.let(onRootRequest) },
    ) { m ->
        AndroidView(
            modifier = m,
            factory = { c ->
                TerminalView(c, null).also { v ->
                    // Termux fills the canvas before a session starts. Keep that fill inside the terminal.
                    v.outlineProvider = ViewOutlineProvider.BOUNDS
                    v.clipToOutline = true
                    client.view = v
                    v.setTerminalViewClient(client)
                    v.setTextSize(client.initialSize())
                    v.setTypeface(terminalTypeface(c))
                    v.isFocusable = true; v.isFocusableInTouchMode = true
                    v.setOnGenericMotionListener { _, e -> client.onScroll(e) }
                }
            },
            update = { v ->
                val s = current
                if (s != null && v.currentSession !== s) { v.attachSession(s); v.requestFocus() }
                v.onScreenUpdated()
            },
        )
    }
}

/** Width from which the keys row has room for Home, End, PgUp, PgDn and all four arrows. */
private val FULL_KEYS_WIDTH = 600.dp

/**
 * The terminal's chrome around [terminal]. On a foldable bent like a laptop the terminal fills the upright
 * half and the tabs, keys and keyboard share the flat one; elsewhere the tabs sit on top and the keys below.
 */
@Composable
internal fun TerminalLayout(
    tabs: List<TerminalTab>,
    selected: Int,
    onSelect: (Int) -> Unit,
    onBack: () -> Unit,
    onNew: () -> Unit,
    onClose: () -> Unit,
    onPaste: () -> Unit,
    onShowKeyboard: () -> Unit,
    error: String?,
    ctrlOn: Boolean,
    altOn: Boolean,
    onCtrl: () -> Unit,
    onAlt: () -> Unit,
    send: (String) -> Unit,
    appCursor: () -> Boolean,
    extraKeys: Set<String> = TerminalSettings.defaultKeys,
    /** `sudo`, while a root request of this terminal's container waits for an answer. */
    rootAsker: String? = null,
    onRootRequest: () -> Unit = {},
    terminal: @Composable (Modifier) -> Unit,
) {
    val fold = LocalFold.current
    val colors = SelkieTheme.terminal
    val term: @Composable (Modifier) -> Unit = { m ->
        Box(m.background(colors.background).padding(horizontal = 4.dp)) { terminal(Modifier.fillMaxSize()) }
    }
    val bar: @Composable () -> Unit = {
        TerminalBar(tabs, selected, onSelect, onBack, onNew, onPaste, onClose)
    }
    val keys: @Composable (Boolean) -> Unit = { full ->
        TerminalKeys(full, ctrlOn, altOn, onCtrl, onAlt, send, appCursor, extraKeys)
    }
    val err: @Composable () -> Unit = {
        error?.let {
            Text("Couldn't start a terminal: $it", color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        }
    }

    // Selkie's own card, outside the terminal: a program can draw one like it in there, but not here.
    val asker: @Composable () -> Unit = {
        if (rootAsker != null) SelkieCard(Modifier.fillMaxWidth().padding(8.dp), tone = CardTone.Tertiary) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("$rootAsker is waiting for you", style = MaterialTheme.typography.titleMedium)
                    MutedText("Selkie shows root requests on a screen of its own, never inside the terminal.")
                }
                FilledTonalButton(onClick = onRootRequest) { Text("See it") }
            }
        }
    }

    if (fold?.tabletop == true) {
        HingePanes(fold,
            first = { term(Modifier.fillMaxSize()) },
            second = {
                Column(
                    Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerLow)
                        .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    bar(); err(); asker(); keys(true)
                    // The system keyboard opens over the rest of this half.
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        FilledTonalButton(onClick = onShowKeyboard) {
                            Icon(SelkieIcons.Keyboard, contentDescription = null, Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp)); Text("Show keyboard")
                        }
                    }
                }
            })
    } else BoxWithConstraints(Modifier.fillMaxSize()) {
        val full = maxWidth >= FULL_KEYS_WIDTH
        Column(Modifier.fillMaxSize().imePadding()) {
            Box(Modifier.padding(horizontal = 4.dp)) { bar() }
            err()
            term(Modifier.weight(1f).fillMaxWidth())
            asker()
            Box(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).padding(8.dp)) { keys(full) }
        }
    }
}

@Composable
internal fun TerminalBar(
    tabs: List<TerminalTab>, selected: Int, onSelect: (Int) -> Unit,
    onBack: () -> Unit, onNew: () -> Unit, onPaste: () -> Unit, onClose: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(SelkieIcons.Back, contentDescription = "Back, keep terminals running") }
        // With more tabs than fit, the selected one (a new terminal's is last) is brought into view.
        val tabsState = androidx.compose.foundation.lazy.rememberLazyListState()
        LaunchedEffect(selected, tabs.size) {
            if (selected in tabs.indices && tabsState.layoutInfo.visibleItemsInfo.none {
                    it.index == selected && it.offset >= 0 && it.offset + it.size <= tabsState.layoutInfo.viewportEndOffset
                }) tabsState.animateScrollToItem(selected)
        }
        LazyRow(Modifier.weight(1f).selectableGroup(), state = tabsState, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            itemsIndexed(tabs) { i, t -> TerminalTabChip(t, i == selected) { onSelect(i) } }
        }
        IconButton(onClick = onNew) { Icon(SelkieIcons.Plus, contentDescription = "New terminal") }
        Box {
            IconButton(onClick = { menu = true }) { Icon(SelkieIcons.More, contentDescription = "Terminal options") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("Paste") }, onClick = { menu = false; onPaste() })
                DropdownMenuItem(text = { Text("Close this terminal") }, onClick = { menu = false; onClose() },
                    leadingIcon = { Icon(SelkieIcons.Close, contentDescription = null) })
            }
        }
    }
}

@Composable
private fun TerminalTabChip(tab: TerminalTab, selected: Boolean, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier.height(48.dp).clip(RoundedCornerShape(24.dp))
            .background(if (selected) cs.secondaryContainer else Color.Transparent)
            .selectable(selected = selected, onClick = onClick, role = Role.Tab)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(if (tab.ended) cs.outline else if (tab.home) cs.primary else cs.tertiary))
        Text(tab.label, style = MaterialTheme.typography.labelLarge, maxLines = 1,
            color = if (selected) cs.onSecondaryContainer else cs.onSurfaceVariant)
    }
}

private fun TerminalSession.write(s: String) { val b = s.toByteArray(); write(b, 0, b.size) }

/** What a key sends. Arrows, Home and End follow the program's cursor-key mode. */
internal fun keySequence(key: String, appCursor: Boolean): String? {
    fun cursor(c: Char) = if (appCursor) "\u001bO$c" else "\u001b[$c"
    return when (key) {
        "Esc" -> "\u001b"
        "Tab" -> "\t"
        "Up" -> cursor('A')
        "Down" -> cursor('B')
        "Right" -> cursor('C')
        "Left" -> cursor('D')
        "Home" -> cursor('H')
        "End" -> cursor('F')
        "PgUp" -> "\u001b[5~"
        "PgDn" -> "\u001b[6~"
        else -> null
    }
}

private data class Key(val id: String, val label: String, val description: String? = null)

private val ARROWS = mapOf("Up" to "↑", "Down" to "↓", "Left" to "←", "Right" to "→")
private fun key(id: String) = Key(id, ARROWS[id] ?: id, ARROWS[id]?.let { id })

/**
 * The extra keys, all the same width as on the canvas. [full] rows fit Home, End, PgUp, PgDn and every arrow;
 * the narrow row keeps Esc, Tab, Ctrl, Alt, up and down and puts the rest behind "More keys".
 */
@Composable
internal fun TerminalKeys(
    full: Boolean, ctrlOn: Boolean, altOn: Boolean, onCtrl: () -> Unit, onAlt: () -> Unit,
    send: (String) -> Unit, appCursor: () -> Boolean,
    selected: Set<String> = TerminalSettings.defaultKeys,
) {
    var more by rememberSaveable { mutableStateOf(false) }
    val press: (String) -> Unit = { id -> keySequence(id, appCursor())?.let(send) }
    val (primary, overflow) = TerminalSettings.rows(selected, full)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (primary.isNotEmpty()) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (k in primary) {
                when (k) {
                    "Ctrl" -> ToggleKey(k, ctrlOn, onCtrl)
                    "Alt" -> ToggleKey(k, altOn, onAlt)
                    else -> KeyButton(key(k), press)
                }
            }
            if (overflow.isNotEmpty()) {
                ToggleKey("···", more, { more = !more }, description = "More keys")
            }
        }
        if (overflow.isNotEmpty() && more) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (k in overflow) {
                when (k) {
                    "Ctrl" -> ToggleKey(k, ctrlOn, onCtrl)
                    "Alt" -> ToggleKey(k, altOn, onAlt)
                    else -> KeyButton(key(k), press)
                }
            }
        }
    }
}

@Composable
private fun RowScope.KeyButton(k: Key, press: (String) -> Unit) {
    KeySurface(on = false, modifier = Modifier.weight(1f).clickable(role = Role.Button) { press(k.id) }
        .then(k.description?.let { d -> Modifier.semantics { contentDescription = d } } ?: Modifier)) {
        // Arrow glyphs draw small at the label size, so they get a larger one.
        Text(k.label, style = if (k.id in ARROWS) LocalTextStyle.current.copy(fontSize = 20.sp) else LocalTextStyle.current)
    }
}

@Composable
private fun RowScope.ToggleKey(label: String, on: Boolean, onToggle: () -> Unit, description: String? = null) {
    KeySurface(on = on, modifier = Modifier.weight(1f).toggleable(value = on, role = Role.Switch, onValueChange = { onToggle() })
        .then(description?.let { d -> Modifier.semantics { contentDescription = d } } ?: Modifier)) {
        Text(label)
    }
}

@Composable
private fun KeySurface(on: Boolean, modifier: Modifier, content: @Composable () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Box(
        Modifier.height(48.dp).clip(MaterialTheme.shapes.small)
            .background(if (on) cs.primary else cs.surfaceContainerHigh).then(modifier).padding(horizontal = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(
            LocalContentColor provides (if (on) cs.onPrimary else cs.onSurface),
            LocalTextStyle provides MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
        ) { content() }
    }
}

/**
 * JetBrains Mono with Nerd Font symbols (OFL-1.1): programs such as `fastfetch` and prompts print icons from
 * the Private Use Area that Android's stock monospace font lacks and draws as tofu. Falls back to the stock
 * font if the resource cannot be loaded.
 */
internal fun terminalTypeface(context: Context): Typeface =
    runCatching { context.resources.getFont(R.font.jetbrains_mono_nl_nerd_mono_regular) }
        .getOrDefault(Typeface.MONOSPACE)
