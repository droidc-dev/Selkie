package io.github.keplersj.selkie

import io.github.keplersj.selkie.engine.rootModeEnabled
import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import io.github.keplersj.selkie.trust.Bridge
import io.github.keplersj.selkie.trust.Trust
import io.github.keplersj.selkie.trust.TrustLevel
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.material3.AlertDialog
import io.github.keplersj.selkie.service.RunRecord
import io.github.keplersj.selkie.platform.ContainerTile
import android.service.quicksettings.TileService
import android.os.IBinder
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.KeyboardShortcutInfo
import android.view.Menu
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.keplersj.selkie.engine.AppEntry
import io.github.keplersj.selkie.engine.EngineEnv
import io.github.keplersj.selkie.engine.ShapeChange
import io.github.keplersj.selkie.link.GuestNotifier
import io.github.keplersj.selkie.platform.AppShortcuts
import io.github.keplersj.selkie.platform.PhantomProcessCheck
import io.github.keplersj.selkie.service.DesktopState
import io.github.keplersj.selkie.service.Operation
import io.github.keplersj.selkie.service.ServiceState
import io.github.keplersj.selkie.service.SessionService
import io.github.keplersj.selkie.ui.*
import io.github.keplersj.selkie.usb.UsbBridge
import io.github.keplersj.selkie.watch.WatchProtocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val serviceState = mutableStateOf<SessionService?>(null)
    /** A container a selkie://container/NAME link asked to show, such as the watch's Open on phone. */
    private val linkedContainer = mutableStateOf<String?>(null)
    /** What an [ACTION_TERMINAL] or [ACTION_DESKTOP] asked for, until it is opened. */
    private data class Place(val container: String, val desktop: Boolean, val terminal: String?)
    private val placeAsk = mutableStateOf<Place?>(null)

    /** The Quick Settings tile was tapped: the container, and whether to stop it (else start it). */
    private val tileAsk = mutableStateOf<Pair<String, Boolean>?>(null)

    /** Android's "Manage space" asked for the Storage screen ([ManageSpaceActivity]). */
    private val storageAsked = mutableStateOf(false)

    /** A window of its own (an app's, the desktop's) asked for this container's log. */
    private val logsAsked = mutableStateOf<String?>(null)
    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            serviceState.value = (binder as SessionService.LocalBinder).service
        }
        override fun onServiceDisconnected(name: ComponentName?) { serviceState.value = null }
    }

    /** What Ctrl+T, Ctrl+N and Ctrl+1 to 4 do while a section is showing; null on every other screen. */
    private var homeShortcuts: HomeShortcuts? = null

    /** A guest notification tapped in the shade, waiting for the service and the desktop to open. */
    private val tappedNotification = mutableStateOf<String?>(null)
    private var tappedApp: String? = null

    private val notifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (savedInstanceState == null) linkedContainer.value = WatchProtocol.containerFromLink(intent?.dataString)
        bindService(SessionService.intent(this), conn, Context.BIND_AUTO_CREATE)
        if (savedInstanceState == null) takeNotificationTap(intent)
        if (savedInstanceState == null && intent?.action == ACTION_STORAGE) storageAsked.value = true
        if (savedInstanceState == null) takeTile(intent)
        setContent {
            val fold by rememberFold(this)
            SelkieTheme(dark = isSystemInDarkTheme() || deviceClassOf(LocalConfiguration.current) == DeviceClass.Tv) {
                CompositionLocalProvider(LocalFold provides fold) { Surface(Modifier.fillMaxSize()) { Root() } }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        WatchProtocol.containerFromLink(intent.dataString)?.let { linkedContainer.value = it }
        takeNotificationTap(intent)
        if (intent.action == ACTION_STORAGE) storageAsked.value = true
        takeTile(intent)
    }

    private fun takeTile(intent: Intent?) {
        when (intent?.action) {
            // A row of the home screen widget: just the container.
            ACTION_OPEN_CONTAINER -> intent.getStringExtra(EXTRA_CONTAINER)
                ?.takeIf { EngineEnv.isValidContainerName(it) }?.let { linkedContainer.value = it }
            ACTION_TERMINAL, ACTION_DESKTOP -> intent.getStringExtra(EXTRA_CONTAINER)
                ?.takeIf { EngineEnv.isValidContainerName(it) }
                ?.let { placeAsk.value = Place(it, intent.action == ACTION_DESKTOP, intent.getStringExtra(EXTRA_TERMINAL)) }
            ACTION_TILE_START, ACTION_TILE_STOP -> intent.getStringExtra(EXTRA_CONTAINER)
                ?.takeIf { EngineEnv.isValidContainerName(it) }
                ?.let { tileAsk.value = it to (intent.action == ACTION_TILE_STOP) }
            ACTION_LOGS -> intent.getStringExtra(EXTRA_CONTAINER)
                ?.takeIf { EngineEnv.isValidContainerName(it) }?.let { logsAsked.value = it }
            // Touch and hold on the tile: Android asks for its settings, which is its container.
            TileService.ACTION_QS_TILE_PREFERENCES -> {
                val prefs = getSharedPreferences(SessionService.PREFS, Context.MODE_PRIVATE)
                linkedContainer.value = ContainerTile.container(prefs.getString(ContainerTile.KEY_CONTAINER, null),
                    prefs.getString(SessionService.KEY_CONTAINER, null))
            }
        }
    }

    private fun takeNotificationTap(intent: Intent?) {
        if (intent?.action == GuestNotifier.ACTION_TAP) {
            tappedApp = intent.getStringExtra(GuestNotifier.EXTRA_APP)
            tappedNotification.value = intent.getStringExtra(GuestNotifier.EXTRA_KEY)
        }
        // Android opened Selkie for a plugged-in adb or fastboot device; opening it granted the device.
        // A service that isn't running yet finds it when it starts.
        if (intent?.action == UsbManager.ACTION_USB_DEVICE_ATTACHED)
            IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                ?.let { UsbBridge.current?.openedFor(it) }
    }

    override fun onKeyShortcut(keyCode: Int, event: KeyEvent): Boolean {
        val home = homeShortcuts
        if (home != null && event.isCtrlPressed) when (shortcutFor(keyCode)) {
            Shortcut.NewTerminal -> { home.newTerminal(); return true }
            Shortcut.NewContainer -> { home.newContainer(); return true }
            Shortcut.Search -> { home.search(); return true }
            Shortcut.Settings -> { home.section(Section.Settings); return true }
            null -> sectionFor(keyCode)?.let { home.section(it); return true }
        }
        return super.onKeyShortcut(keyCode, event)
    }

    // Lists the shortcuts in the system's keyboard shortcuts helper (Meta+/ on most keyboards).
    override fun onProvideKeyboardShortcuts(data: MutableList<KeyboardShortcutGroup>, menu: Menu?, deviceId: Int) {
        super.onProvideKeyboardShortcuts(data, menu, deviceId)
        if (homeShortcuts == null) return
        data.add(KeyboardShortcutGroup("Selkie", Shortcut.entries.map {
            KeyboardShortcutInfo(it.label, it.keyCode, KeyEvent.META_CTRL_ON)
        } + Section.entries.mapIndexed { i, s ->
            KeyboardShortcutInfo(s.label, SECTION_KEYS[i], KeyEvent.META_CTRL_ON)
        }))
    }

    override fun onStart() { super.onStart(); onScreen = true }
    override fun onStop() { super.onStop(); onScreen = false }

    companion object {
        /** Opens a terminal or the desktop of [EXTRA_CONTAINER]: the long press of Selkie's icon, and shared files. */
        const val ACTION_TERMINAL = "io.github.keplersj.selkie.action.TERMINAL"
        const val ACTION_DESKTOP = "io.github.keplersj.selkie.action.DESKTOP"
        /** With [ACTION_TERMINAL]: the open terminal to show. */
        const val EXTRA_TERMINAL = "terminal"
        /** Whether Selkie itself is showing, so what it says on screen needn't be a notification too. */
        @Volatile var onScreen = false
            private set
        /** Opens the Storage screen: what [ManageSpaceActivity] sends. */
        const val ACTION_STORAGE = "io.github.keplersj.selkie.action.STORAGE"
        /** Shows the log of [EXTRA_CONTAINER]. */
        const val ACTION_LOGS = "io.github.keplersj.selkie.action.LOGS"
        /** The Quick Settings tile's taps ([ContainerTileService]), with [EXTRA_CONTAINER]. */
        const val ACTION_TILE_START = "io.github.keplersj.selkie.action.TILE_START"
        const val ACTION_TILE_STOP = "io.github.keplersj.selkie.action.TILE_STOP"
        const val EXTRA_CONTAINER = "container"
        /** Opens [EXTRA_CONTAINER], from the home screen widget. */
        const val ACTION_OPEN_CONTAINER = "io.github.keplersj.selkie.action.OPEN_CONTAINER"
    }

    override fun onDestroy() {
        // The service keeps running (foreground) when sessions/operations are active.
        runCatching { unbindService(conn) }
        super.onDestroy()
    }

    @Composable
    private fun Root() {
        val service = serviceState.value
        if (service == null) {
            Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
            return
        }
        val state by service.state.collectAsState()
        val ctx = LocalContext.current
        val prefs = remember { ctx.getSharedPreferences("selkie", Context.MODE_PRIVATE) }
        val check = remember { PhantomProcessCheck(ctx) }
        var phantom by remember { mutableStateOf(check.check()) }
        var acknowledged by remember { mutableStateOf(prefs.getBoolean("phantom_ack", false)) }
        var screen by rememberSaveable { mutableStateOf("auto") }
        var catalog by remember { mutableStateOf<List<TunedVariant>?>(null) }
        val pickingImage = screen == "new" || screen == "change"
        LaunchedEffect(pickingImage) {
            if (pickingImage) {
                val arch = Arch.of(Build.SUPPORTED_ABIS.toList())
                val fresh = withContext(Dispatchers.IO) { PinnipedCatalog.fetch(arch) }
                if (fresh != null) catalog = fresh
            }
        }
        val tunedVariants = catalog ?: ImageCatalog.tuned
        val onMetered = io.github.keplersj.selkie.ui.rememberMetered()
        var moreImages by remember { mutableStateOf(false) }
        val listed = tunedVariants.filter { it.ready }.mapNotNull { it.ref } + if (moreImages) ImageCatalog.listed.map { it.ref } else emptyList()
        val sizes = if (pickingImage) io.github.keplersj.selkie.ui.rememberSizes(listed.distinct()) else emptyMap()
        // Hidden while it goes on; anything it has to say afterwards shows again.
        var opHidden by rememberSaveable { mutableStateOf(false) }
        if (state.operation !is Operation.Running && opHidden) opHidden = false
        // After a failed create, choosing another image keeps the name that was typed.
        var retryName by rememberSaveable { mutableStateOf<String?>(null) }
        var imageShown by rememberSaveable { mutableStateOf<String?>(null) }
        /** The sealed-off container whose own permissions are shown; null for the group's. */
        var permissionsFor by rememberSaveable { mutableStateOf<String?>(null) }
        var section by rememberSaveable { mutableStateOf(Section.Containers) }
        // Images' Container button starts a new container from that image.
        var newRef by rememberSaveable { mutableStateOf<String?>(null) }
        val drafts = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
        // Activity opens a terminal on the session that was tapped.
        var openSession by remember { mutableStateOf<String?>(null) }
        var homeDetail by remember { mutableStateOf(false) }
        // Root requests put off with Back: they wait under Activity until opened again.
        var laterRoot by remember { mutableStateOf(setOf<Pair<String, Long>>()) }
        val rootRequest = state.rootRequests.firstOrNull { (it.container to it.id) !in laterRoot }
        // Bumped to open the selected container's own screen, for a link that named it.
        var detailRequest by remember { mutableIntStateOf(0) }
        val linked = linkedContainer.value
        LaunchedEffect(linked, state.statusLoaded) {
            if (linked == null || !state.statusLoaded) return@LaunchedEffect
            if (summaries(state).any { it.name == linked }) {
                if (linked != state.container) service.selectContainer(linked)
                section = Section.Containers
                screen = "auto"
                detailRequest++
            }
            linkedContainer.value = null
        }
        val desktopHere = state.graphical?.configured == true
        LaunchedEffect(state.container, state.statusLoaded, desktopHere) {
            if (state.statusLoaded) io.github.keplersj.selkie.platform.AppShortcuts.places(this@MainActivity,
                state.container.takeIf { c -> summaries(state).any { it.name == c } }, desktopHere)
        }
        LaunchedEffect(storageAsked.value) {
            if (storageAsked.value) { screen = "space"; storageAsked.value = false }
        }
        // On a TV the desktop waits for a mouse or trackpad, which a remote can't stand in for.
        val tv = currentDeviceClass() == DeviceClass.Tv
        val inputs = if (tv) rememberTvInputs() else TvInputs()
        // On a headset in Full Space the desktop and the terminal open in panels of their own, beside the rest.
        val xr = xrAvailable()
        val full = xrFullSpace()
        val setSpace = rememberXrSpace()
        var xrDesktop by remember { mutableStateOf(false) }
        var xrTerminal by remember { mutableStateOf(false) }
        // On TV without a mouse, a desktop or pointer-driven app first explains it needs one; big-screen apps don't.
        val showCompositor: (Boolean) -> Unit = { needsPointer ->
            if (full) xrDesktop = true else screen = if (tv && needsPointer && !inputs.pointer) "tv-pointer" else "desktop"
        }
        // The whole desktop, unless one is already running (an app left prepared but never opened is dropped).
        val showDesktop: () -> Unit = {
            // Where Android shows windows side by side, the desktop gets one of its own, beside Selkie's.
            if (!full && !tv && DesktopWindowActivity.wanted(this@MainActivity)) DesktopWindowActivity.open(this@MainActivity)
            else showCompositor(!io.github.keplersj.selkie.ui.tvDesktop(state))
        }
        val openDesktop: () -> Unit = { service.prepareDesktop(); showDesktop() }
        // A desktop notification tapped in the shade: tell its app, and show what it came from.
        val tapped = tappedNotification.value
        LaunchedEffect(tapped) {
            if (tapped != null) {
                tappedNotification.value = null
                service.openedGuestNotification(tapped)
                val from = io.github.keplersj.selkie.link.GuestNotification.splitScopedKey(tapped)?.first
                val beside = tappedApp?.let { id -> state.besideApps.firstOrNull { it.container == from && AppShortcuts.sameApp(it.app.id, id) } }
                when {
                    beside != null -> startActivity(AppShortcuts.intent(this@MainActivity, beside.container, beside.app)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT))
                    state.desktopContainer == from -> showDesktop()
                    // Sent by something in a terminal, or its desktop has closed since: the container, not a new desktop.
                    else -> from?.let { linkedContainer.value = it }
                }
            }
        }
        val openApp: (AppEntry) -> String? = { app ->
            service.prepareApp(app) ?: run {
                // A whole app (not one of its actions) joins the shortcuts on a long press of Selkie's icon.
                if ('#' !in app.id && service.allows(state.container, Bridge.HomeScreen)) AppShortcuts.opened(ctx, state.container, app)
                showCompositor(!bigScreen(app)); null
            }
        }
        val openInside: (AppEntry) -> String? = { app -> service.openInside(app) ?: run { showDesktop(); null } }
        val openTerminal: () -> Unit = { if (full) xrTerminal = true else screen = "terminal" }
        val place = placeAsk.value
        LaunchedEffect(place, state.statusLoaded, state.container) {
            if (place == null || !state.statusLoaded) return@LaunchedEffect
            if (summaries(state).none { it.name == place.container }) { placeAsk.value = null; return@LaunchedEffect }
            // Selecting reads the container first; this runs again once it is the one shown.
            if (place.container != state.container) { service.selectContainer(place.container); return@LaunchedEffect }
            section = Section.Containers
            if (place.desktop) openDesktop()
            else runCatching {
                openSession = place.terminal ?: state.sessions.firstOrNull { it.container == place.container && it.running }?.id
                    ?: service.openTerminalWith(place.container, "")
                openTerminal()
            }
            placeAsk.value = null
        }
        var logsOf by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(logsAsked.value) {
            logsAsked.value?.let { logsOf = it; screen = "logs"; logsAsked.value = null }
        }
        // What an image Selkie can't check would cost the containers already here, for the questions that ask.
        val unsignedLowers = if (state.trustLoaded) Trust.lowers(state.trustMembers, state.trustChoices, trusted = false) else null
        // For the container there now: one sealed off in root mode lowers nobody but itself.
        val shownMember = state.trustMembers.firstOrNull { it.name == state.container }
        val unsignedLowersHere = if (state.trustLoaded) Trust.lowers(state.trustMembers, state.trustChoices, trusted = false,
            root = shownMember?.root == true) else null
        state.signerChanges.firstOrNull()?.let { c ->
            io.github.keplersj.selkie.ui.SignerChangedDialog(c,
                onReview = { service.dismissSignerChange(c.container); screen = "integrations" },
                onDismiss = { service.dismissSignerChange(c.container) })
        }
        // The tile's tap, once its container is the one showing and its state is read.
        var stopAsk by remember { mutableStateOf<String?>(null) }
        /** Counts Ctrl+F presses, each of which goes to the container list's search. */
        var searchRequest by remember { mutableIntStateOf(0) }
        val tile = tileAsk.value
        LaunchedEffect(tile, state.container, state.statusLoaded) {
            val (name, stop) = tile ?: return@LaunchedEffect
            if (summaries(state).none { it.name == name }) {
                if (state.statusLoaded) tileAsk.value = null
                return@LaunchedEffect
            }
            if (name != state.container) { service.selectContainer(name); return@LaunchedEffect }
            if (!state.statusLoaded) return@LaunchedEffect
            tileAsk.value = null
            section = Section.Containers
            screen = "auto"
            detailRequest++
            if (stop) stopAsk = name
            else if (state.graphical != null) openDesktop() else openTerminal()
        }
        stopAsk?.let { name ->
            val running = summaries(state).firstOrNull { it.name == name }?.takeIf { it.running }
            if (running == null) stopAsk = null
            else io.github.keplersj.selkie.ui.StopContainerDialog(running, onDismiss = { stopAsk = null },
                onConfirm = { stopAsk = null; service.stopContainer(name) })
        }
        // In a car, Selkie is parked-only: while driving one screen stands in for all of it.
        val driving = rememberCarDriving()
        val car = currentDeviceClass() == DeviceClass.Car

        // Whether battery optimisation applies to Selkie, which can let Android close it in the background.
        val power = remember { ctx.getSystemService(android.os.PowerManager::class.java) }
        val batteryLimited = { power?.isIgnoringBatteryOptimizations(ctx.packageName) == false }
        var limited by remember { mutableStateOf(batteryLimited()) }
        LifecycleResumeEffect(Unit) {
            phantom = check.check(); limited = batteryLimited()
            service.refreshStatus()
            service.checkForUpdates()
            onPauseOrDispose {}
        }

        // Start again on an app in another container waits for that container's apps to be read.
        var reopenApp by remember { mutableStateOf<Pair<String, String>?>(null) }
        LaunchedEffect(reopenApp, state.container, state.apps, state.appsError) {
            val (c, id) = reopenApp ?: return@LaunchedEffect
            if (state.container != c) return@LaunchedEffect
            // Its apps can't be read: say why, rather than opening the app much later.
            state.appsError?.let { reopenApp = null; android.widget.Toast.makeText(ctx, it, android.widget.Toast.LENGTH_LONG).show(); return@LaunchedEffect }
            val apps = state.apps ?: return@LaunchedEffect
            reopenApp = null
            val app = apps.apps.firstOrNull { it.id == id }
            if (app != null) {
                openApp(if (tv) io.github.keplersj.selkie.ui.tvEntry(app) else app)?.let { android.widget.Toast.makeText(ctx, it, android.widget.Toast.LENGTH_LONG).show() }
            } else openDesktop()
        }
        val closedNotices: @Composable () -> Unit = {
            ClosedNotices(state.closed,
                phantomRestricted = phantom == PhantomProcessCheck.State.RESTRICTED,
                batteryLimited = limited,
                onDismiss = { service.dismissClosed(it.container) },
                onStartAgain = { c ->
                    service.dismissClosed(c.container)
                    if (c.container != state.container) service.selectContainer(c.container)
                    when {
                        c.desktop && c.appId != null -> reopenApp = c.container to c.appId
                        c.desktop -> openDesktop()
                        else -> openTerminal()
                    }
                },
                onFixPhantom = { screen = "phantom" },
                onBattery = {
                    runCatching { ctx.startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                        .onFailure {
                            runCatching {
                                ctx.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    android.net.Uri.fromParts("package", ctx.packageName, null)))
                            }
                        }
                },
                time = { closedTime(ctx, it) })
        }

        val op = state.operation
        val conf = LocalConfiguration.current
        val cover = Cover.isCover(conf.screenWidthDp, conf.screenHeightDp, (ctx as? android.app.Activity)?.isInMultiWindowMode == true)
        // "Show it here anyway" lasts until the phone is opened.
        var coverShow by remember { mutableStateOf(false) }
        if (!cover && coverShow) coverShow = false
        // A hidden task leaves the rest of Selkie usable.
        val opShown = op !is Operation.Idle && !opHidden
        val needPhantom = (phantom == PhantomProcessCheck.State.RESTRICTED || phantom == PhantomProcessCheck.State.UNVERIFIED) && !acknowledged

        val phoneDesktop = screen == "desktop" && state.desktopApp == null &&
            ShapeChange.shapeOf(LocalConfiguration.current) == "phone" &&
            rootRequest == null && !needPhantom && !opShown
        val newScreen: @Composable (io.github.keplersj.selkie.ui.PageBack?) -> Unit = { back ->
            val draft = "new $newRef $retryName"
            val leave = { service.restoreNext(null); screen = "auto" }
            if (back != null) back.To("auto", leave) else BackHandler(onBack = leave)
            val existing = summaries(state).map { it.name }
            val create = { name: String, ref: String, insecure: Boolean, wait: Boolean ->
                drafts.removeState(draft)
                screen = "auto"; retryName = null; newRef = null; section = Section.Containers
                service.createContainer(name, ref, insecure, wait)
            }
            // What was filled in is still there after Back; Close and Create forget it.
            drafts.SaveableStateProvider(draft) { Column(Modifier.fillMaxSize()) {
            state.restoreNext?.let { r -> io.github.keplersj.selkie.ui.RestoreNextNote(r) { service.restoreNext(null) } }
            if (tv) TvNewContainerScreen(existing, { n, r, i -> create(n, r, i, false) }, initialName = retryName, initialRef = newRef,
                inputs = inputs, variants = tunedVariants, unsignedLowers = unsignedLowers,
                onCreateOnWifi = if (onMetered) ({ n, r -> create(n, r, false, true) }) else null)
            else NewContainerScreen(
                existing = existing,
                // The first container takes droidc's default name, which the user can still change.
                initialName = retryName ?: if (existing.isEmpty()) EngineEnv.DEFAULT_CONTAINER else "",
                initialRef = newRef,
                onCreate = create,
                onClose = { service.restoreNext(null); drafts.removeState(draft); screen = "auto"; retryName = null; newRef = null },
                variants = tunedVariants, unsignedLowers = unsignedLowers,
                connected = state.trustMembers.filter { !it.root }.takeIf { it.isNotEmpty() }
                    ?.let { l -> l.any { Trust.level(it.name, state.trustMembers, state.trustChoices) == TrustLevel.Connected } },
                metered = onMetered, sizes = sizes, onMore = { moreImages = true })
            } }
        }
        val main: @Composable () -> Unit = { io.github.keplersj.selkie.ui.BackPreview(screen) { at, back ->
        var edge by remember { mutableStateOf(false) }
        // A root request, the setup question and a running task cover the page, and none of them scrolls under the bars.
        val edgePage = at in io.github.keplersj.selkie.ui.EDGE_PAGES && !cover && rootRequest == null && !needPhantom && !opShown
        // These keep their top bar in place, so only the bottom is theirs. A TV and a car keep their own margins.
        val bottomPage = !cover && rootRequest == null && !needPhantom && !opShown && !tv && !car &&
            (at in io.github.keplersj.selkie.ui.BOTTOM_EDGE_PAGES ||
                at == "auto" && section == Section.Containers && homeDetail)
        Box(
            when {
                phoneDesktop -> Modifier.fillMaxSize()
                edge || edgePage -> Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                bottomPage -> Modifier.fillMaxSize().windowInsetsPadding(
                    WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top))
                else -> Modifier.fillMaxSize().safeDrawingPadding()
            }
        ) {
            when {
                // A flip phone's cover screen: fixed rules. Root is never approved there, a desktop is
                // hidden until asked for, and everything but terminals waits for the phone to be opened.
                cover && rootRequest != null -> CoverRoot(rootRequest.container,
                    onDeny = { service.answerRootRequest(rootRequest, io.github.keplersj.selkie.service.RootChoice.Deny) })
                cover && !needPhantom && !opShown && at == "desktop" && !coverShow ->
                    CoverHidden(state.desktopApp?.name ?: state.graphical?.name ?: "The desktop",
                        onShow = { coverShow = true }, onBack = { screen = "auto" })
                cover && !needPhantom && !opShown && at != "desktop" && at != "terminal" ->
                    CoverList(summaries(state), onTerminal = { name ->
                        if (name != state.container) service.selectContainer(name)
                        openTerminal()
                    })
                // A security screen leaves whatever was showing, a session included, and comes back to it after.
                rootRequest != null -> {
                    BackHandler { laterRoot = laterRoot + (rootRequest.container to rootRequest.id) }
                    RootRequestScreen(rootRequest,
                        image = state.containers.firstOrNull { it.name == rootRequest.container }
                            ?.current?.imageRef?.let { imageTitle(it) },
                        waiting = state.rootRequests.size - 1,
                        rootMode = rootModeEnabled(this@MainActivity, rootRequest.container),
                        onAnswer = { choice ->
                            val prefs = getSharedPreferences(SessionService.PREFS, MODE_PRIVATE)
                            val confirm = io.github.keplersj.selkie.service.RootConfirm
                            if (confirm.needed(choice, confirm.enabled(prefs), confirm.available(this@MainActivity)))
                                confirm.confirm(this@MainActivity, rootRequest.container, choice) { service.answerRootRequest(rootRequest, choice) }
                            else service.answerRootRequest(rootRequest, choice)
                        })
                }
                needPhantom -> PhantomScreen(true, phantom == PhantomProcessCheck.State.UNVERIFIED,
                    onRecheck = { phantom = check.check() },
                    onContinueAnyway = { prefs.edit().putBoolean("phantom_ack", true).apply(); acknowledged = true },
                    onFixWithRoot = if (state.suFound) ({
                        service.disablePhantomKillerWithRoot { phantom = check.check() }
                    }) else null)
                op !is Operation.Idle && !opHidden -> ProgressScreen(op,
                    onHide = { opHidden = true; screen = "auto" },
                    onDownloadAnyway = { service.downloadAnyway() },
                    log = { service.operationLog() },
                    needs = (op as? Operation.Failed)?.ref?.let { sizes[it] ?: state.news[it]?.published?.bytes },
                    unsignedLowers = unsignedLowersHere, sealed = shownMember?.root == true,
                    onCancel = { service.cancelOperation() },
                    onRetry = { f -> service.retry(f, f.insecure) },
                    onRetryInsecure = { f -> service.retry(f, true) },
                    onDismiss = { service.dismissOperation(); screen = "auto" },
                    onChooseImage = { f ->
                        service.dismissOperation()
                        retryName = f.container.takeIf { f.creating }
                        screen = if (f.creating) "new" else "change"
                    },
                    onCleanUp = { done -> service.cleanUpImages(onDone = done) })
                at == "terminal" -> {
                    back.To("auto") { screen = "auto"; openSession = null; service.refreshStatus() }
                    TerminalScreen(service, onBack = { screen = "auto"; openSession = null; service.refreshStatus() }, initialSession = openSession,
                        onRootRequest = { r -> laterRoot = laterRoot - (r.container to r.id) })
                }
                // The desktop handles Back itself: the first press shows its controls.
                at == "desktop" -> DesktopScreen(service,
                    onTerminal = {
                        state.desktopContainer?.let { if (it != state.container) service.selectContainer(it) }
                        openTerminal()
                    },
                    onBack = { screen = "auto"; service.refreshStatus() },
                    onSessions = { screen = "session" },
                    onLogs = { logsOf = it; screen = "logs" },
                    onMoveTo = if (full || tv) null else ({ id ->
                        DesktopWindowActivity.openOn(this@MainActivity, id).also { if (it) screen = "auto" }
                    }))
                at == "logs" -> {
                    // From a session that closed, Back returns to its card; from Settings, to Settings.
                    val toCard = state.desktop is DesktopState.Ended || state.desktop is DesktopState.Failed
                    val leave = { screen = if (toCard) "desktop" else "auto" }
                    // The session card isn't drawn underneath: it belongs to a running surface.
                    if (toCard) BackHandler(onBack = leave) else back.To("auto", leave)
                    LogsScreen(service, logsOf ?: state.container, onBack = leave)
                }
                at == "tv-pointer" -> {
                    back.To("auto") { screen = "auto" }
                    // Pairing a mouse from the gate carries on into the desktop.
                    LaunchedEffect(inputs.pointer) { if (inputs.pointer) screen = "desktop" }
                    TvPointerGate(state.graphical?.name, inputs, app = state.desktopApp?.name,
                        onPair = {
                            runCatching { ctx.startActivity(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS)) }
                                .onFailure { runCatching { ctx.startActivity(Intent(android.provider.Settings.ACTION_SETTINGS)) } }
                        },
                        onOpenAnyway = { screen = "desktop" })
                }
                at == "trackpad" -> {
                    back.To("auto") { screen = "auto" }
                    io.github.keplersj.selkie.ui.TrackpadScreen(onBack = { screen = "auto" })
                }
                at == "session" -> {
                    back.To("auto") { screen = "auto" }
                    SessionsScreen(state.container, state.graphicalSessions, state.sessionPick,
                        current = service.chosenSession(),
                        running = state.desktopSession.takeIf { state.desktopContainer == state.container && state.desktopApp == null },
                        onChoose = service::chooseSession,
                        onChooseByDevice = service::setChooseByDevice,
                        onAddOwn = { screen = "session-own" },
                        onBack = { screen = "auto" })
                }
                at == "session-own" -> {
                    back.To("session") { screen = "session" }
                    SessionConfigScreen(state.graphical,
                        onSave = { r, e, s, n, d, done -> service.configureSession(r, e, s, n, d, done) },
                        currentDevices = state.graphicalSessions.firstOrNull { it.id == state.graphical?.id }?.formFactors.orEmpty(),
                        onClear = { service.clearSessionOverride() },
                        onBack = { screen = "session" })
                }
                at == "about" -> { back.To("auto") { screen = "auto" }; AboutScreen { screen = "auto" } }
                at == "shape" -> { back.To("auto") { screen = "auto" }; ShapeSettingsScreen(service,
                    onSessions = if (state.graphicalSessions.isEmpty()) null else ({ screen = "session" })) { screen = "auto" } }
                at == "terminal-settings" -> { back.To("auto") { screen = "auto" }; TerminalSettingsScreen { screen = "auto" } }
                at == "storage" -> { back.To("auto") { screen = "auto" }; StorageScreen(service, state.container) { screen = "auto" } }
                at == "integrations" -> {
                    back.To("auto") { screen = "auto" }
                    IntegrationsScreen(service,
                        onOpenContainer = { name ->
                            if (name != state.container) service.selectContainer(name)
                            section = Section.Containers
                            screen = if (name in state.trustMembers.filter { it.root }.map { it.name }) "access" else "auto"
                            detailRequest++
                        },
                        onBack = { screen = "auto" },
                        onPublishers = { screen = "publishers" },
                        onSpecialAccess = { screen = "special" },
                        onPermissions = { permissionsFor = null; screen = "permissions" })
                }
                at == "permissions" -> {
                    val up = if (permissionsFor != null) "access" else "integrations"
                    back.To(up) { screen = up }
                    StateAccessScreen(service,
                        lowered = Trust.groupLevel(state.trustMembers, state.trustChoices) == TrustLevel.Unsigned,
                        onBack = { screen = up },
                        container = permissionsFor)
                }
                at == "image" && imageShown != null -> {
                    back.To("auto") { screen = "auto" }
                    ImageDetailScreen(state, imageShown!!,
                        onOpenContainer = { c -> service.selectContainer(c); section = Section.Containers; screen = "auto" },
                        onNewContainer = { ref -> newRef = ref; screen = "new" },
                        onPublishers = { screen = "publishers" },
                        onChangeImage = { c -> if (c != state.container) service.selectContainer(c); screen = "change" },
                        onCheck = { service.checkForUpdates(now = true) },
                        plan = { c -> service.cleanUpPlan(dropPreviousOf = c) },
                        onDrop = { c, done -> service.dropPrevious(c, done) },
                        onBack = { screen = "auto" })
                }
                at == "access" -> {
                    back.To("auto") { screen = "auto" }
                    ContainerAccessScreen(service, state.container,
                        onIntegrations = { screen = "integrations" },
                        // A sealed-off container is asked on its own; the rest share the group's answers.
                        onPermissions = { permissionsFor = service.sealedName(state.container); screen = "permissions" },
                        onStorage = { screen = "storage" },
                        onSpecial = { screen = "special" },
                        onBack = { screen = "auto" })
                }
                at == "publishers" -> {
                    back.To("auto") { screen = "auto" }
                    PublishersScreen(state, onIntegrations = { screen = "integrations" }, onBack = { screen = "auto" })
                }
                at == "transfer" || at == "export" -> {
                    back.To("auto") { screen = "auto" }
                    TransferScreen(service, only = state.container.takeIf { at == "export" },
                        onCreateAgain = { m -> retryName = m.name; newRef = m.imageRef; screen = "new" },
                        onBack = { screen = "auto" })
                }
                at == "special" -> {
                    back.To("integrations") { screen = "integrations" }
                    SpecialAccessScreen(service,
                        connected = Trust.groupLevel(state.trustMembers, state.trustChoices) == TrustLevel.Connected,
                        onBack = { screen = "integrations" })
                }
                at == "space" -> {
                    back.To("auto") { screen = "auto" }
                    SpaceScreen(service,
                        onOpenContainer = { name ->
                            if (name != state.container) service.selectContainer(name)
                            section = Section.Containers
                            screen = "auto"
                            detailRequest++
                        },
                        onImages = { section = Section.Images; screen = "auto" },
                        onBackup = { screen = "transfer" },
                        onBack = { screen = "auto" })
                }
                at == "android-state" -> { back.To("auto") { screen = "auto" }; AndroidStateScreen(service, state.container) { screen = "auto" } }
                at == "phantom" -> {
                    back.To("auto") { screen = "auto" }
                    PhantomScreen(phantom == PhantomProcessCheck.State.RESTRICTED || phantom == PhantomProcessCheck.State.UNVERIFIED,
                        phantom == PhantomProcessCheck.State.UNVERIFIED,
                        onRecheck = { phantom = check.check() },
                        onContinueAnyway = { screen = "auto" },
                        onFixWithRoot = if (state.suFound) ({
                            service.disablePhantomKillerWithRoot { phantom = check.check() }
                        }) else null)
                }
                // On a headset it opens beside this panel instead (XrPanels).
                at == "new" && !full -> newScreen(back)
                at == "change" -> {
                    back.To("auto") { screen = "auto" }
                    val entries by androidx.compose.runtime.produceState(emptyList<io.github.keplersj.selkie.trust.Publishers.Entry>()) {
                        value = withContext(Dispatchers.IO) {
                            io.github.keplersj.selkie.trust.Publishers.read(
                                io.github.keplersj.selkie.engine.engineEnvFrom(this@MainActivity, dns = emptyList()).droidcRoot)
                        }
                    }
                    ChangeImageScreen(state.container, state.status?.current?.imageRef,
                        onChange = { ref, insecure, wait -> screen = "auto"; service.switchTo(ref, insecure, wait) },
                        metered = onMetered, sizes = sizes, onMore = { moreImages = true },
                        onBack = { screen = "auto" }, variants = tunedVariants, unsignedLowers = unsignedLowersHere,
                        signer = shownMember?.signer,
                        publisherOf = { ref -> io.github.keplersj.selkie.trust.Publishers.publisherOf(entries, ref) },
                        connected = Trust.level(state.container, state.trustMembers, state.trustChoices) == TrustLevel.Connected,
                        sealed = shownMember?.root == true)
                }
                // Only the first read waits here; later container switches load inside Home, which keeps its place.
                !state.statusLoaded && summaries(state).isEmpty() ->
                    Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
                else -> {
                    val selected = state.container
                    val newContainer = { newRef = null; screen = "new" }
                    DisposableEffect(selected) {
                        homeShortcuts = HomeShortcuts(
                            newTerminal = { if (selected != null) openTerminal() },
                            newContainer = newContainer,
                            section = { section = it },
                            search = { section = Section.Containers; searchRequest++ },
                        )
                        onDispose { homeShortcuts = null }
                    }
                    val body: @Composable (Boolean) -> Unit = { rail ->
                        when (section) {
                            Section.Containers -> if (tv) TvHome(state,
                                onSelectContainer = { service.selectContainer(it) },
                                onOpenDesktop = openDesktop,
                                onOpenDesktopOf = { name -> placeAsk.value = Place(name, true, null) },
                                onOpenAppOf = { name, id ->
                                    if (state.operation is Operation.Running) "Selkie is in the middle of a task. Open this when it's done."
                                    else { reopenApp = name to id; service.selectContainer(name); null }
                                },
                                onOpenTerminal = openTerminal,
                                onStopDesktop = { service.stopDesktop() },
                                onChangeImage = { screen = "change" },
                                onNewContainer = newContainer,
                                inputs = inputs,
                                onOpenApp = openApp,
                                preview = io.github.keplersj.selkie.display.SessionPreview.last.collectAsState().value
                                    ?.let { b -> remember(b) { b.asImageBitmap() } })
                            else if (car) io.github.keplersj.selkie.ui.CarHome(state,
                                onDesktop = { name -> if (name == state.container) openDesktop() else placeAsk.value = Place(name, true, null) },
                                onTerminal = { name -> if (name == state.container) openTerminal() else placeAsk.value = Place(name, false, null) },
                                onStop = { service.stopContainer(it) },
                                onNewContainer = newContainer,
                                notices = { if (state.closed.isNotEmpty()) closedNotices() })
                            else HomeScreen(state,
                                onOpenInside = openInside,
                                onOpenTerminal = openTerminal,
                                onOpenDesktop = openDesktop,
                                onOpenDesktopOf = { name -> placeAsk.value = Place(name, true, null) },
                                onConfigureDesktop = { screen = "session" },
                                onUpgrade = { service.upgrade(waitForWifi = onMetered) },
                                onCheckUpdates = { service.checkForUpdates(now = true) },
                                backgroundChecks = service.backgroundUpdateChecks(),
                                onBackgroundChecks = { service.setBackgroundUpdateChecks(it) },
                                onRollback = { service.rollback() },
                                onSwitch = { screen = "change" },
                                onRefresh = { service.refreshStatus() },
                                onSelectContainer = { service.selectContainer(it) },
                                onNewContainer = newContainer,
                                onRemoveContainer = { name, done -> service.removeContainer(name, done) },
                                onRootMode = { service.setRootMode(it) },
                                onDirectLauncher = { service.setDirectLauncher(it) },
                                onStorage = { screen = "storage" },
                                onAndroidState = { screen = "android-state" },
                                onLogs = { logsOf = state.container; screen = "logs" },
                                onAccess = { screen = "access" },
                                onStopContainer = { service.stopContainer(it) },
                                onBackup = { screen = "export" },
                                onBrowse = { name -> io.github.keplersj.selkie.files.ContainerDocuments.open(this@MainActivity, name) },
                                use = { name -> service.containerUse(name) },
                                storageUsed = { service.storageUsed() },
                                sharedFolders = { name -> service.storageSettings(name).userDirs.values.distinct().sorted() },
                                pinned = { name -> io.github.keplersj.selkie.platform.AppShortcuts.pinned(this@MainActivity, name).size },
                                searchRequest = searchRequest,
                                onOpenApp = openApp,
                                newInList = !rail,
                                onDetailShown = { homeDetail = it },
                                openDetail = detailRequest,
                                listNote = if (state.closed.isNotEmpty()) ({ closedNotices() }) else null)
                            Section.Images -> ImagesScreen(state, rail,
                                onNewContainer = { ref -> newRef = ref; screen = "new" },
                                onCleanUp = { done -> service.cleanUpImages(forgetPulled = true, onDone = done) },
                                onDownload = { ref, wait -> service.pullImage(ref, wait) },
                                records = androidx.compose.runtime.produceState(emptyList<io.github.keplersj.selkie.storage.KeptVersion>(), state.status, state.containers) {
                                    value = withContext(Dispatchers.IO) { io.github.keplersj.selkie.storage.ImageRecords.read(
                                        io.github.keplersj.selkie.engine.engineEnvFrom(this@MainActivity, dns = emptyList()).droidcRoot) }
                                }.value,
                                toFree = androidx.compose.runtime.produceState<Long?>(null, state.pulled, state.containers, op) {
                                    value = service.cleanUpPlan(forgetPulled = true)
                                }.value,
                                variants = tunedVariants, metered = onMetered, sizes = io.github.keplersj.selkie.ui.rememberSizes(listed.distinct()),
                                onPublishers = { screen = "publishers" },
                                publishers = androidx.compose.runtime.produceState<String?>(null, state.containers) {
                                    value = withContext(Dispatchers.IO) { io.github.keplersj.selkie.trust.Publishers.read(
                                        io.github.keplersj.selkie.engine.engineEnvFrom(this@MainActivity, dns = emptyList()).droidcRoot) }
                                        .map { io.github.keplersj.selkie.trust.Publishers.name(it) }.distinct()
                                        .takeIf { it.isNotEmpty() }?.joinToString(", ")
                                }.value,
                                onOpenImage = { ref -> imageShown = ref; screen = "image" })
                            Section.Activity -> ActivityScreen(state, rail, awake = service.keepAwake.collectAsState().value,
                                nextTimer = service.nextTimer.collectAsState().value,
                                onStopContainer = { service.stopContainer(it) },
                                onCloseTerminal = { t -> service.terminalSession(t.id)?.let(service::closeSession) },
                                onOpenTask = { opHidden = false },
                                onClearHistory = { service.clearHistory() },
                                onCancelTask = { service.cancelOperation() },
                                onOpenHistory = { h ->
                                    h.container?.let { c ->
                                        if (h.ok) linkedContainer.value = c else { logsOf = c; screen = "logs" }
                                    }
                                },
                                preview = io.github.keplersj.selkie.display.SessionPreview.last.collectAsState().value
                                    ?.let { b -> remember(b) { b.asImageBitmap() } },
                                onOpenRootRequest = { r -> laterRoot = laterRoot - (r.container to r.id) },
                                onReturnToDesktop = { c -> if (c != state.container) service.selectContainer(c); openDesktop() },
                                onStopDesktop = { service.stopDesktop() },
                                onOpenTerminal = { t ->
                                    // Where Android is already showing windows, a terminal gets its own.
                                    val window = (ctx as? android.app.Activity)?.takeIf { !full && TerminalWindowActivity.wanted(it) }
                                    if (window != null) TerminalWindowActivity.open(window, t.id)
                                    else {
                                        if (t.container != state.container) service.selectContainer(t.container)
                                        openSession = t.id; openTerminal()
                                    }
                                },
                                onStopAll = {
                                    service.stopDesktop()
                                    service.terminalSessions().forEach { service.closeSession(it) }
                                },
                                onDismissDesktopError = { service.dismissDesktopError() })
                            Section.Settings -> SettingsScreen(rail, phantom, state.suFound,
                                onPhantomHelp = { screen = "phantom" },
                                onAbout = { screen = "about" },
                                onStorage = { screen = "space" },
                                onIntegrations = { screen = "integrations" },
                                onTransfer = { screen = "transfer" },
                                onPermissions = { permissionsFor = null; screen = "permissions" },
                                onPublishers = { screen = "publishers" },
                                onTrackpad = if (!tv && io.github.keplersj.selkie.platform.PhoneHid.offered(this@MainActivity))
                                    ({ screen = "trackpad" }) else null,
                                toBringBack = state.missingContainers.size,
                                integration = TrustText.summary(state.trustMembers, state.trustChoices, state.trustLoaded),
                                containers = summaries(state).map { it.name },
                                onShape = { screen = "shape" },
                                onTerminal = { screen = "terminal-settings" },
                                engineBlockers = service.engineBlockers())
                        }
                    }
                    if (tv) {
                        // Back from another tab returns to Containers; from Containers it leaves Selkie.
                        BackHandler(enabled = section != Section.Containers) { section = Section.Containers }
                        TvScaffold(section, onSection = { section = it }, inputs = inputs, onNewContainer = newContainer) { body(true) }
                    } else SectionScaffold(section, onSection = { section = it }, onNewContainer = newContainer,
                        showNavigation = !(section == Section.Containers && homeDetail),
                        railFooter = if (xr) ({ XrSpaceRailItem(full, setSpace) }) else null, orbiter = full,
                        sections = if (car) io.github.keplersj.selkie.ui.CAR_SECTIONS else Section.entries,
                        onEdge = { edge = it }) { rail -> body(rail) }
                }
            }
            if (edgePage) io.github.keplersj.selkie.ui.StatusBarShade()
        } } }

        if (driving) Box(Modifier.fillMaxSize().safeDrawingPadding()) { CarDrivingScreen(state) }
        else if (full) {
            // A screen that went full screen before the switch moves into its panel.
            LaunchedEffect(Unit) {
                if (screen == "desktop") { xrDesktop = true; screen = "auto" }
                if (screen == "terminal") { xrTerminal = true; screen = "auto" }
            }
            XrImmersiveGate(state.desktopContainer ?: state.container, full = true, setSpace, prompts = state.rootRequests.isNotEmpty()) { XrPanels(
                desktopSize = (state.desktop as? DesktopState.Running)?.let { it.width to it.height },
                main = { Column { XrRunningBanner(full = true, setSpace); main() } },
                creating = if (screen == "new") ({ newScreen(null) }) else null,
                desktop = if (xrDesktop) ({
                    DesktopScreen(service, immersive = false,
                        onTerminal = {
                            state.desktopContainer?.let { if (it != state.container) service.selectContainer(it) }
                            xrTerminal = true
                        },
                        onBack = { xrDesktop = false; service.refreshStatus() })
                }) else null,
                terminal = if (xrTerminal) ({
                    key(openSession) { TerminalScreen(service, onBack = { xrTerminal = false; openSession = null; service.refreshStatus() },
                        initialSession = openSession, onRootRequest = { r -> laterRoot = laterRoot - (r.container to r.id) }) }
                }) else null,
            ) }
        } else if (xr) {
            // In Home Space an app can still ask for the view; starting it moves Selkie to Full Space.
            XrImmersiveGate(state.desktopContainer ?: state.container, full = false, setSpace, prompts = state.rootRequests.isNotEmpty()) {
                Column { XrRunningBanner(full = false, setSpace); main() }
            }
        } else main()
    }
}

private class HomeShortcuts(val newTerminal: () -> Unit, val newContainer: () -> Unit, val section: (Section) -> Unit,
                            val search: () -> Unit)

/** The app's Ctrl shortcuts, from the desktop window design. */
internal enum class Shortcut(val keyCode: Int, val label: String) {
    NewTerminal(KeyEvent.KEYCODE_T, "New terminal"),
    NewContainer(KeyEvent.KEYCODE_N, "New container"),
    Settings(KeyEvent.KEYCODE_COMMA, "Settings"),
    Search(KeyEvent.KEYCODE_F, "Search containers"),
}

internal fun shortcutFor(keyCode: Int): Shortcut? = Shortcut.entries.firstOrNull { it.keyCode == keyCode }

/** Ctrl+1 to Ctrl+4 open the sections in the navigation's order. */
internal val SECTION_KEYS = intArrayOf(KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_2, KeyEvent.KEYCODE_3, KeyEvent.KEYCODE_4)

internal fun sectionFor(keyCode: Int): Section? = SECTION_KEYS.indexOf(keyCode).takeIf { it >= 0 }?.let { Section.entries[it] }
