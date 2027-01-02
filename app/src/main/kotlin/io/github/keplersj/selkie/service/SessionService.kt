package io.github.keplersj.selkie.service

import io.github.keplersj.selkie.platform.endNow
import io.github.keplersj.selkie.platform.Gamepads
import io.github.keplersj.selkie.platform.Gamepads.Reply
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import io.github.keplersj.selkie.FilePickerActivity
import io.github.keplersj.selkie.MainActivity
import io.github.keplersj.selkie.audio.GuestAudio
import io.github.keplersj.selkie.engine.rootModeEnabled
import io.github.keplersj.selkie.engine.AppEntry
import io.github.keplersj.selkie.engine.AppList
import io.github.keplersj.selkie.engine.DroidcClient
import io.github.keplersj.selkie.engine.DroidcError
import io.github.keplersj.selkie.engine.DroidcEvent
import io.github.keplersj.selkie.engine.DroidcOutcome
import io.github.keplersj.selkie.engine.EngineBlocker
import io.github.keplersj.selkie.engine.EngineEnv
import io.github.keplersj.selkie.engine.ErrorKind
import io.github.keplersj.selkie.display.DisplayScale
import io.github.keplersj.selkie.display.GuestClipboard
import io.github.keplersj.selkie.display.NativeCompositor
import io.github.keplersj.selkie.engine.RootShell
import io.github.keplersj.selkie.engine.SessionChoice
import io.github.keplersj.selkie.engine.SessionDefaults
import io.github.keplersj.selkie.engine.SessionEntry
import io.github.keplersj.selkie.engine.SessionPick
import io.github.keplersj.selkie.engine.OnShapeChange
import io.github.keplersj.selkie.engine.OnDisplay
import io.github.keplersj.selkie.engine.ShapeChange
import io.github.keplersj.selkie.ui.deviceClassOf
import io.github.keplersj.selkie.engine.apps
import io.github.keplersj.selkie.engine.containers
import io.github.keplersj.selkie.engine.engineEnvFrom
import io.github.keplersj.selkie.engine.engineUpdaterFrom
import io.github.keplersj.selkie.engine.setDirectLauncherEnabled
import io.github.keplersj.selkie.engine.setRootModeEnabled
import io.github.keplersj.selkie.engine.shellSpec
import io.github.keplersj.selkie.engine.launchAvailabilityProblem
import io.github.keplersj.selkie.link.AdbRequests
import io.github.keplersj.selkie.gamepad.GamepadBridge
import io.github.keplersj.selkie.gpu.VenusServer
import io.github.keplersj.selkie.usb.UsbBridge
import io.github.keplersj.selkie.link.AndroidState
import io.github.keplersj.selkie.link.AndroidStateTree
import io.github.keplersj.selkie.link.AndroidStateWatcher
import io.github.keplersj.selkie.link.Appearance
import io.github.keplersj.selkie.link.AppearanceWatcher
import io.github.keplersj.selkie.link.BatteryWatcher
import io.github.keplersj.selkie.link.FilePicker
import io.github.keplersj.selkie.link.DoNotDisturbWatcher
import io.github.keplersj.selkie.link.LockStateWatcher
import io.github.keplersj.selkie.link.MemoryWatcher
import io.github.keplersj.selkie.link.PowerSaveWatcher
import io.github.keplersj.selkie.link.GuestLink
import io.github.keplersj.selkie.link.GuestLinkMessage
import io.github.keplersj.selkie.link.GuestNotification
import io.github.keplersj.selkie.link.GuestNotifier
import io.github.keplersj.selkie.link.GuestVisibility
import io.github.keplersj.selkie.link.NetworkWatcher
import io.github.keplersj.selkie.link.SensorWatcher
import io.github.keplersj.selkie.link.SensorsWanted
import io.github.keplersj.selkie.link.OpenUri
import io.github.keplersj.selkie.link.PortalAsks
import io.github.keplersj.selkie.engine.status
import io.github.keplersj.selkie.media.GuestMedia
import io.github.keplersj.selkie.media.GuestMediaSnapshot
import io.github.keplersj.selkie.media.MediaBridge
import io.github.keplersj.selkie.platform.AppShortcuts
import io.github.keplersj.selkie.link.StateAccess
import io.github.keplersj.selkie.transfer.ContainerMemo
import io.github.keplersj.selkie.trust.Bridge
import io.github.keplersj.selkie.trust.Trust
import io.github.keplersj.selkie.trust.TrustLevel
import io.github.keplersj.selkie.platform.PhantomProcessCheck
import io.github.keplersj.selkie.platform.RootAccess
import io.github.keplersj.selkie.proot.EnterCommandBuilder
import io.github.keplersj.selkie.proot.DirectLauncher
import io.github.keplersj.selkie.proot.GuestFiles
import io.github.keplersj.selkie.proot.GuestRuntime
import io.github.keplersj.selkie.proot.Invocation
import io.github.keplersj.selkie.proot.ProotCommandBuilder
import io.github.keplersj.selkie.storage.SharedStorage
import io.github.keplersj.selkie.storage.StorageAccess
import io.github.keplersj.selkie.storage.StorageLayout
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Foreground service that owns droidc operations and terminal sessions so both survive the
 * activity going away. The UI binds and observes [state].
 */
class SessionService : Service() {
    inner class LocalBinder : Binder() { val service: SessionService get() = this@SessionService }

    private val binder = LocalBinder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(ServiceState())
    val state: StateFlow<ServiceState> = _state.asStateFlow()

    private val _keepAwake = MutableStateFlow<KeptAwake?>(null)
    /** A desktop app asks the screen to stay on (an idle inhibitor, through `droidc host-link`). */
    val keepAwake: StateFlow<KeptAwake?> = _keepAwake.asStateFlow()

    private var opJob: Job? = null
    private val operationNotifications by lazy {
        if (Build.VERSION.SDK_INT >= 36) OperationNotifications(this) else null
    }
    /** The watch remote: a no-op in builds without Play services. */
    private var watchLink: AutoCloseable? = null
    private var foreground = false
    private var lastNotify = 0L
    private var cpuGroupJob: Job? = null
    private var cpuWarning: String? = null

    /** A terminal and the container it runs in. */
    private class Term(val container: String, val session: TerminalSession)
    private val terminals = LinkedHashMap<String, Term>()
    /** Root-mode sessions: session id -> pid file their root shell wrote. */
    private val rootPidFiles = HashMap<String, File>()
    /** UI plugs its client in here; null while the activity is gone. */
    @Volatile var uiSessionClient: TerminalSessionClient? = null

    private val sessionClient = object : TerminalSessionClient {
        override fun onTextChanged(s: TerminalSession) { uiSessionClient?.onTextChanged(s) }
        override fun onTitleChanged(s: TerminalSession) { uiSessionClient?.onTitleChanged(s); publishSessions() }
        override fun onSessionFinished(s: TerminalSession) {
            noticeKilledTerminal(s)
            terminals.values.firstOrNull { it.session === s }?.let { t ->
                noteTerminal(t.container, "${s.mSessionName} ended, status ${s.exitStatus}")
            }
            uiSessionClient?.onSessionFinished(s); publishSessions()
        }
        override fun onCopyTextToClipboard(s: TerminalSession, text: String?) { uiSessionClient?.onCopyTextToClipboard(s, text) }
        override fun onPasteTextFromClipboard(s: TerminalSession?) { uiSessionClient?.onPasteTextFromClipboard(s) }
        override fun onBell(s: TerminalSession) { uiSessionClient?.onBell(s) }
        override fun onColorsChanged(s: TerminalSession) { uiSessionClient?.onColorsChanged(s) }
        override fun onTerminalCursorStateChange(state: Boolean) { uiSessionClient?.onTerminalCursorStateChange(state) }
        override fun getTerminalCursorStyle(): Int? = uiSessionClient?.terminalCursorStyle
        override fun logError(tag: String?, message: String?) {}
        override fun logWarn(tag: String?, message: String?) {}
        override fun logInfo(tag: String?, message: String?) {}
        override fun logDebug(tag: String?, message: String?) {}
        override fun logVerbose(tag: String?, message: String?) {}
        override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) {}
        override fun logStackTrace(tag: String?, e: Exception?) {}
    }

    private val prefs by lazy { getSharedPreferences(PREFS, MODE_PRIVATE) }

    /** The passwords Linux apps saved, encrypted, a pair of files for each container. */
    private val guestSecrets by lazy {
        io.github.keplersj.selkie.link.GuestSecrets.Store(File(filesDir, "saved-passwords"), io.github.keplersj.selkie.link.GuestSecrets.KeystoreCipher())
    }

    private fun newEnv(container: String = _state.value.container): EngineEnv =
        engineEnvFrom(this, container)
    private fun client(container: String = _state.value.container): DroidcClient = DroidcClient(newEnv(container))

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onCreate() {
        super.onCreate()
        // Whatever was running went with the last process, and so did answers given for that time only.
        StateAccess.endThisTime(prefs)
        io.github.keplersj.selkie.platform.NotificationRelay.onChange = { androidStateWatcher?.extraChanged() }
        io.github.keplersj.selkie.platform.AppShortcuts.migrateBranding(this)
        ensureChannel()
        operationNotifications?.clearInterrupted()
        val saved = prefs.getString(KEY_CONTAINER, null)?.takeIf { EngineEnv.isValidContainerName(it) }
        if (saved != null) _state.update { it.copy(container = saved) }
        val env = newEnv()
        _state.update { it.copy(rootMode = env.rootMode, suFound = env.su != null,
            directOffered = env.hasDirectLauncher, directLauncher = env.directLauncher) }
        // OpenXR apps in containers reach the headset here. An engine from before xrshim has nothing to connect.
        if (env.xrshimLib.isFile) xrHost = io.github.keplersj.selkie.platform.XrHost(env.xrSocket) {
            packageManager.hasSystemFeature("android.software.xr.api.spatial")
        }.takeIf { it.start() }
        refreshRootSession()
        _state.update { it.copy(desktopNames = prefs.all.entries.mapNotNull { (k, v) ->
                if (k.startsWith(KEY_DESKTOP_OF) && v is String) k.removePrefix(KEY_DESKTOP_OF) to v else null }.toMap(),
            tvAppsOf = prefs.all.entries.mapNotNull { (k, v) ->
                if (k.startsWith(KEY_TV_APPS_OF) && v is String) k.removePrefix(KEY_TV_APPS_OF) to TvAppRef.decode(v) else null }.toMap(),
            news = ImageNews.decode(prefs.getString(ImageNews.KEY, null)),
            history = History.decode(prefs.getString(History.KEY, null))) }
        noticeRestart()
        io.github.keplersj.selkie.transfer.SettingsMemo.restore(memoPrefs, prefs)
        refreshStatus()
        usbBridge = UsbBridge(this, env).apply { start() }
        gamepadBridge = GamepadBridge(this, env).apply { start() }
        venusServer = VenusServer(env).apply { start() }
        scheduleEngineUpdate()
        watchLink = WatchLink.start(this, state, scope,
            onStopDesktop = { stopDesktop() }, onCloseTerminals = { closeTerminals(it) },
            onRefuseRoot = { container, id ->
                // Message callbacks may arrive off the main thread.
                scope.launch {
                    _state.value.rootRequests.firstOrNull { it.container == container && it.id == id }
                        ?.let { answerRootRequest(it, RootChoice.Deny) }
                }
            })
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopEverything(); return START_NOT_STICKY }
        if (intent?.action == ACTION_BOOT) startChosenAtBoot()
        if (intent?.action == ACTION_TIMER) { onTimerAlarm(); if (!foreground) return START_NOT_STICKY }
        if (intent?.action == OperationNotifications.ACTION_DISMISSED) {
            operationNotifications?.dismiss(intent.data?.lastPathSegment)
            operationNotifications?.update(_state.value.operation)
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_MEDIA) {
            intent.getStringExtra(EXTRA_VERB)?.let { mediaBridge?.handleAction(it) }
            return START_NOT_STICKY
        }
        if (intent?.action == GuestNotifier.ACTION_BUTTON || intent?.action == GuestNotifier.ACTION_DISMISSED ||
            intent?.action == GuestNotifier.ACTION_SUMMARY_DISMISSED) {
            onGuestNotificationIntent(intent)
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_DENY_ROOT) {
            val container = intent.getStringExtra(EXTRA_CONTAINER)
            val id = intent.getLongExtra(EXTRA_REQUEST, -1)
            _state.value.rootRequests.firstOrNull { it.container == container && it.id == id }
                ?.let { answerRootRequest(it, RootChoice.Deny) }
            if (!foreground) return START_NOT_STICKY
        }
        // Entering the foreground promptly satisfies startForegroundService().
        updateForeground(force = true)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        destroying = true
        xrHost?.close()
        xrHost = null
        io.github.keplersj.selkie.platform.NotificationRelay.onChange = null
        io.github.keplersj.selkie.platform.NotificationRelay.wanted = false
        operationNotifications?.cancelRunning()
        stopDesktop()
        terminals.values.forEach { it.session.finishIfRunning() }
        // Selkie ended these itself, so the next start has nothing to explain.
        prefs.edit().remove(KEY_RUNNING).apply()
        stopAllServices()
        getSystemService(NotificationManager::class.java).cancel(ROOT_NOTIF_ID)
        watchLink?.close()
        usbBridge?.stop()
        gamepadBridge?.stop()
        venusServer?.stop()
        scope.cancel()
        runCatching { multicast?.release() }; multicast = null
        super.onDestroy()
    }

    // ---------------- status ----------------

    /** What [container] takes on this device: its files and its system. Null in root mode, whose files only root can count. */
    suspend fun containerUse(container: String): io.github.keplersj.selkie.storage.ContainerUse? = withContext(Dispatchers.IO) {
        if (rootModeEnabled(this@SessionService, container)) null
        else io.github.keplersj.selkie.storage.StorageUsage.measure(newEnv(container).droidcRoot, null)
            .containers.firstOrNull { it.name == container }
    }

    suspend fun readApps(container: String): Result<AppList> {
        val outcome = withContext(Dispatchers.IO) { client(container).apps() }
        val result = when (outcome) {
            is DroidcOutcome.Success -> runCatching { outcome.apps() }
            is DroidcOutcome.Failure -> Result.failure(IllegalStateException(outcome.error.message))
        }
        result.getOrNull()?.takeIf { it.container.isEmpty() || it.container == container }?.let {
            guestNotifier.setApps(container, it.apps, it.hidden.map { app -> app.id })
            AppShortcuts.removeUnavailable(this, container, it.apps)
            AppShortcuts.keepInStep(this, container, it.apps, it.hidden)
        }
        return result
    }

    fun refreshStatus() {
        scope.launch {
            val container = _state.value.container
            val c = client(container)
            val listed = withContext(Dispatchers.IO) { c.listContainers() }
            // A droidc from before containers has no `container list`: then only the selected one is known.
            val containers = (listed as? DroidcOutcome.Success)?.let { runCatching { it.containers() }.getOrNull() }
            if (containers != null && containers.none { it.name == container } && _state.value.operation !is Operation.Running) {
                // Removed (the default one too), or its first install failed before anything was deployed:
                // show the first container droidc lists. With none left, stay put and Home shows its empty state.
                val next = containers.firstOrNull()?.name
                    ?: EngineEnv.DEFAULT_CONTAINER.takeIf { container != EngineEnv.DEFAULT_CONTAINER }
                if (next != null) {
                    selectContainer(next)
                    return@launch
                }
            }
            _state.update { st ->
                st.copy(containers = mergeContainers(containers ?: st.containers.filter { it.name == container }, container))
            }
            // An image added, changed or removed since the trees were made changes what the group is shown.
            launch(Dispatchers.IO) { refreshTrust(containers) }
            if (containers != null) rememberContainers(containers)
            if (containers != null) askDesktops(containers, container)
            val outcome = withContext(Dispatchers.IO) { c.status() }
            if (_state.value.container != container) return@launch
            _state.update {
                when (outcome) {
                    is DroidcOutcome.Success -> it.copy(
                        status = runCatching { outcome.status() }.getOrNull(),
                        statusError = null, statusLoaded = true)
                    is DroidcOutcome.Failure -> it.copy(
                        statusError = outcome.error.message, statusLoaded = true)
                }
            }
            if (_state.value.status?.current != null) {
                val spec = withContext(Dispatchers.IO) { c.shellSpec() }
                val parsed = (spec as? DroidcOutcome.Success)?.let { runCatching { it.shellSpec() }.getOrNull() }
                if (_state.value.container != container) return@launch
                _state.update { it.copy(graphical = parsed?.session, graphicalSessions = parsed?.sessions.orEmpty(),
                    sessionPick = SessionChoice.read(prefs, container, formFactor())) }
                if (parsed != null) rememberDesktop(container, parsed.session?.takeIf { it.configured }?.let { it.name ?: "Desktop" })
                val apps = withContext(Dispatchers.IO) { c.apps() }
                if (_state.value.container != container) return@launch
                val parsedApps = (apps as? DroidcOutcome.Success)?.let { runCatching { it.apps() } }
                parsedApps?.getOrNull()?.let {
                    if (formFactor() == "tv") rememberTvApps(container, io.github.keplersj.selkie.ui.tvBigApps(it.apps))
                    guestNotifier.setApps(container, it.apps, it.hidden.map { app -> app.id })
                    AppShortcuts.removeUnavailable(this@SessionService, container, it.apps)
                    AppShortcuts.keepInStep(this@SessionService, container, it.apps, it.hidden)
                }
                _state.update {
                    when (apps) {
                        is DroidcOutcome.Success -> parsedApps!!.fold(
                            { l -> it.copy(apps = l, appsError = null) },
                            { e -> it.copy(apps = null, appsError = e.message ?: "unreadable app list") })
                        is DroidcOutcome.Failure -> it.copy(apps = null, appsError = apps.error.message)
                    }
                }
            } else {
                _state.update { it.copy(graphical = null, graphicalSessions = emptyList(), apps = null, appsError = null) }
            }
        }
    }

    /** The version of each container whose desktop was last asked about, so the list asks once a version. Main thread. */
    private val desktopAsked = HashMap<String, String>()

    /**
     * Learns the desktop of the containers that are not the [shown] one, which [refreshStatus] reads itself:
     * a container made and never opened had no Desktop button on its card until it was (seen on a tablet).
     */
    private fun askDesktops(listed: List<io.github.keplersj.selkie.engine.ContainerInfo>, shown: String) {
        val ask = listed.filter { c -> c.name != shown && c.current?.id.let { it != null && desktopAsked[c.name] != it } }
        if (ask.isEmpty()) return
        ask.forEach { desktopAsked[it.name] = it.current!!.id }
        scope.launch {
            for (c in ask) {
                val spec = withContext(Dispatchers.IO) { client(c.name).shellSpec() }
                val parsed = (spec as? DroidcOutcome.Success)?.let { runCatching { it.shellSpec() }.getOrNull() }
                // Not read: ask again at the next listing.
                if (parsed == null) { desktopAsked.remove(c.name); continue }
                if (_state.value.container == c.name) continue
                rememberDesktop(c.name, parsed.session?.takeIf { it.configured }?.let { it.name ?: "Desktop" })
            }
        }
    }

    /** So a container's card can offer its desktop without the container being opened first. */
    private fun rememberDesktop(container: String, desktop: String?) {
        prefs.edit().apply { if (desktop == null) remove(KEY_DESKTOP_OF + container) else putString(KEY_DESKTOP_OF + container, desktop) }.apply()
        _state.update { it.copy(desktopNames = if (desktop == null) it.desktopNames - container else it.desktopNames + (container to desktop)) }
    }

    /** So the TV home can offer another container's big-screen apps without it being opened first. */
    private fun rememberTvApps(container: String, apps: List<TvAppRef>) {
        if (_state.value.tvAppsOf[container].orEmpty() == apps) return
        prefs.edit().apply { if (apps.isEmpty()) remove(KEY_TV_APPS_OF + container) else putString(KEY_TV_APPS_OF + container, TvAppRef.encode(apps)) }.apply()
        _state.update { it.copy(tvAppsOf = if (apps.isEmpty()) it.tvAppsOf - container else it.tvAppsOf + (container to apps)) }
    }

    // ---------------- containers ----------------

    /** Shows [name] on Home; new operations, terminals and the desktop act on it. Not while an operation runs. */
    fun selectContainer(name: String) {
        if (!EngineEnv.isValidContainerName(name) || _state.value.operation is Operation.Running) return
        if (_state.value.container == name && _state.value.statusLoaded) return
        showContainer(name)
        refreshStatus()
    }

    private fun showContainer(name: String) {
        prefs.edit().putString(KEY_CONTAINER, name).apply()
        val env = newEnv(name)
        val root = env.rootMode
        _state.update { it.copy(container = name, status = null, statusError = null, statusLoaded = false, graphical = null, graphicalSessions = emptyList(),
            apps = null, appsError = null, rootMode = root, rootSession = false, rootMessage = null,
            directLauncher = env.directLauncher, directNote = directNotes[name]) }
        refreshRootSession()
    }

    /**
     * Makes container [name] by installing [ref] into it. It shares downloaded images with the others,
     * and gets its own deployments, /var, /home and desktop session. If the first install fails the
     * container never appears, and Home goes back to the default one.
     */
    fun createContainer(name: String, ref: String, insecure: Boolean, waitForWifi: Boolean = false) {
        if (!EngineEnv.isValidContainerName(name) || _state.value.operation is Operation.Running) return
        showContainer(name)
        switchTo(ref, insecure, waitForWifi)
    }

    /**
     * Deletes named container [name] after closing its terminals and desktop. Images no other container
     * uses are freed. [onDone] gets an error message, or null.
     */
    fun removeContainer(name: String, onDone: (String?) -> Unit = {}) {
        if (!EngineEnv.isValidContainerName(name) || _state.value.operation is Operation.Running) return
        // Taken first, so closing its sessions doesn't stop them in the background while droidc deletes.
        val left = takeServices(name)
        terminals.values.filter { it.container == name }.forEach { closeSession(it.session) }
        if (_state.value.desktopContainer == name) stopDesktop()
        // A root-mode container's files belong to the image's owners, so only root can delete them.
        val asRoot = newEnv(name).useRoot
        scope.launch {
            engineUsers++
            val outcome = try {
                yieldEngineUpdate()
                withContext(Dispatchers.IO) {
                    left?.let { stopServices(it, wait = true) }
                    client(EngineEnv.DEFAULT_CONTAINER).removeContainer(name, asRoot)
                }
            } finally {
                engineUsers--
            }
            if (outcome is DroidcOutcome.Success) {
                forgetRemembered(name)
                guestNotifier.removeContainer(name)
                guestSecrets.forget(name)
                StateAccess.forget(prefs, name)
                io.github.keplersj.selkie.files.ContainerDocuments.setShown(this@SessionService, name, true)
                setRootModeEnabled(this@SessionService, name, false)
                setDirectLauncherEnabled(this@SessionService, name, false)
                directNotes.remove(name)
                SessionChoice.forget(prefs, name)
                setPortalWithoutDesktop(name, false)
                rememberDesktop(name, null)
                rememberTvApps(name, emptyList())
                ShapeChange.forget(prefs, name)
                SharedStorage.forget(prefs, name)
                AppShortcuts.removeContainer(this@SessionService, name)
                AppShortcuts.keepInStep(this@SessionService, name, null)
            }
            onDone((outcome as? DroidcOutcome.Failure)?.error?.message)
            // refreshStatus moves Home to the next listed container when the shown one has gone.
            refreshStatus()
            activateEngineIfIdle()
        }
    }

    /** The container a terminal runs in. */
    fun containerOf(s: TerminalSession): String? = terminals.values.firstOrNull { it.session === s }?.container

    // ---------------- operations ----------------

    fun switchTo(ref: String, insecure: Boolean, waitForWifi: Boolean = false) =
        start(OpKind.SWITCH, ref, insecure, waitForWifi = waitForWifi) { c -> c.switch(ref, insecure) }

    /** Downloads [ref] and checks its signature, for a container made from it later. */
    fun pullImage(ref: String, waitForWifi: Boolean = false) =
        start(OpKind.PULL, ref, false, waitForWifi, onSuccess = { refreshPulled() }) { it.pull(ref) }

    // ---------------- newer versions ----------------

    private var checking = false

    /**
     * Asks the registries whether the installed images have a newer version. By itself at most once a day and
     * only on a network that costs nothing; [now] when the person asked.
     */
    fun checkForUpdates(now: Boolean = false) {
        if (checking) return
        val last = _state.value.news.values.maxOfOrNull { it.checkedAt } ?: 0L
        if (!now && (!UpdateCheckJob.enabled(prefs) || System.currentTimeMillis() - last in 0 until ImageNews.INTERVAL_MS ||
                io.github.keplersj.selkie.ui.metered(this))) return
        checking = true
        _state.update { it.copy(checkingUpdates = true) }
        scope.launch {
            // A check that fails keeps the answers there were, and must not leave the row busy for good.
            val news = runCatching { withContext(Dispatchers.IO) { UpdateCheckJob.check(prefs) } }.getOrNull()
            checking = false
            _state.update { it.copy(news = news ?: it.news, checkingUpdates = false) }
        }
    }

    /**
     * Drops what a registry said about [ref] before an update of it: the update may have brought a version
     * published since, which the old answer would show as one more update to make.
     */
    private fun forgetNews(ref: String?) {
        val news = ImageNews.without(_state.value.news, ref)
        prefs.edit().putString(ImageNews.KEY, ImageNews.encode(news)).apply()
        _state.update { it.copy(news = news) }
    }

    fun backgroundUpdateChecks(): Boolean = UpdateCheckJob.enabled(prefs)

    fun setBackgroundUpdateChecks(on: Boolean) {
        prefs.edit().putBoolean(ImageNews.KEY_BACKGROUND, on).apply()
        UpdateCheckJob.schedule(this, prefs)
    }

    private fun remember(e: HistoryEntry) {
        val l = History.add(_state.value.history, e)
        prefs.edit().putString(History.KEY, History.encode(l)).apply()
        _state.update { it.copy(history = l) }
    }

    fun clearHistory() {
        prefs.edit().remove(History.KEY).apply()
        _state.update { it.copy(history = emptyList()) }
    }

    /** What the running operation has written to its log so far. */
    fun operationLog(): String = opClient?.stderrTail().orEmpty()

    private var opClient: DroidcClient? = null
    private var goOnMetered: kotlinx.coroutines.CompletableDeferred<Unit>? = null

    /** Stops waiting for Wi-Fi: the person said to download on this network. */
    fun downloadAnyway() { goOnMetered?.complete(Unit) }

    /** Returns once a network that isn't metered works, or [downloadAnyway] was asked for. */
    private suspend fun waitForUnmetered() {
        val go = kotlinx.coroutines.CompletableDeferred<Unit>().also { goOnMetered = it }
        val cm = getSystemService(android.net.ConnectivityManager::class.java)
        val callback = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) { go.complete(Unit) }
        }
        try {
            cm.registerNetworkCallback(android.net.NetworkRequest.Builder()
                .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED).build(), callback)
            go.await()
        } finally {
            runCatching { cm.unregisterNetworkCallback(callback) }
            goOnMetered = null
        }
    }

    private var pullAsked = false

    /** Reads the images downloaded ahead of use, and asks the engine once whether it can do that. */
    private fun refreshPulled() {
        scope.launch {
            if (!pullAsked) {
                pullAsked = true
                val can = client(_state.value.container).canPull()
                _state.update { it.copy(canPull = can) }
            }
            val pulled = withContext(Dispatchers.IO) {
                io.github.keplersj.selkie.engine.Pulled.read(io.github.keplersj.selkie.engine.engineEnvFrom(this@SessionService, dns = emptyList()).droidcRoot)
            }
            _state.update { it.copy(pulled = pulled) }
        }
    }

    /** An image installed without a check is updated without one too, and the progress screen says so. */
    fun upgrade(waitForWifi: Boolean = false) = start(OpKind.UPGRADE, _state.value.status?.current?.imageRef,
        uncheckedUpdate(), waitForWifi) { it.upgrade() }

    /** As the engine decides it: an image nobody on its list covers. One it covers by now is checked after all. */
    private fun uncheckedUpdate(): Boolean {
        val cur = _state.value.status?.current?.takeIf { it.insecure } ?: return false
        val p = io.github.keplersj.selkie.trust.Publishers
        return p.publisherOf(p.read(io.github.keplersj.selkie.engine.engineEnvFrom(this, dns = emptyList()).droidcRoot), cur.imageRef) == null
    }
    /** Whatever runs from the version being left closes first: it would go on running a version that isn't in use. */
    fun rollback() {
        if (_state.value.operation is Operation.Running) return
        stopContainer(_state.value.container)
        start(OpKind.ROLLBACK, null, false) { it.rollback() }
    }
    fun fixOwnership() = start(OpKind.FIX_OWNERSHIP, null, false) { it.fixOwnership(undo = false) }

    // ---------------- root mode ----------------

    /**
     * For the selected container only. On: ask su (the root manager prompts), then apply the image's
     * ownership to its current deployment. Off: give every file back to the app
     * (`fix-ownership --undo`) so proot works again, then clear the setting. Refused while that
     * container's terminals or desktop run.
     */
    fun setRootMode(on: Boolean) {
        val st = _state.value
        val container = st.container
        if (st.operation is Operation.Running || st.rootProbing || on == st.rootMode) return
        if (terminals.values.any { it.container == container && it.session.isRunning } ||
            (desktopActive() && st.desktopContainer == container)) {
            _state.update { it.copy(rootMessage = "Close this container's terminals and desktop before switching root mode.") }
            return
        }
        if (on) scope.launch {
            _state.update { it.copy(rootProbing = true, rootMessage = "Waiting for root permission...") }
            val (probe, msg) = withContext(Dispatchers.IO) { RootAccess().probe() }
            val granted = probe == RootAccess.Probe.GRANTED
            if (granted) setRootModeEnabled(this@SessionService, container, true)
            _state.update { it.copy(rootProbing = false, rootMessage = msg) }
            if (_state.value.container != container) return@launch
            _state.update { it.copy(rootMode = granted, rootSession = false) }
            refreshRootSession()
            val cur = _state.value.status?.current
            if (granted && cur != null && !cur.imageOwned) fixOwnership()
        } else {
            val s = _state.value.status
            val imageOwned = listOfNotNull(s?.current, s?.previous).any { it.imageOwned }
            val off = {
                setRootModeEnabled(this, container, false)
                _state.update { if (it.container == container) it.copy(rootMode = false, rootSession = false, rootMessage = "Root mode is off.") else it }
            }
            if (imageOwned) start(OpKind.UNDO_OWNERSHIP, null, false, onSuccess = off) { it.fixOwnership(undo = true) }
            else off()
        }
    }

    /** Root alternative to the Developer options toggle. */
    fun disablePhantomKillerWithRoot(onDone: (Boolean) -> Unit) {
        scope.launch { onDone(withContext(Dispatchers.IO) { RootAccess().disablePhantomKiller() }) }
    }

    /** Runs a failed operation again, on the container it failed on. */
    fun retry(f: Operation.Failed, insecure: Boolean) {
        if (_state.value.operation is Operation.Running) return
        _state.update { it.copy(operation = Operation.Idle) }
        if (_state.value.container != f.container) showContainer(f.container)
        when (f.kind) {
            OpKind.SWITCH -> switchTo(f.ref ?: return, insecure)
            OpKind.UPGRADE -> upgrade()
            OpKind.ROLLBACK -> rollback()
            OpKind.FIX_OWNERSHIP -> fixOwnership()
            OpKind.UNDO_OWNERSHIP -> setRootMode(false)
            OpKind.PULL -> pullImage(f.ref ?: return)
        }
    }

    private fun start(
        kind: OpKind, ref: String?, insecure: Boolean,
        waitForWifi: Boolean = false,
        onSuccess: () -> Unit = {},
        flow: (DroidcClient) -> kotlinx.coroutines.flow.Flow<DroidcEvent>,
    ) {
        if (_state.value.operation is Operation.Running) return
        val container = _state.value.container
        ContainerLogs.begin(listOf(newEnv(container).droidcLog))
        val creating = kind == OpKind.SWITCH && _state.value.status?.current == null
        if (kind in LIVE_KINDS) {
            operationNotifications?.start(UUID.randomUUID().toString())
        }
        _state.update { it.copy(operation = Operation.Running(kind, ref, container = container, insecure = insecure,
            creating = creating)) }
        startForegroundService(Intent(this, SessionService::class.java))
        updateForeground(force = true)
        val c = client(container)
        opClient = c
        opJob = scope.launch {
            var result: DroidcEvent.Result? = null
            try {
                if (waitForWifi) {
                    _state.update { it.copy(operation = Operation.Running(kind, ref, Operation.WAITING, message = "Waiting for Wi-Fi",
                        container = container, insecure = insecure, creating = creating)) }
                    updateForeground(force = true)
                    waitForUnmetered()
                }
                yieldEngineUpdate()
                flow(c).collect { ev ->
                    when (ev) {
                        is DroidcEvent.Progress -> _state.update { st ->
                            st.copy(operation = Operation.Running(kind, ref, ev.phase, ev.current,
                                ev.total, ev.unit, ev.message, container, insecure, creating))
                        }
                        is DroidcEvent.Result -> result = ev
                        else -> {}
                    }
                    updateForeground()
                }
                var r = result
                // Root mode: the deployment now current must carry the image's owners (a rollback to
                // one made before root mode, or a switch that reused an older deployment).
                if (r?.ok == true && c.useRoot && kind in setOf(OpKind.SWITCH, OpKind.UPGRADE, OpKind.ROLLBACK)) {
                    val cur = (withContext(Dispatchers.IO) { c.status() } as? DroidcOutcome.Success)
                        ?.let { runCatching { it.status() }.getOrNull() }?.current
                    if (cur != null && !cur.imageOwned) {
                        _state.update { it.copy(operation = Operation.Running(kind, ref, "ownership",
                            message = "Applying image ownership", container = container, insecure = insecure,
                            creating = creating)) }
                        updateForeground(force = true)
                        c.fixOwnership(undo = false).collect { ev -> if (ev is DroidcEvent.Result) r = ev }
                    }
                }
                if (r?.ok == true) {
                    onSuccess()
                    if (creating) fillNew(container)
                    // What was just installed is the newest there is, whatever an earlier check found.
                    if (kind == OpKind.UPGRADE) forgetNews(ref)
                }
                _state.update {
                    it.copy(operation = if (r?.ok == true) Operation.Done(kind, "${kind.label} finished", container, creating)
                    else {
                        val last = (it.operation as? Operation.Running)?.takeIf { o -> o.phase == "download" }
                        Operation.Failed(kind, ref, insecure, r?.error ?: DroidcError(ErrorKind.INTERNAL, "no result"),
                            c.stderrTail(), container, creating, got = last?.current ?: 0, total = last?.total)
                    })
                }
                History.of(_state.value.operation, System.currentTimeMillis())?.let(::remember)
                updateForeground(force = true)
                refreshStatus()
            } catch (e: kotlinx.coroutines.CancellationException) {
                _state.update { it.copy(operation = Operation.Cancelled(kind)) }
                updateForeground(force = true)
                refreshStatus()
                throw e
            }
        }.apply { invokeOnCompletion { scope.launch { activateEngineIfIdle() } } }
    }

    private fun freed(o: DroidcOutcome): Long? = ((o as? DroidcOutcome.Success)?.data as? kotlinx.serialization.json.JsonObject)
        ?.get("bytes_freed")?.let { it as? kotlinx.serialization.json.JsonPrimitive }?.content?.toLongOrNull()

    /** What a clean-up would free, or null where the engine can't say or an operation is running. */
    suspend fun cleanUpPlan(forgetPulled: Boolean = false, dropPreviousOf: String? = null): Long? {
        if (_state.value.operation is Operation.Running) return null
        engineUsers++
        return try {
            withContext(Dispatchers.IO) {
                val env = newEnv(dropPreviousOf ?: _state.value.container)
                if (io.github.keplersj.selkie.engine.DroidcArgs.GC_PLAN !in featuresOf(env).orEmpty()) null
                else freed(DroidcClient(env).run(io.github.keplersj.selkie.engine.DroidcArgs.gcPlan(forgetPulled, dropPreviousOf != null), env.useRoot))
            }
        } finally { engineUsers-- }
    }

    /** Removes the version [container] could go back to; [onDone] is told why it couldn't, or null. */
    fun dropPrevious(container: String, onDone: (String?) -> Unit) {
        if (_state.value.operation is Operation.Running) return onDone("Something else is being installed")
        scope.launch {
            engineUsers++
            val outcome = try {
                yieldEngineUpdate()
                withContext(Dispatchers.IO) {
                    val env = newEnv(container)
                    DroidcClient(env).run(io.github.keplersj.selkie.engine.DroidcArgs.gcDropPrevious, env.useRoot)
                }
            } finally { engineUsers-- }
            onDone((outcome as? DroidcOutcome.Failure)?.error?.message)
            refreshStatus()
            activateEngineIfIdle()
        }
    }

    /**
     * Frees downloaded layers and old deployments no container uses (`droidc gc`), as the "Not enough
     * space" screen offers. [onDone] gets an error message, or null.
     */
    fun cleanUpImages(forgetPulled: Boolean = false, onDone: (String?) -> Unit = {}) {
        if (_state.value.operation is Operation.Running) return
        scope.launch {
            engineUsers++
            val outcome = try {
                yieldEngineUpdate()
                withContext(Dispatchers.IO) {
                    val c = client(_state.value.container)
                    if (forgetPulled && _state.value.canPull) c.gcPulled() else c.gc()
                }
            } finally {
                engineUsers--
            }
            onDone((outcome as? DroidcOutcome.Failure)?.error?.message)
            refreshPulled()
            activateEngineIfIdle()
        }
    }

    /** Kills droidc; it is crash-safe, the next command recovers staging. */
    fun cancelOperation() { opJob?.cancel() }

    // ---------------- engine updates ----------------

    /** Null in a build without engine updates (a Play build): no registry queries, only the bundled engine. */
    private val engineUpdater by lazy { engineUpdaterFrom(this) }
    /** The running check. Its pull holds droidc's root lock, so operations stop it first ([yieldEngineUpdate]). */
    private var engineUpdateJob: Job? = null
    /** Engine commands outside [opJob] still running (clean-up, container removal). Main thread. */
    private var engineUsers = 0

    /**
     * Nothing uses the engine: no terminal, desktop, terminal on its way, container services or operation.
     * Only then may the engine change. Main thread.
     */
    private fun engineIdle(): Boolean = engineBlockers().isEmpty()

    /** What uses the engine now, so a pending engine has to wait. Empty means nothing does. Main thread. */
    fun engineBlockers(): Set<EngineBlocker> = buildSet {
        if (terminals.values.any { it.session.isRunning } || starting.isNotEmpty()) add(EngineBlocker.TERMINALS)
        if (_state.value.desktopContainer != null) add(EngineBlocker.DESKTOP)
        if (synchronized(services) { services.isNotEmpty() }) add(EngineBlocker.SERVICES)
        if (opJob?.isActive == true || _state.value.operation is Operation.Running || engineUsers != 0) add(EngineBlocker.OPERATION)
    }

    private suspend fun engineIdleOnMain(): Boolean = withContext(Dispatchers.Main) { engineIdle() }

    /**
     * Activates an engine left pending, then at most once a day checks for a newer one and activates that
     * once nothing runs. Without engine updates this does nothing.
     */
    private fun scheduleEngineUpdate() {
        val updater = engineUpdater ?: return
        if (engineUpdateJob?.isActive == true) return
        engineUpdateJob = scope.launch(Dispatchers.IO) {
            // After an app update the downloaded engines are forgotten: check again now, not in a day.
            engineStep("reconcile") { updater.reconcile().also { if (it) prefs.edit().remove(KEY_ENGINE_CHECK).apply() } }
            engineStep("activate") { updater.activate { engineIdleOnMain() } }
            val last = prefs.getLong(KEY_ENGINE_CHECK, 0L)
            if (System.currentTimeMillis() - last !in 0 until ENGINE_CHECK_INTERVAL_MS) {
                engineStep("check") { updater.check() }
                prefs.edit().putLong(KEY_ENGINE_CHECK, System.currentTimeMillis()).apply()
                engineStep("activate") { updater.activate { engineIdleOnMain() } }
            }
        }
    }

    /** When something stops: a pending engine becomes the active one if nothing runs any more. */
    private fun activateEngineIfIdle() {
        val updater = engineUpdater ?: return
        if (engineUpdateJob?.isActive == true) return
        scope.launch(Dispatchers.IO) { engineStep("activate") { updater.activate { engineIdleOnMain() } } }
    }

    /** Logs an update step's outcome; an unexpected error is logged too, never thrown into the service's scope. */
    private suspend fun engineStep(name: String, step: suspend () -> Any) {
        try {
            val r = step()
            if (r !is io.github.keplersj.selkie.engine.EngineUpdater.Activation.NothingPending) {
                android.util.Log.i(ENGINE_TAG, "$name: $r")
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w(ENGINE_TAG, "$name failed", e)
        }
    }

    /** droidc's root lock fails fast, so a running pull is stopped (and retried another day) before an operation. */
    private suspend fun yieldEngineUpdate() {
        engineUpdateJob?.takeIf { it.isActive }?.cancelAndJoin()
    }

    fun dismissOperation() {
        if (_state.value.operation !is Operation.Running) _state.update { it.copy(operation = Operation.Idle) }
    }

    // ---------------- terminal sessions ----------------

    /**
     * The phone started: one background terminal for each container chosen to start with it, which
     * brings its services up. A container that is gone or has no image is skipped, and so is one in root
     * mode unless the engine runs whole sessions there (the root manager must already allow Selkie:
     * nobody is there to answer its question).
     */
    private fun startChosenAtBoot() {
        val chosen = io.github.keplersj.selkie.platform.StartAtBoot.chosen(prefs)
        scope.launch {
            for (name in chosen) {
                if (!EngineEnv.isValidContainerName(name) || terminals.values.any { it.container == name }) continue
                val env = newEnv(name)
                if (env.rootMode && withContext(Dispatchers.IO) { rootLauncher(env, null) } == null) continue
                runCatching { openSession(name) }
                    .onFailure { android.util.Log.w(TAG, "$name did not start with the phone", it) }
            }
            // Nothing started: don't stay in the foreground with nothing to show for it.
            updateForeground(force = true)
            if (runningSessions() == 0 && !desktopActive()) { foreground = false; stopForeground(STOP_FOREGROUND_REMOVE) }
        }
    }

    /** Starts a new proot shell session. Runs `shell-spec` first, so call off the main thread's critical path. */
    suspend fun openSession(of: String? = null): TerminalSession {
        val env = if (of == null) newEnv() else newEnv(of)
        val container = env.container
        // Until the terminal is in [terminals], keep this container's services from looking idle.
        starting[container] = (starting[container] ?: 0) + 1
        try {
            val outcome = withContext(Dispatchers.IO) { DroidcClient(env).shellSpec() }
            val spec = (outcome as? DroidcOutcome.Success)?.shellSpec()
                ?: error("shell-spec failed: ${(outcome as? DroidcOutcome.Failure)?.error?.message}")
            val id = UUID.randomUUID().toString()
            val pidFile = File(env.rootSessions, "$id.pid")
            val inv = withContext(Dispatchers.IO) {
                val storage = storageFor(env, spec)
                val launcher = rootLauncher(env, _state.value.takeIf { it.container == env.container }?.status?.current?.id)
                if (launcher != null) {
                    // The container's services first, as without root: the terminal joins the container
                    // their keeper made, and shares its session bus and its link to Android.
                    env.rootSessions.mkdirs()
                    val b = ensureServices(env) {
                        GuestFiles.prepare(env, spec, extraBinds = storage.binds)
                        ProotCommandBuilder(env, spec, overlays = GuestFiles.prepareSelinuxHiding(env) + portalOverlay(env, spec),
                            guestEnv = GuestFiles.guestEnv(env, spec), root = launcher)
                    }
                    b.interactiveShell(pidFile)
                } else if (env.useRoot) {
                    GuestFiles.prepare(env, spec, extraBinds = storage.binds)
                    env.rootSessions.mkdirs()
                    EnterCommandBuilder(env, spec, overlays = GuestFiles.prepareSelinuxHiding(env) + portalOverlay(env, spec),
                        seal = sealed(env, _state.value.takeIf { it.container == env.container }?.status?.current?.id)).interactiveShell(pidFile)
                } else {
                    val b = ensureServices(env) {
                        withDirect(env, ProotCommandBuilder(env, spec, GuestFiles.prepare(env, spec, extraBinds = storage.binds),
                            overlays = GuestFiles.prepareIdentity(env, spec) + GuestFiles.prepareSelinuxHiding(env) + portalOverlay(env, spec),
                            guestEnv = GuestFiles.guestEnv(env, spec), storage = storage.binds, gpu = allows(env.container, Bridge.Gpu)))
                    }
                    b.interactiveShell()
                }
            }
            if (env.useRoot) rootPidFiles[id] = pidFile
            val session = terminalSession(inv, env.filesDir.path, 4000, sessionClient)
            terminals[id] = Term(container, session)
            _state.update { it.copy(closed = it.closed.filterNot { c -> c.container == container }) }
            val n = terminals.values.count { it.container == container }
            session.mSessionName = if (env.isDefaultContainer) "Session $n" else "$container $n"
            noteTerminal(container, "${session.mSessionName} opened")
            startForegroundService(Intent(this, SessionService::class.java))
            publishSessions()
            updateForeground(force = true)
            keepUptimeCurrent()
            return session
        } finally {
            val n = (starting[container] ?: 1) - 1
            if (n > 0) starting[container] = n else starting.remove(container)
            stopIdleServices()
        }
    }

    /** Text to put at a new terminal's prompt once it is on screen, by the terminal's id. Never ends in a new line. */
    private val waitingPaste = HashMap<String, String>()

    /** Opens a terminal in [container] with [line] waiting at its prompt; returns the terminal's id. */
    suspend fun openTerminalWith(container: String, line: String): String? {
        val s = openSession(container)
        val id = terminals.entries.firstOrNull { it.value.session === s }?.key ?: return null
        waitingPaste[id] = line.filterNot { it.isISOControl() }
        return id
    }

    /** What waits for [s]'s prompt, once. */
    fun takePaste(s: TerminalSession): String? =
        terminals.entries.firstOrNull { it.value.session === s }?.key?.let(waitingPaste::remove)

    fun terminalSessions(): List<TerminalSession> = terminals.values.map { it.session }

    /** The session that [SessionInfo.id] names, while it is open. */
    fun terminalSession(id: String): TerminalSession? = terminals[id]?.session

    /** Closes everything open in [container]; its services stop once nothing is. */
    fun stopContainer(container: String) {
        if (_state.value.desktopContainer == container) stopDesktop()
        closeTerminals(container)
        stopIdleServices()
    }

    /** Closes every terminal open in [container]. */
    fun closeTerminals(container: String) {
        terminals.values.filter { it.container == container }.map { it.session }.forEach(::closeSession)
    }

    fun closeSession(s: TerminalSession) {
        if (s.isRunning) containerOf(s)?.let { noteTerminal(it, "${s.mSessionName} closed in Selkie") }
        s.finishIfRunning()
        terminals.entries.firstOrNull { it.value.session === s }?.key?.let { stopRoot(it) }
        terminals.values.removeAll { it.session === s }
        publishSessions()
        updateForeground(force = true)
    }

    private fun publishSessions() {
        val infos = terminals.entries.map { (id, t) ->
            val s = t.session
            SessionInfo(id, s.title ?: s.mSessionName ?: "Session", s.isRunning, t.container)
        }
        _state.update { it.copy(sessions = infos) }
        updateForeground()
        stopIdleServices()
    }

    private fun runningSessions() = terminals.values.count { it.session.isRunning }

    private var uptimeJob: Job? = null

    /**
     * Keeps each running container's fake `/proc/uptime`, `/proc/vmstat` and `/proc/swaps` current
     * (Selkie#15): Android hides the real ones, and files written once per launch stood still. Stops
     * when nothing runs.
     */
    private fun keepUptimeCurrent() {
        if (uptimeJob?.isActive == true) return
        // On the main dispatcher, like every other use of [terminals]; only the writes go to IO.
        uptimeJob = scope.launch {
            val cpus = Runtime.getRuntime().availableProcessors()
            while (isActive) {
                val containers = terminals.values.filter { it.session.isRunning }.map { it.container }.toMutableSet()
                if (desktopActive()) _state.value.desktopContainer?.let { containers += it }
                if (containers.isEmpty()) break
                val envs = containers.map { newEnv(it) }
                withContext(Dispatchers.IO) {
                    val up = SystemClock.elapsedRealtime() / 1000.0
                    val host = GuestFiles.hostFacts(cpus)
                    for (e in envs) GuestFiles.refresh(e, up, cpus, host)
                }
                delay(UPTIME_REFRESH_MS)
            }
        }
    }

    // ---------------- noticing that Android closed something ----------------

    @Volatile private var destroying = false
    private var lastRecord: String? = null

    /** Keeps what runs in preferences, so a start after Android ended the process can tell (see [noticeRestart]). */
    private fun recordRunning() {
        val st = _state.value
        val desktopC = st.desktopContainer.takeIf { desktopActive() }
        val recs = runRecords(desktopC, st.desktopApp?.id, st.desktopApp?.name,
            terminals.values.filter { it.session.isRunning }.map { it.container }, bootCount())
        val enc = encodeRunRecords(recs)
        if (enc == lastRecord) return
        lastRecord = enc
        prefs.edit().apply { if (recs.isEmpty()) remove(KEY_RUNNING) else putString(KEY_RUNNING, enc) }.apply()
        io.github.keplersj.selkie.platform.ContainerTileService.refresh(this)
        io.github.keplersj.selkie.platform.ContainerWidget.refresh(this)
        io.github.keplersj.selkie.files.ContainerDocuments.refresh(this)
    }

    /** A new process that finds sessions recorded as running: the previous one ended without stopping them. */
    private fun noticeRestart() {
        // Only a new process: the service can be created again in the same one, which ended nothing.
        if (restartChecked) return
        restartChecked = true
        val leftovers = Leftovers(self = android.os.Process.myPid(), programs = listOf(
            File(applicationInfo.nativeLibraryDir), filesDir, File("/data/data/$packageName/files")).distinct())
            .stop { android.os.Process.killProcess(it) }
        if (leftovers > 0) android.util.Log.i(TAG, "stopped $leftovers process(es) the previous run left")
        val left = decodeRunRecords(prefs.getString(KEY_RUNNING, null))
        if (left.isEmpty()) return
        prefs.edit().remove(KEY_RUNNING).apply()
        val (kind, at) = lastExit()
        val closed = closedAfterRestart(left, kind, at, bootCount(), leftovers) { c -> logTail(newEnv(c)) }
        android.util.Log.i(TAG, "previous run ended ($kind) with ${left.size} container(s) running")
        if (closed.isNotEmpty()) _state.update { it.copy(closed = closed) }
        closed.forEach { remember(History.of(it, System.currentTimeMillis())) }
    }

    @android.annotation.SuppressLint("InlinedApi")
    private fun lastExit(): Pair<ExitKind, Long?> {
        if (Build.VERSION.SDK_INT < 30) return ExitKind.Unknown to null
        val am = getSystemService(ActivityManager::class.java) ?: return ExitKind.Unknown to null
        val info = runCatching { am.getHistoricalProcessExitReasons(packageName, 0, 1).firstOrNull() }.getOrNull()
            ?: return ExitKind.Unknown to null
        val kind = when (info.reason) {
            ApplicationExitInfo.REASON_LOW_MEMORY -> ExitKind.LowMemory
            REASON_MEMORY_LIMITER -> ExitKind.MemoryLimit
            // Android 17 before its second quarterly release says it only in words.
            ApplicationExitInfo.REASON_OTHER -> if (info.description.orEmpty().contains("MemoryLimiter")) ExitKind.MemoryLimit else ExitKind.Other
            ApplicationExitInfo.REASON_USER_REQUESTED, ApplicationExitInfo.REASON_USER_STOPPED,
            // An update or a disabled package isn't Android closing it. The constants are plain ints, so they
            // compare fine on older devices, which never report them.
            ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE,
            ApplicationExitInfo.REASON_PACKAGE_UPDATED -> ExitKind.UserStopped
            ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE,
            ApplicationExitInfo.REASON_ANR -> ExitKind.Crash
            ApplicationExitInfo.REASON_EXIT_SELF -> ExitKind.ExitSelf
            else -> ExitKind.Other
        }
        return kind to info.timestamp
    }

    /** `ApplicationExitInfo.REASON_MEMORY_LIMITER`, added in 37.2 and so not in the SDK this builds with. */
    private val REASON_MEMORY_LIMITER = 17

    private fun bootCount(): Int? =
        Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, -1).takeIf { it >= 0 }

    private fun killedCause(): ClosedCause =
        if (PhantomProcessCheck(this).check() == PhantomProcessCheck.State.RESTRICTED) ClosedCause.ChildProcesses
        else ClosedCause.Other

    /** Selkie's screen is in front, rather than only its foreground service running. */
    private fun onScreen(): Boolean = ActivityManager.RunningAppProcessInfo().also {
        ActivityManager.getMyMemoryState(it)
    }.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND

    private fun noteKilled(k: Closed) {
        android.util.Log.w(TAG, "Android closed ${k.container}: desktop=${k.desktop} terminals=${k.terminals} cause=${k.cause}")
        _state.update { it.copy(closed = addKilled(it.closed, k)) }
        remember(History.of(k, System.currentTimeMillis()))
    }

    /** A terminal Selkie didn't close (still listed) that ended with SIGKILL. */
    /** The Terminals log: when one opened and how it ended, never its text. */
    private fun noteTerminal(container: String, text: String) {
        val file = newEnv(container).terminalsLog
        scope.launch(Dispatchers.IO) { synchronized(ContainerLogs) { ContainerLogs.note(file, text) } }
    }

    private fun noticeKilledTerminal(s: TerminalSession) {
        if (destroying) return
        val t = terminals.values.firstOrNull { it.session === s } ?: return
        if (!isSigkill(s.exitStatus)) return
        noteKilled(Closed(t.container, System.currentTimeMillis(), desktop = false, terminals = 1,
            cause = killedCause(), background = !onScreen()))
    }

    fun dismissClosed(container: String) {
        _state.update { it.copy(closed = it.closed.filterNot { c -> c.container == container }) }
    }

    // ---------------- graphical session ----------------

    @Volatile private var compositor: NativeCompositor? = null
    /** Whether [compositor] runs in app mode (one app at the display's scale) or session mode. */
    @Volatile private var compositorAppMode = false
    @Volatile private var desktop: Process? = null
    /** The desktop's sound on Android, while the desktop runs. */
    @Volatile private var audio: GuestAudio? = null
    /** Android's camera for the desktop, off until a program opens it and the person allows it. */
    @Volatile private var camera: io.github.keplersj.selkie.camera.GuestCamera? = null
    private var cameraGate = io.github.keplersj.selkie.camera.CameraGate()
    private var cameraOwner: String? = null
    /** Android's microphone for the desktop, only while the person allows it. */
    @Volatile private var mic: io.github.keplersj.selkie.audio.GuestMic? = null
    /** What the foreground service last declared to Android. */
    private var declaredTypes = 0
    /** Sharing the screen with [screenOwner]'s desktop; [screenWanted] while it is being set up too. */
    @Volatile private var screen: io.github.keplersj.selkie.screen.GuestScreen? = null
    @Volatile private var screenWanted = false
    /** Declared to Android as sharing the screen: only once the person said yes, never while asked. */
    @Volatile private var screenDeclared = false
    private var screenOwner: String? = null
    private var screenIn: ((Int, Int) -> io.github.keplersj.selkie.proot.Invocation)? = null
    private var screenLog: File? = null
    /** Frames are going to the guest's camera now. */
    @Volatile private var cameraSending = false
    /** Follows Android's look while any container's host-link runs. */
    private var appearanceWatcher: AppearanceWatcher? = null
    /** Fills each running container's `/run/android`; see [AndroidState]. */
    private var androidStateWatcher: AndroidStateWatcher? = null
    /** By container, while its services run. */
    private val stateTrees = java.util.concurrent.ConcurrentHashMap<String, AndroidStateTree>()
    /** The desktop's media players, shown as an Android media session, while the desktop runs. */
    @Volatile private var media: GuestMedia? = null
    @Volatile private var mediaBridge: MediaBridge? = null
    /** The guest's notifications in Android's shade (and so on a paired watch). */
    internal val guestVisibility = GuestVisibility(onChange = { desktopShownChanged() }) {
        getSystemService(PowerManager::class.java)?.isInteractive == true
    }
    /** Linux timers that wake the phone; see [io.github.keplersj.selkie.platform.TimerAlarms]. */
    private val timerAlarms by lazy { io.github.keplersj.selkie.platform.TimerAlarms(this) }

    /**
     * A Linux timer's alarm rang: the phone stays awake long enough for the container's manager to see
     * the time and start the timer's service, and a paused desktop runs for that long too.
     */
    private fun onTimerAlarm() {
        if (synchronized(services) { services.isEmpty() }) return
        runCatching {
            getSystemService(PowerManager::class.java)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "selkie:timer")
                ?.acquire(io.github.keplersj.selkie.platform.TimerAlarms.AWAKE_MS)
        }
        if (desktopPaused) {
            resumeDesktop()
            scope.launch { delay(io.github.keplersj.selkie.platform.TimerAlarms.AWAKE_MS); desktopShownChanged() }
        }
        // The manager writes the next one once it has run this one; until then, don't ring again for it.
        scope.launch(Dispatchers.IO) { delay(5_000); timerAlarms.schedule() }
    }

    /** The desktop's process is stopped (DesktopPause). */
    @Volatile private var desktopPaused = false
    private var pauseJob: Job? = null

    /** Pauses the desktop a moment after its screen goes, and continues it as soon as one is back. */
    private fun desktopShownChanged() {
        val container = _state.value.desktopContainer
        val shown = container != null && guestVisibility.isShown(container)
        pauseJob?.cancel()
        pauseJob = null
        if (shown || !DesktopPause.enabled(prefs)) { resumeDesktop(); return }
        pauseJob = scope.launch {
            delay(DesktopPause.DELAY_MS)
            val c = _state.value.desktopContainer ?: return@launch
            val busy = screen != null || screenWanted || cameraSending || mic != null
            if (!DesktopPause.shouldPause(DesktopPause.enabled(prefs), desktop?.isAlive == true, guestVisibility.isShown(c), busy)) return@launch
            val pid = desktop?.let(DesktopPause::pidOf) ?: return@launch
            desktopPaused = true
            android.os.Process.sendSignal(pid, DesktopPause.SIGSTOP)
            android.util.Log.i(TAG, "desktop paused while off screen")
        }
    }

    /** Continues a paused desktop. Always before it is stopped: a stopped process ignores "quit" until continued. */
    private fun resumeDesktop() {
        pauseJob?.cancel()
        pauseJob = null
        if (!desktopPaused) return
        desktopPaused = false
        desktop?.let(DesktopPause::pidOf)?.let { android.os.Process.sendSignal(it, DesktopPause.SIGCONT) }
        android.util.Log.i(TAG, "desktop continued")
    }
    private val guestNotifier by lazy { GuestNotifier(this, guestVisibility::isVisible) }
    private var batteryWatcher: BatteryWatcher? = null
    private var powerSaveWatcher: PowerSaveWatcher? = null
    private var memoryWatcher: MemoryWatcher? = null
    private var lockStateWatcher: LockStateWatcher? = null
    private var doNotDisturbWatcher: DoNotDisturbWatcher? = null
    /** Hands the guest the USB devices Android granted (fastboot, adb). */
    private var usbBridge: UsbBridge? = null
    private var gamepadBridge: GamepadBridge? = null
    private var venusServer: VenusServer? = null

    /** Whether this build has the render server that gives a container without root the device's GPU. */
    val gpuOffered: Boolean by lazy { newEnv().hasVenus }
    private var networkWatcher: NetworkWatcher? = null
    /** Android's sensors, listened to only while something in a guest reads them. */
    private var sensorWatcher: SensorWatcher? = null
    private var desktopJob: Job? = null

    /** The running compositor, for the view that shows it. */
    fun compositor(): NativeCompositor? = compositor

    /** The app [startDesktop] opens on its own instead of the session; see [prepareApp]. */
    @Volatile private var pendingApp: AppEntry? = null

    /**
     * Has the next [startDesktop] open [app] on its own, full screen, instead of the whole desktop.
     * Returns why it can't, or null. The compositor shows one thing at a time, so an app waits until
     * the desktop or another app is closed; the same app already showing is fine.
     */
    fun prepareApp(app: AppEntry): String? {
        val st = _state.value
        app.launchAvailabilityProblem()?.let { return it }
        if (st.desktop is DesktopState.Starting || st.desktop is DesktopState.Running) {
            if (st.desktopContainer == st.container && st.desktopApp?.id == app.id) return null
            val what = st.desktopApp?.name ?: "the desktop"
            return "Close $what in ${st.desktopContainer} first. Selkie shows one at a time."
        }
        if (st.rootMode && !st.rootSession) return "Apps don't open in root mode yet. Turn root mode off for this container to use them."
        pendingApp = app
        _state.update { it.copy(desktop = DesktopState.Stopped, desktopApp = app) }
        return null
    }

    /** The apps to open in the whole desktop once it runs; see [openInside]. */
    private var pendingInside: AppEntry? = null
    private val insideRuns = mutableListOf<Pair<Process, File?>>()

    /**
     * Opens [app] inside the selected container's desktop rather than on its own: now if the desktop
     * runs, else once the next [startDesktop] has started it. Returns why it can't, or null.
     */
    fun openInside(app: AppEntry): String? {
        val st = _state.value
        app.launchAvailabilityProblem()?.let { return it }
        val up = st.desktop is DesktopState.Starting || st.desktop is DesktopState.Running
        if (up && (st.desktopContainer != st.container || st.desktopApp != null)) {
            val what = st.desktopApp?.name ?: "the desktop"
            return "Close $what in ${st.desktopContainer} first. Selkie shows one at a time."
        }
        if (!up) prepareDesktop()
        if (st.desktop is DesktopState.Running) launchInside(newEnv(), app) else pendingInside = app
        return null
    }

    private fun launchInside(env: EngineEnv, app: AppEntry) {
        scope.launch {
            val started = withContext(Dispatchers.IO) {
                runCatching {
                    val spec = (DroidcClient(env).shellSpec() as? DroidcOutcome.Success)?.shellSpec() ?: error("shell-spec failed")
                    val b = builder(env, spec, rootLauncher(env, _state.value.takeIf { it.container == env.container }?.status?.current?.id))
                    val pid = if (env.useRoot) File(env.rootSessions.apply { mkdirs() }, "inside-${SystemClock.elapsedRealtime()}.pid") else null
                    val inv = b.inDesktop(app.argv, pidFile = pid)
                    val pb = ProcessBuilder(inv.argv).redirectErrorStream(true)
                        .redirectOutput(ProcessBuilder.Redirect.appendTo(env.desktopLog))
                    pb.environment().apply { clear(); putAll(inv.env) }
                    pb.start() to pid
                }
            }
            val run = started.getOrElse {
                android.util.Log.w(TAG, "${app.id} didn't open in the desktop", it)
                return@launch
            }
            // The desktop may have gone while this one was starting.
            if (_state.value.desktopContainer != env.container) { stopInside(run); return@launch }
            insideRuns.removeAll { !it.first.isAlive }
            insideRuns += run
        }
    }

    /** Apps opened inside the desktop go with it. */
    private fun stopInside() {
        pendingInside = null
        insideRuns.forEach(::stopInside)
        insideRuns.clear()
    }

    private fun stopInside(run: Pair<Process, File?>) {
        run.first.destroy()
        Thread { if (!run.first.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) run.first.endNow() }.start()
        stopRootFile(run.second)
    }

    /** The next [startDesktop] starts the whole desktop (undoes [prepareApp] if it never ran). */
    fun prepareDesktop() {
        val st = _state.value
        if (st.desktop is DesktopState.Starting || st.desktop is DesktopState.Running) return
        pendingApp = null
        pendingInside = null
        _state.update { it.copy(desktop = DesktopState.Stopped, desktopApp = null) }
    }

    /** This device's shape as droidc's session `form_factors` name it; it changes as a fold opens. */
    private fun formFactor(): String = SessionChoice.formFactor(deviceClassOf(resources.configuration))

    /** The session [startDesktop] would start for the selected container on this device. */
    /** The session that would start for [container] if the device were [formFactor]'s shape. */
    fun pickFor(container: String, formFactor: String): SessionPick = SessionChoice.read(prefs, container, formFactor)

    /** What to do for [container] when the device changes shape under its desktop. */
    fun onShapeChange(container: String): OnShapeChange = ShapeChange.read(prefs, container)

    /** The choice for every container, and the containers told to keep their session. */
    fun shapeChangeChoice(): Pair<OnShapeChange, List<String>> = ShapeChange.read(prefs) to
        (ShapeChange.keptContainers(prefs) + ShapeChange.displayContainers(prefs)).distinct().sorted()

    fun setShapeChange(v: OnShapeChange) = ShapeChange.write(prefs, v)

    /** What to do for [container]'s desktop when a display is connected; null asks. */
    fun onDisplay(container: String): OnDisplay? = ShapeChange.onDisplay(prefs, container)

    fun rememberDisplay(container: String, v: OnDisplay) = ShapeChange.rememberDisplay(prefs, container, v)

    /** Keeps [container]'s session from now on when the device changes shape. */
    fun keepSessionOnShapeChange(container: String) = ShapeChange.keep(prefs, container)

    fun chosenSession(): SessionEntry? = _state.value.let {
        SessionChoice.choose(it.graphicalSessions, it.graphical?.id, it.sessionPick)
    }

    /**
     * Starts [id] from now on, on this device shape (or on every device when choosing by device is
     * off); null goes back to the one made for the device. A running desktop keeps its session.
     */
    fun chooseSession(id: String?) {
        val container = _state.value.container
        SessionChoice.write(prefs, container, _state.value.sessionPick, id)
        _state.update { it.copy(sessionPick = SessionChoice.read(prefs, container, formFactor())) }
    }

    /** Whether each device shape remembers its own session for the selected container. */
    fun setChooseByDevice(on: Boolean) {
        val container = _state.value.container
        SessionChoice.writeByDevice(prefs, container, on)
        _state.update { it.copy(sessionPick = SessionChoice.read(prefs, container, formFactor())) }
    }

    /**
     * Starts the compositor at [width]x[height] pixels (the view size) and the deployment's graphical
     * session at about that size ([DisplayScale.sessionSize]) and [scale] (by default from the
     * display's density; see [DisplayScale]). After [prepareApp], the app runs instead, on its own.
     * The session keeps running without the activity; the compositor holds frames while nothing
     * shows them.
     */
    fun startDesktop(width: Int, height: Int, scale: Float = DisplayScale.of(this)) {
        val st = _state.value.desktop
        if (st is DesktopState.Starting || st is DesktopState.Running) return
        val env = newEnv()
        val app = pendingApp
        _state.update { it.copy(desktop = DesktopState.Starting, desktopContainer = env.container, desktopApp = app,
            closed = it.closed.filterNot { c -> c.container == env.container }) }
        startForegroundService(Intent(this, SessionService::class.java))
        updateForeground(force = true)
        desktopJob = scope.launch {
            val p = try {
                withContext(Dispatchers.IO) {
                    if (!env.useRoot) SessionDefaults.refresh(env)
                    val outcome = DroidcClient(env).shellSpec()
                    val spec = (outcome as? DroidcOutcome.Success)?.shellSpec()
                        ?: error("shell-spec failed: ${(outcome as? DroidcOutcome.Failure)?.error?.message}")
                    // Older droidc lists no sessions and starts its only one; then no id is passed.
                    val pick = SessionChoice.read(prefs, env.container, formFactor())
                    val chosen = if (app == null) SessionChoice.choose(spec.sessions, spec.session?.id, pick) else null
                    if (app == null && spec.session?.configured != true && chosen == null) error("This image declares no graphical session. Configure one first.")
                    _state.update { it.copy(desktopSession = chosen?.title ?: spec.session?.name, desktopSessionId = chosen?.id) }
                    // Root mode leaves the files image-owned, which an app-uid proot can't write to: it takes
                    // an engine that runs the whole session as root.
                    val launcher = rootLauncher(env, _state.value.takeIf { it.container == env.container }?.status?.current?.id)
                    if (env.useRoot && launcher == null) error(if (app != null) "Apps don't open in root mode yet. Turn root mode off for this container to use them."
                        else "The desktop doesn't run in root mode yet. Turn root mode off for this container to use it.")
                    val b = ensureServices(env) { builder(env, spec, launcher) }
                    val rootPid = launcher?.let { File(env.rootSessions.apply { mkdirs() }, "desktop.pid") }
                    desktopRootPid = rootPid
                    val phone = app == null && DisplayScale.phoneSession(
                        io.github.keplersj.selkie.engine.ShapeChange.shapeOf(resources.configuration),
                        if (chosen != null) chosen.renderer else spec.session?.renderer)
                    val (sw, sh) = if (phone) width to height else DisplayScale.sessionSize(width, height)
                    val inv = if (app != null) b.app(app.argv, pidFile = rootPid)
                        else b.graphicalSession(sw, sh, scale, sessionId = chosen?.id, pidFile = rootPid)
                    // An app runs in app mode at the display's scale, so adaptive apps get about the
                    // width an Android app has, and its menus and popovers show. The session's own
                    // scale is [scale], applied by GNOME; screencast and non-phone compositors stay 1x.
                    val appMode = app != null
                    if (compositor != null && compositorAppMode != appMode) stopCompositor()
                    compositor = compositor ?: (if (appMode)
                        NativeCompositor.startApp(env.waylandSocket, width, height, DisplayScale.of(this@SessionService))
                    else if (phone) resources.displayMetrics.let { metrics ->
                        NativeCompositor.startPhone(env.waylandSocket, width, height, scale, metrics.xdpi, metrics.ydpi)
                    }
                    else NativeCompositor.start(env.waylandSocket, width, height)).also {
                        compositorAppMode = appMode
                        // What guest apps copy becomes Android's clip; CompositorView offers Android's back.
                        val owner = env.container
                        it.setClipboardListener(GuestClipboard.writer(this@SessionService, it) { allows(owner, Bridge.Clipboard) })
                    }
                    ContainerLogs.begin(listOf(env.desktopLog))
                    // One a crashed desktop left would send an app opened inside this one to a display that is gone.
                    File(env.guestRuntimeDir, ProotCommandBuilder.DESKTOP_RECORD).delete()
                    val pb = ProcessBuilder(inv.argv).redirectErrorStream(true)
                        .redirectOutput(env.desktopLog)
                    pb.environment().apply { clear(); putAll(inv.env) }
                    pb.start().also {
                        if (allows(env.container, Bridge.Sound)) audio = GuestAudio(b.audioOut(), env.audioLog).apply { start() }
                        screenOwner = env.container
                        screenLog = env.cameraLog
                        screenIn = { w, h -> b.screenIn(w, h, io.github.keplersj.selkie.screen.ScreenShare.FPS) }
                        if (allows(env.container, Bridge.Camera) &&
                            packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_CAMERA_ANY)) startCamera(b, env)
                        if (allows(env.container, Bridge.Sound) && AndroidState.Access.Microphone in stateAccessFor(env.container))
                            mic = io.github.keplersj.selkie.audio.GuestMic(b.audioIn(), env.audioLog).apply { start() }
                            updateForeground(force = true)
                        if (allows(env.container, Bridge.MediaControls)) startMedia(b, env)
                    }
                }
            } catch (e: Throwable) {
                // Throwable: a missing native library is an Error, and it must end up on screen too.
                if (e is kotlinx.coroutines.CancellationException) throw e
                android.util.Log.w(TAG, "desktop failed to start", e)
                _keepAwake.value = null
                stopCompositor()
                _state.update { it.copy(desktop = DesktopState.Failed(e.message ?: e.toString(), logTail(env), env.container, System.currentTimeMillis()),
                    desktopContainer = null, desktopSession = null, desktopSessionId = null) }
                updateForeground(force = true)
                stopIdleServices()
                return@launch
            }
            desktop = p
            android.util.Log.i(TAG, "${app?.id ?: "desktop session"} started at ${width}x$height")
            _state.update { it.copy(desktop = DesktopState.Running(width, height),
                desktopStartedAt = SystemClock.elapsedRealtime()) }
            updateForeground(force = true)
            keepUptimeCurrent()
            pendingInside?.let { if (app == null) launchInside(env, it) }
            pendingInside = null
            val code = withContext(Dispatchers.IO) { p.waitFor() }
            android.util.Log.i(TAG, "desktop session exited with $code; app ${if (onScreen()) "on screen" else "in the background"}, " +
                "container services ${synchronized(services) { services[env.container]?.alive }?.let { if (it) "running" else "not running" } ?: "none"}")
            if (desktop === p) {
                desktop = null
                stopInside()
                stopAudio()
                // The link stays for the container's terminals; the desktop's idle inhibitor went with it.
                _keepAwake.value = null
                stopCompositor()
                // SIGKILL that Selkie didn't send: Android closed it, which the containers list explains.
                val killed = code != 0 && isSigkill(code)
                if (killed) noteKilled(Closed(env.container, System.currentTimeMillis(), desktop = true,
                    appId = app?.id, appName = app?.name, cause = killedCause(), background = !onScreen(),
                    logTail = logTail(env)))
                // A failed app stays prepared, so Try again opens it again.
                if (code == 0 || killed) pendingApp = null
                val sessionName = _state.value.desktopSession
                _state.update { it.copy(desktop =
                    // A whole session that closed by itself says so; an app that closed is just closed.
                    if (code == 0 && app == null) DesktopState.Ended(env.container, sessionName, System.currentTimeMillis(), logTail(env, 6))
                    else if (code == 0 || killed) DesktopState.Stopped
                    else DesktopState.Failed("${app?.name ?: "The session"} exited with status $code", logTail(env),
                        env.container, System.currentTimeMillis()),
                    desktopContainer = null, desktopSession = null, desktopSessionId = null, desktopApp = if (code == 0 || killed) null else app) }
                if (code == 0 && app == null) remember(HistoryEntry(System.currentTimeMillis(),
                    "${sessionName ?: "The desktop"} in ${env.container} ended", "closed by itself", true, env.container))
                updateForeground(force = true)
                stopIdleServices()
            }
        }
    }

    /**
     * Stops the running desktop and starts session [id] in its place at [width]x[height], remembering it
     * for this device shape as [chooseSession] does. The old session gets up to three seconds to end.
     */
    fun switchSession(id: String, width: Int, height: Int) {
        chooseSession(id)
        val old = desktop
        stopDesktop()
        scope.launch {
            if (old != null) withContext(Dispatchers.IO) { old.waitFor(3, java.util.concurrent.TimeUnit.SECONDS) }
            if (_state.value.desktop is DesktopState.Stopped) startDesktop(width, height)
        }
    }

    private class BesideRun(val socket: String) {
        @Volatile var compositor: NativeCompositor? = null
        @Volatile var process: Process? = null
        /** Root mode: the file with the app's root process id. */
        @Volatile var rootPid: File? = null
        var job: kotlinx.coroutines.Job? = null
    }
    private val besideRuns = java.util.concurrent.ConcurrentHashMap<String, BesideRun>()

    fun besideCompositor(key: String): NativeCompositor? = besideRuns[key]?.compositor

    private fun setBeside(key: String, container: String, app: AppEntry, st: DesktopState?) = _state.update { s ->
        s.copy(besideApps = s.besideApps.filterNot { it.key == key } + listOfNotNull(st?.let { BesideApp(key, container, app, it) }))
    }

    /**
     * Opens [app] beside the app already showing, with a compositor and a Wayland socket of its own.
     * Returns why it can't, or null. See [BesideApps.problem] for when it can.
     */
    fun openBeside(app: AppEntry, width: Int, height: Int): String? {
        val st = _state.value
        val key = BesideApps.key(st.container, app.id)
        besideRuns[key]?.let { if (it.process?.isAlive == true || it.job?.isActive == true) return null }
        BesideApps.problem(st, app)?.let { return it }
        app.launchAvailabilityProblem()?.let { return it }
        val env = newEnv()
        val run = BesideRun(BesideApps.socketName(besideRuns.values.map { it.socket }))
        besideRuns[key] = run
        setBeside(key, env.container, app, DesktopState.Starting)
        val log = java.io.File(env.desktopLog.parentFile, "app-${run.socket}.log")
        run.job = scope.launch {
            val p = try {
                withContext(Dispatchers.IO) {
                    val outcome = DroidcClient(env).shellSpec()
                    val spec = (outcome as? DroidcOutcome.Success)?.shellSpec()
                        ?: error("shell-spec failed: ${(outcome as? DroidcOutcome.Failure)?.error?.message}")
                    val launcher = rootLauncher(env, _state.value.takeIf { it.container == env.container }?.status?.current?.id)
                    if (env.useRoot && launcher == null) error("Apps don't open in root mode yet. Turn root mode off for this container to use them.")
                    val b = ensureServices(env) { builder(env, spec, launcher) }
                    run.rootPid = launcher?.let { File(env.rootSessions.apply { mkdirs() }, "app-${run.socket}.pid") }
                    val inv = b.app(app.argv, display = run.socket, pidFile = run.rootPid)
                    run.compositor = NativeCompositor.startApp(java.io.File(env.guestRuntimeDir, run.socket), width, height,
                        DisplayScale.of(this@SessionService)).also {
                        val owner = env.container
                        it.setClipboardListener(GuestClipboard.writer(this@SessionService, it) { allows(owner, Bridge.Clipboard) })
                    }
                    val pb = ProcessBuilder(inv.argv).redirectErrorStream(true).redirectOutput(log)
                    pb.environment().apply { clear(); putAll(inv.env) }
                    pb.start()
                }
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                android.util.Log.w(TAG, "${app.id} failed to start beside", e)
                run.compositor?.stop(); run.compositor = null
                if (besideRuns[key] === run) setBeside(key, env.container, app, DesktopState.Failed(e.message ?: e.toString(), ""))
                return@launch
            }
            run.process = p
            if (besideRuns[key] !== run) { p.destroy(); return@launch }
            setBeside(key, env.container, app, DesktopState.Running(width, height))
            val code = withContext(Dispatchers.IO) { p.waitFor() }
            run.compositor?.stop(); run.compositor = null
            if (besideRuns[key] === run) {
                val tail = runCatching { log.readLines().takeLast(40).joinToString("\n") }.getOrDefault("")
                if (code == 0 || isSigkill(code)) { besideRuns.remove(key); setBeside(key, env.container, app, null) }
                else setBeside(key, env.container, app, DesktopState.Failed("${app.name} exited with status $code", tail))
                stopIdleServices()
            }
        }
        return null
    }

    /** Closes an app opened beside another, and its window with it. */
    fun closeBeside(key: String) {
        val run = besideRuns.remove(key) ?: run {
            _state.update { s -> s.copy(besideApps = s.besideApps.filterNot { it.key == key }) }; return
        }
        run.job?.cancel()
        run.process?.let { p ->
            p.destroy()
            Thread { if (!p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) p.endNow() }.start()
        }
        stopRootFile(run.rootPid)
        run.compositor?.stop(); run.compositor = null
        _state.update { s -> s.copy(besideApps = s.besideApps.filterNot { it.key == key }) }
    }

    /** Stops the session (proot `--kill-on-exit` takes the guest processes with it) and the compositor. */
    fun stopDesktop() {
        // Who asked: a session that ends without a tap on Stop can then be told from one Selkie ended.
        if (desktop != null) android.util.Log.i(TAG, "stopping the desktop of ${_state.value.desktopContainer}, asked by ${asker()}")
        resumeDesktop()
        // Selkie stopping the first app stops the ones beside it: they share its container's services.
        besideRuns.keys.toList().forEach(::closeBeside)
        val p = desktop
        desktop = null
        desktopJob?.cancel()
        desktopJob = null
        stopAudio()
        _keepAwake.value = null
        if (p != null) {
            p.destroy()
            endLater(_state.value.desktopContainer ?: _state.value.container) {
                if (!p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) p.endNow()
            }
        }
        stopInside()
        stopRootFile(desktopRootPid)
        desktopRootPid = null
        stopCompositor()
        pendingApp = null
        _state.update { it.copy(desktop = DesktopState.Stopped, desktopContainer = null, desktopSession = null, desktopSessionId = null, desktopApp = null) }
        updateForeground(force = true)
        stopIdleServices()
    }

    /** Bytes of the desktop's sound received from the guest and played on Android so far, or null without a desktop. */
    fun audioBytes(): Pair<Long, Long>? = audio?.let { it.received to it.played }

    /**
     * Starts `droidc host-link` for a container's sessions, terminals and desktop alike: the desktop follows
     * Android's look through it, and `droidc adb` in any session reaches Android through it.
     */
    private fun startLink(b: ProotCommandBuilder, env: EngineEnv): GuestLink {
        val container = env.container
        // A downloaded engine whose link never comes up, or speaks an unsupported protocol, is marked bad
        // by the digest it was started from; the bundled engine runs from the next start.
        val onEngineFailure = env.engineDir?.let { dir ->
            {
                android.util.Log.w(ENGINE_TAG, "downloaded engine ${dir.name} failed; the bundled engine runs from the next start")
                runCatching { engineUpdater?.engineFailed(dir) }.onFailure { android.util.Log.w(ENGINE_TAG, "cannot mark engine bad", it) }
                Unit
            }
        }
        val link = GuestLink(b.hostLink(io.github.keplersj.selkie.link.PortalAsks.ANSWERS), env.hostLinkLog, onEngineFailure) { m -> onLinkMessage(container, env, m) }
            .apply { start() }
        scope.launch(Dispatchers.Main) {
            if (appearanceWatcher == null)
                appearanceWatcher = AppearanceWatcher(this@SessionService) { sendAppearance() }.apply { start() }
            if (androidStateWatcher == null)
                androidStateWatcher = AndroidStateWatcher(this@SessionService, ::stateAccess, { stateTrees.values.toList() }, ::notificationFiles).apply { start() }
            androidStateWatcher?.let { it.refreshNow(); it.watchWrites() }
            if (batteryWatcher == null)
                batteryWatcher = BatteryWatcher(this@SessionService) { line -> sendToLinks(Bridge.Power, line) }.apply { start() }
            if (powerSaveWatcher == null)
                powerSaveWatcher = PowerSaveWatcher(this@SessionService) { line -> sendToLinks(Bridge.Power, line) }.apply { start() }
            if (memoryWatcher == null)
                memoryWatcher = MemoryWatcher(this@SessionService) { line -> sendToLinks(Bridge.Power, line) }.apply { start() }
            if (lockStateWatcher == null)
                lockStateWatcher = LockStateWatcher(this@SessionService) { line -> sendToLinks(Bridge.DeviceState, line) }.apply { start() }
            if (doNotDisturbWatcher == null)
                doNotDisturbWatcher = DoNotDisturbWatcher(this@SessionService) { line -> sendToLinks(Bridge.DeviceState, line) }.apply { start() }
            if (networkWatcher == null)
                networkWatcher = NetworkWatcher(this@SessionService) { line -> sendToLinks(Bridge.Network, line) }.apply { start() }
            if (sensorWatcher == null)
                sensorWatcher = SensorWatcher(this@SessionService) { line -> sendToLinks(Bridge.Sensors, line) }
        }
        return link
    }

    /**
     * Android's apps as entries in [container]'s app grid, when the person chose that, the container is
     * connected to Android and this engine passes app links; otherwise Selkie's entries are taken out.
     */
    private fun syncAndroidApps(container: String, env: EngineEnv, ready: GuestLinkMessage) {
        val can = runCatching {
            ready.body["capabilities"]?.jsonArray?.any { it.jsonPrimitive.contentOrNull == io.github.keplersj.selkie.link.AndroidApps.CAPABILITY }
        }.getOrNull() == true
        val on = can && allows(container, Bridge.Links) && io.github.keplersj.selkie.link.AndroidApps.enabled(prefs, container)
        scope.launch(Dispatchers.IO) {
            val su = env.su?.takeIf { env.useRoot }
            if (su != null) { syncAndroidAppsAsRoot(su, container, env, on); return@launch }
            runCatching {
                val dir = io.github.keplersj.selkie.link.AndroidApps.appsDir(
                    io.github.keplersj.selkie.files.HomeFiles.homeDir(env.droidcRoot, container)) ?: return@runCatching
                io.github.keplersj.selkie.link.AndroidApps.sync(dir,
                    if (on) io.github.keplersj.selkie.link.AndroidApps.installed(this@SessionService) else emptyList())
            }.onFailure { android.util.Log.w(TAG, "could not list Android's apps in $container", it) }
        }
    }

    /** Root mode: the entries are written to Selkie's cache and root puts them in the container's home. */
    private fun syncAndroidAppsAsRoot(su: String, container: String, env: EngineEnv, on: Boolean) {
        val apps = io.github.keplersj.selkie.link.AndroidApps
        val stage = File(cacheDir, "android-apps/$container")
        runCatching {
            stage.listFiles()?.forEach { it.delete() }
            stage.mkdirs()
            val staged = (if (on) apps.installed(this) else emptyList()).filter { apps.validPackage(it.pkg) }.associate { app ->
                apps.fileName(app.pkg) to File(stage, apps.fileName(app.pkg)).apply { writeText(apps.desktopEntry(app)) }
            }
            val script = apps.rootScript(io.github.keplersj.selkie.files.HomeFiles.homeDir(env.droidcRoot, container), staged)
            ProcessBuilder(RootShell.script(su, script)).redirectErrorStream(true).start().apply { inputStream.readBytes() }.waitFor()
        }.onFailure { android.util.Log.w(TAG, "could not list Android's apps in $container", it) }
        stage.listFiles()?.forEach { it.delete() }
    }

    private fun linkOf(container: String): GuestLink? = synchronized(services) { services[container]?.link }

    private fun onLinkMessage(container: String, env: EngineEnv, m: GuestLinkMessage) {
        when (m.kind) {
            "ready" -> {
                syncAndroidApps(container, env, m)
                // A restarted link knows none of this container's notifications already up, so they can't be acted on.
                guestNotifier.cancelContainer(container)
                // A restarted link's sensor stand-in has no claimants yet.
                scope.launch(Dispatchers.Main) { sensorWatcher?.want(container, SensorsWanted()) }
                sendCurrent(container)
            }
            // Each request below is dropped unless the container's level opens its bridge (see [Trust]):
            // the guest asked, but asking is all an image nobody vouched for gets to do.
            "keep-awake" -> {
                val on = allows(container, Bridge.KeepAwake) && m.body["on"]?.jsonPrimitive?.booleanOrNull == true
                _keepAwake.update { was -> if (on) was?.takeIf { it.container == container } ?: KeptAwake(container, System.currentTimeMillis()) else null }
            }
            "open-uri" -> if (allows(container, Bridge.Links)) OpenUri.uriFrom(m)?.let { uri ->
                scope.launch(Dispatchers.Main) { OpenUri.open(this@SessionService, uri) }
            }
            "notify" -> if (allows(container, Bridge.Notifications)) GuestNotification.parse(m.body)?.let {
                guestNotifier.show(it.copy(key = GuestNotification.scopedKey(container, it.key)))
            }
            "close-notification" -> (m.body["key"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                ?.let { guestNotifier.cancel(GuestNotification.scopedKey(container, it)) }
            "file-chooser" -> FilePicker.parse(m.body)?.let { r ->
                if (allows(container, Bridge.Files)) pickFile(container, env, r)
                else linkOf(container)?.send(FilePicker.errorLine(r.id, NOT_CONNECTED))
            }
            "access" -> PortalAsks.parseAccess(m.body)?.let { portalAccess(container, it) }
            "choose-app" -> PortalAsks.parseChooseApp(m.body)?.let { portalChooseApp(container, it) }
            "sensors-wanted" -> if (allows(container, Bridge.Sensors)) SensorsWanted.parse(m.body).let { w ->
                scope.launch(Dispatchers.Main) { sensorWatcher?.want(container, w) }
            }
            // fprintd's stand-in: a Linux program asks for a fingerprint. Android's own prompt answers,
            // for a container connected to Android; anything that stops it being shown is a no.
            "verify-user" -> io.github.keplersj.selkie.link.GuestVerify.parse(m.body)?.let { id ->
                val answer = { ok: Boolean -> linkOf(container)?.send(io.github.keplersj.selkie.link.GuestVerify.answerLine(id, ok)); Unit }
                val shown = allows(container, Bridge.Passwords) &&
                    io.github.keplersj.selkie.link.GuestVerify.begin(id, android.os.SystemClock.elapsedRealtime(), answer) &&
                    (runCatching { overImmersive(); startActivity(io.github.keplersj.selkie.link.GuestVerify.intent(this, id, container)) }.isSuccess ||
                        run { io.github.keplersj.selkie.link.GuestVerify.finish(id, false); true })
                if (!shown) answer(false)
            }
            // Saved passwords (GuestSecrets): kept here encrypted, the index handed back freely and the
            // secrets only after Android's own confirmation, for a container that may raise it.
            "secrets-open" -> if (allows(container, Bridge.Passwords)) scope.launch(Dispatchers.IO) {
                linkOf(container)?.send(io.github.keplersj.selkie.link.GuestSecrets.indexLine(guestSecrets.index(container)))
            }
            "secrets-save" -> io.github.keplersj.selkie.link.GuestSecrets.parseSave(m.body)?.let { save ->
                if (allows(container, Bridge.Passwords)) scope.launch(Dispatchers.IO) {
                    if (!guestSecrets.save(container, save)) android.util.Log.w(TAG, "could not keep $container's saved passwords")
                }
            }
            "secrets-unlock" -> io.github.keplersj.selkie.link.GuestVerify.parse(m.body)?.let { id ->
                val secrets = io.github.keplersj.selkie.link.GuestSecrets
                val verify = io.github.keplersj.selkie.link.GuestVerify
                val answer = { ok: Boolean ->
                    scope.launch(Dispatchers.IO) {
                        // Kept but unreadable (another phone's key) is a no: an empty yes would let the
                        // next save replace it.
                        val data = if (ok) guestSecrets.data(container) else null
                        val open = ok && (data != null || !guestSecrets.has(container))
                        linkOf(container)?.send(secrets.unlockedLine(id, open, data))
                    }
                    Unit
                }
                val shown = allows(container, Bridge.Passwords) &&
                    verify.begin(id, android.os.SystemClock.elapsedRealtime(), answer) &&
                    (runCatching { overImmersive(); startActivity(verify.intent(this, id, container, secrets.subtitle(container))) }.isSuccess ||
                        run { verify.finish(id, false); true })
                if (!shown) answer(false)
            }
            // The ScreenCast portal: a Linux app asked to share the screen. Android's own question is the
            // answer; only the desktop that is running, connected to Android, may raise it.
            "screen-share" -> when (io.github.keplersj.selkie.screen.ScreenShare.parse(m.body)) {
                true -> if (allows(container, Bridge.ScreenShare) && container == screenOwner && screenIn != null &&
                    screen == null && !screenWanted) {
                    screenWanted = true
                    runCatching { overImmersive(); startActivity(io.github.keplersj.selkie.ScreenShareActivity.intent(this)) }
                        .onFailure { screenWanted = false }
                }
                false -> if (container == screenOwner) stopScreenShare()
                null -> {}
            }
            // The Wallpaper portal: a Linux app's "Set as wallpaper", for a container connected to Android.
            "print" -> io.github.keplersj.selkie.link.GuestPrint.parse(m.body)?.let { r -> printFor(container, env, r) }
            "set-wallpaper" -> if (allows(container, Bridge.DeviceControls))
                io.github.keplersj.selkie.link.GuestWallpaper.parse(m.body)?.let { r ->
                    scope.launch(Dispatchers.IO) {
                        io.github.keplersj.selkie.link.GuestWallpaper.apply(this@SessionService, env.guestRun, r)
                    }
                }
            "file-saved" -> if (allows(container, Bridge.Files)) scope.launch(Dispatchers.IO) { FilePicker.saved(contentResolver, m.body) }
            "usb-list", "usb-ask" -> if (allows(container, Bridge.Devices))
                io.github.keplersj.selkie.link.UsbRequests.handle(usbBridge, m) { line -> linkOf(container)?.send(line) }
            else -> if (allows(container, Bridge.Devices)) AdbRequests.handle(this, container, m) { line -> linkOf(container)?.send(line) }
        }
    }

    /** Shows Android's document picker for a desktop dialog; the answer goes back on [container]'s link. */
    private fun pickFile(container: String, env: EngineEnv, r: FilePicker.Request) {
        val answer = { line: String -> linkOf(container)?.send(line); Unit }
        if (!FilePicker.begin(env.guestRun, r, env.prootL2s, answer)) {
            answer(FilePicker.errorLine(r.id, "not a directory Selkie writes picks to"))
            return
        }
        scope.launch(Dispatchers.Main) {
            FilePickerActivity.start(this@SessionService, r.id)
            // Android may not let a background start through; the dialog shouldn't wait forever on that.
            delay(PICKER_START_TIMEOUT_MS)
            FilePicker.abandonUnshown(r.id, "Android didn't show the document picker")
        }
    }

    /** A Linux app asks a portal for the camera, the location or the wallpaper ([PortalAsks]). */
    private fun portalAccess(container: String, r: PortalAsks.Access) {
        val send = { line: String -> linkOf(container)?.send(line); Unit }
        val ask = { what: PortalAsks.What, allowed: (PortalAsks.Reply) -> Unit ->
            if (PortalAsks.isRefused(container, what)) send(r.answerLine(false))
            else portalAsk(container, r, send) { reply ->
                val yes = reply == PortalAsks.Reply.Allow || reply == PortalAsks.Reply.ThisTime
                if (yes) allowed(reply)
                send(r.answerLine(yes))
            }
        }
        when (r.what) {
            PortalAsks.What.Camera -> {
                val gate = cameraGate
                if (!allows(container, Bridge.Camera) || camera == null || cameraOwner != container) send(r.errorLine("no camera in $container"))
                else synchronized(gate) { applyCamera(gate, gate.onAsked { ok -> send(r.answerLine(ok)) }) }
            }
            PortalAsks.What.Location -> when {
                !allows(container, Bridge.StateFiles) -> send(r.errorLine(NOT_TRUSTED))
                AndroidState.Access.Location in stateAccessFor(container) -> send(r.answerLine(true))
                else -> ask(PortalAsks.What.Location) { reply ->
                    setStateAccess(AndroidState.Access.Location, true, container, thisTime = reply == PortalAsks.Reply.ThisTime)
                }
            }
            PortalAsks.What.Wallpaper -> 
                if (allows(container, Bridge.DeviceControls)) ask(PortalAsks.What.Wallpaper) {}
                else send(r.errorLine(NOT_CONNECTED))
            null -> send(r.errorLine("not something Selkie asks about"))
        }
    }

    /** Several Linux apps open the same link or file: the person picks one. On an error droidc takes the default. */
    private fun portalChooseApp(container: String, r: PortalAsks.ChooseApp) {
        val send = { line: String -> linkOf(container)?.send(line); Unit }
        if (trustLevel(container) == TrustLevel.Unsigned) send(r.errorLine(NOT_TRUSTED))
        else portalAsk(container, r, send) { reply -> send(r.answerLine((reply as? PortalAsks.Reply.App)?.id)) }
    }

    /** Puts [r] on a page of Selkie's own, unless one is up already or just was. */
    private fun portalAsk(container: String, r: PortalAsks.Request, send: (String) -> Unit, answer: (PortalAsks.Reply) -> Unit) {
        val image = _state.value.containers.firstOrNull { it.name == container }?.current?.imageRef
            ?.let { io.github.keplersj.selkie.ui.imageTitle(it) }
        val question = PortalAsks.Question(r, container, image, sealed = sealedName(container) != null)
        val token = PortalAsks.begin(question, SystemClock.elapsedRealtime(), answer)
            ?: return send(r.errorLine("Selkie is asking something else"))
        scope.launch(Dispatchers.Main) {
            runCatching { overImmersive(); startActivity(io.github.keplersj.selkie.PortalAskActivity.intent(this@SessionService, token)) }
                .onFailure { PortalAsks.finish(token, PortalAsks.Reply.Dismissed) }
            // Android may not let a page start from the background; the app shouldn't wait forever on that.
            delay(PICKER_START_TIMEOUT_MS)
            PortalAsks.abandonUnshown(token)
        }
    }

    /** The user tapped a guest notification: the activity opens the desktop, the app hears of it. */
    fun openedGuestNotification(scoped: String) {
        val (container, key) = GuestNotification.splitScopedKey(scoped) ?: return
        guestNotifier.cancel(scoped)
        linkOf(container)?.send(GuestNotification.actionLine(key, null, null))
    }

    /** A button or a dismissal on a guest notification, from its pending intent. */
    private fun onGuestNotificationIntent(intent: Intent) {
        val scoped = intent.getStringExtra(GuestNotifier.EXTRA_KEY) ?: return
        val (container, key) = GuestNotification.splitScopedKey(scoped) ?: return
        val l = linkOf(container)
        when (intent.action) {
            GuestNotifier.ACTION_SUMMARY_DISMISSED -> guestNotifier.dismissSummary(container, key)
            GuestNotifier.ACTION_BUTTON -> {
                val text = GuestNotifier.replyText(intent)
                l?.send(GuestNotification.actionLine(key, intent.getStringExtra(GuestNotifier.EXTRA_BUTTON), text))
                // Done with it here; the app updates or withdraws it in the guest as it sees fit.
                guestNotifier.cancel(scoped)
            }
            GuestNotifier.ACTION_DISMISSED -> {
                guestNotifier.cancel(scoped)
                l?.send(GuestNotification.closedLine(key))
            }
        }
    }

    private fun sendAppearance() {
        if (synchronized(services) { services.values.none { it.link != null } }) return
        sendToLinks(Bridge.Look, Appearance.read(this).toLine())
    }

    /**
     * Sends [line] to the link of every container that [bridge] is open for: Android's look and battery
     * are the same for all of them, but only trusted images are told.
     */
    /** Opens Android's print screen for a Linux app, or says why not: the app itself was only told that it's on its way. */
    private fun printFor(container: String, env: EngineEnv, r: io.github.keplersj.selkie.link.GuestPrint.Request) {
        val allowed = allows(container, Bridge.Printing)
        scope.launch {
            val file = if (allowed) withContext(Dispatchers.IO) {
                io.github.keplersj.selkie.link.GuestPrint.take(this@SessionService, env.guestRun, r)
            } else null
            val opened = file != null && runCatching {
                overImmersive()
                startActivity(io.github.keplersj.selkie.PrintActivity.intent(this@SessionService, file,
                    io.github.keplersj.selkie.link.GuestPrint.jobTitle(r, container)))
            }.isSuccess
            if (!opened) {
                file?.delete()
                android.widget.Toast.makeText(this@SessionService,
                    if (allowed) "Couldn't print from $container" else "$container isn't allowed to print through Android",
                    android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun sendToLinks(bridge: Bridge, line: String) {
        val links = synchronized(services) { services.values.filter { it.link != null && allows(it.container, bridge) }.mapNotNull { it.link } }
        links.forEach { it.send(line) }
    }

    /** Tells [container] what Android is doing now, as far as its level lets it know. */
    private fun sendCurrent(container: String) {
        val l = linkOf(container) ?: return
        if (allows(container, Bridge.Look)) l.send(Appearance.read(this).toLine())
        // Android locks and blanks the device; GNOME's own lock would be a second one.
        l.send("""{"kind":"screen-lock","by_android":true}""")
        if (allows(container, Bridge.Power)) {
            batteryWatcher?.current?.let { l.send(it) }
            powerSaveWatcher?.current?.let { l.send(it) }
        }
        storageLayouts[container]?.let { l.send(it.line) }
        if (allows(container, Bridge.DeviceState)) {
            lockStateWatcher?.current?.let { l.send(it) }
            doNotDisturbWatcher?.current?.let { l.send(it) }
        }
        if (allows(container, Bridge.Network)) networkWatcher?.current?.let { l.send(it) }
        if (allows(container, Bridge.Sensors)) sensorWatcher?.let { l.send(it.current) }
    }

    /** Night mode, font size and the wallpaper's accent arrive here; the desktop follows them. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        sendAppearance()
        // A fold opening or closing changes which session fits.
        val container = _state.value.container
        _state.update { it.copy(sessionPick = SessionChoice.read(prefs, container, formFactor())) }
    }

    private fun stopAudio() {
        resumeDesktop()
        audio?.stop()
        audio = null
        mic?.stop()
        mic = null
        cameraSending = false
        stopScreenShare()
        screenIn = null; screenOwner = null
        camera?.stop()
        camera = null
        cameraOwner = null
        media?.stop()
        media = null
        mediaBridge?.release()
        mediaBridge = null
    }

    private fun startMedia(b: io.github.keplersj.selkie.proot.ProotCommandBuilder, env: io.github.keplersj.selkie.engine.EngineEnv) {
        val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        lateinit var m: GuestMedia
        val bridge = MediaBridge(this, env.container, hostPath = { b.hostPath(it) }, send = { m.send(it) }, contentIntent = open,
            actionIntent = { verb ->
                PendingIntent.getService(this, 10 + io.github.keplersj.selkie.media.MediaMapping.VERBS.indexOf(verb),
                    Intent(this, SessionService::class.java).setAction(ACTION_MEDIA).putExtra(EXTRA_VERB, verb),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            })
        m = GuestMedia(b.media(), env.mediaLog) { bridge.update(it) }
        mediaBridge = bridge
        media = m.apply { start() }
    }

    /** The guest's media players as last reported, or null without a desktop; for tests and diagnostics. */
    fun mediaSnapshot(): GuestMediaSnapshot? = media?.latest

    /** The desktop's media session, while the desktop runs. */
    fun mediaSessionToken(): android.media.session.MediaSession.Token? = mediaBridge?.token

    // ---------------- per-container host services ----------------

    /**
     * Host processes a container's sessions share, started with its first terminal or desktop and stopped
     * once it has neither: the `droidc user-services` keeper (one session bus or `systemd --user` for all
     * of them, which no single session's proot can hold, since `--kill-on-exit` takes it along) and the
     * `droidc spawn-server` behind the guest's sudo/su/pkexec. Root-mode terminals use neither. [link]
     * restarts itself, so it doesn't count toward [alive].
     */
    private class ContainerServices(
        val container: String,
        val keeper: Process?, val spawner: RootAskHost?, val link: GuestLink?,
        /** Root mode: `su` and the file with the keeper's root process id, which ending [keeper] doesn't reach. */
        val rootKeeper: Pair<String, File>? = null) {
        val alive: Boolean get() = keeper?.isAlive != false && spawner?.process?.isAlive != false
        /** Which of them is gone, for the log. */
        fun ended(): String = listOfNotNull("keeper".takeIf { keeper?.isAlive == false },
            "root requests".takeIf { spawner?.process?.isAlive == false }).joinToString(" and ").ifEmpty { "none" }
    }
    /** By container; guarded by itself, since sessions start on IO threads. */
    private val services = HashMap<String, ContainerServices>()
    /** Containers with a terminal still being set up (main thread), which [stopIdleServices] leaves alone. */
    private val starting = HashMap<String, Int>()

    /** Starts [env]'s container services unless they run. Blocking: call on IO, before the session starts. */
    /** The shared storage each container's proots were launched with, for its `storage` line. */
    private val storageLayouts = java.util.concurrent.ConcurrentHashMap<String, StorageLayout>()

    /**
     * Android's shared storage for a container's next proot. While its services run, what they were
     * launched with, so every terminal, app and the desktop see the same folders; otherwise its settings
     * now, with the volumes Android has mounted. Root mode has none yet.
     */
    private fun storageFor(env: EngineEnv, spec: io.github.keplersj.selkie.engine.ShellSpec): StorageLayout {
        if (env.useRoot || !allows(env.container, Bridge.SharedFolders)) return StorageLayout.NONE
        val alive = synchronized(services) { services[env.container]?.alive == true }
        if (alive) storageLayouts[env.container]?.let { return it }
        val user = runCatching { SharedStorage.userName(File(spec.rootfs, "etc/passwd").readText(), env.uid) }.getOrNull()
            ?: "selkie"
        val layout = SharedStorage.layout(SharedStorage.read(prefs, env.container), StorageAccess.volumes(this), user,
            StorageAccess.granted(this))
        storageLayouts[env.container] = layout
        return layout
    }

    /** Saves a container's shared storage settings; they apply when its sessions next start. */
    fun setStorage(container: String, s: io.github.keplersj.selkie.storage.StorageSettings) = SharedStorage.write(prefs, container, s)

    fun storageSettings(container: String) = SharedStorage.read(prefs, container)

    /**
     * Whether [container]'s running image passed its signature check. Blocking. An image installed
     * with the check skipped, or whose state can't be read, is not trusted.
     */
    private fun imageCheck(container: String): ImageCheck? {
        val outcome = kotlinx.coroutines.runBlocking { client(container).status() } as? DroidcOutcome.Success ?: return null
        val current = runCatching { outcome.status() }.getOrNull()?.current ?: return null
        val trusted = AndroidState.shared(current.insecure, current.signature?.verified)
        return ImageCheck(trusted, if (!trusted) null else current.signature?.let { s ->
            s.policyMatch?.let(io.github.keplersj.selkie.trust.Publishers::publisher) ?: s.subject })
    }

    private data class ImageCheck(val trusted: Boolean, val signer: String?)

    /** What `/run/android` holds now, for the screen that shows it; the same whether a container runs or not. */
    fun androidStateSnapshot(): Map<String, String?> =
        (androidStateWatcher ?: AndroidStateWatcher(this, ::stateAccess, { emptyList() })).snapshot()

    /** What the person allowed containers to read that Android also granted; see [StateAccess]. */
    private fun stateAccess(): Set<AndroidState.Access> =
        StateAccess.union(prefs, sealedNames()).filter { StateAccess.granted(this, it) }.toSet()

    /** The containers sealed off in root mode, each asked on its own. */
    private fun sealedNames(): List<String> = trustMembers.filter { it.root }.map { it.name }

    /** [container] if it is sealed off and so has answers of its own, else null: the group's. */
    fun sealedName(container: String?): String? = container?.takeIf { it in sealedNames() }

    /** What [container] itself was given and Android granted. */
    private fun stateAccessFor(container: String): Set<AndroidState.Access> =
        StateAccess.chosen(prefs, sealedName(container)).filter { StateAccess.granted(this, it) }.toSet()

    /** Keeps from each container's files what only another container was given. */
    private fun applyStateAccess() {
        val all = StateAccess.union(prefs, sealedNames())
        val notified = notificationsContainer()
        io.github.keplersj.selkie.platform.NotificationRelay.wanted = notified != null
        for ((name, tree) in stateTrees) {
            tree.withheld = StateAccess.withheld(all, StateAccess.chosen(prefs, sealedName(name)))
            tree.omitted = if (name == notified) emptySet() else setOf(io.github.keplersj.selkie.link.AndroidNotifications.DIR)
        }
    }

    /**
     * The one container given Android's notifications, while it is sealed off, trusted and connected and
     * Android's "Notification access" is on for Selkie; null gives them to nobody.
     */
    fun notificationsContainer(): String? =
        io.github.keplersj.selkie.link.AndroidNotifications.chosen(prefs, trustMembers, trustChoices)
            ?.takeIf { io.github.keplersj.selkie.platform.NotificationRelay.granted(this) }

    /** The container the person named for them, whether or not Android's access is on yet. */
    fun notificationsChoice(): String? = io.github.keplersj.selkie.link.AndroidNotifications.chosen(prefs, trustMembers, trustChoices)

    /** Gives Android's notifications to [container], or with null to nobody. */
    fun setNotificationsContainer(container: String?) {
        io.github.keplersj.selkie.link.AndroidNotifications.choose(prefs, container)
        notificationAccessChanged()
    }

    /** The choice, or Android's "Notification access", changed. */
    fun notificationAccessChanged() {
        applyStateAccess()
        androidStateWatcher?.extraChanged()
    }

    private fun notificationFiles(): Map<String, String> =
        if (notificationsContainer() == null) emptyMap()
        else io.github.keplersj.selkie.link.AndroidNotifications.files(io.github.keplersj.selkie.platform.NotificationRelay.notes)

    /**
     * What the person turned on in Selkie, whether or not Android has granted it yet: for the group, or
     * for [container] when it is sealed off.
     */
    fun chosenStateAccess(container: String? = null): Set<AndroidState.Access> = StateAccess.chosen(prefs, sealedName(container))

    /** When the person last answered for [a], for the group or for a sealed-off [container]. */
    fun answeredAt(a: AndroidState.Access, container: String): Long? = StateAccess.answeredAt(prefs, a, sealedName(container))

    /**
     * Turns one on or off: for every container of the group, or for [container] alone when it is sealed
     * off. Android's own permission is asked for by the screen.
     */
    fun setStateAccess(a: AndroidState.Access, on: Boolean, container: String? = null, thisTime: Boolean = false) {
        StateAccess.choose(prefs, a, on, sealedName(container))
        if (on && thisTime) StateAccess.thisTime(prefs, a, sealedName(container)) else StateAccess.forGood(prefs, a, sealedName(container))
        applyStateAccess()
        androidStateWatcher?.accessChanged()
        stopMicIfRefused()
    }

    private fun startCamera(b: ProotCommandBuilder, env: EngineEnv) {
        cameraGate = io.github.keplersj.selkie.camera.CameraGate()
        cameraOwner = env.container
        val gate = cameraGate
        camera = io.github.keplersj.selkie.camera.GuestCamera(this,
            b.cameraIn(io.github.keplersj.selkie.camera.GuestCamera.WIDTH, io.github.keplersj.selkie.camera.GuestCamera.HEIGHT,
                io.github.keplersj.selkie.camera.GuestCamera.FPS), env.cameraLog) { wanted ->
            synchronized(gate) { applyCamera(gate, gate.onWanted(wanted)) }
        }.apply { start() }
    }

    /** A question is about to show: an immersive app would cover it, so the headset goes back to the panels first. */
    private fun overImmersive() { io.github.keplersj.selkie.platform.XrHost.current?.hide(true) }

    private fun applyCamera(gate: io.github.keplersj.selkie.camera.CameraGate, action: io.github.keplersj.selkie.camera.CameraGate.Action) {
        if (gate !== cameraGate) return
        when (action) {
            io.github.keplersj.selkie.camera.CameraGate.Action.Send ->
                if (checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED)
                {
                    camera?.send(true); cameraSending = camera != null
                    cameraOwner?.let { prefs.edit().putLong(KEY_CAMERA_USED + it, System.currentTimeMillis()).apply() }
                    updateForeground(force = true) }
            io.github.keplersj.selkie.camera.CameraGate.Action.Stop -> { camera?.send(false); cameraSending = false; updateForeground(force = true) }
            io.github.keplersj.selkie.camera.CameraGate.Action.Ask -> {
                val owner = cameraOwner ?: return
                val image = _state.value.containers.firstOrNull { it.name == owner }?.current?.imageRef
                    ?.let { io.github.keplersj.selkie.ui.imageTitle(it) }
                // From the background Android refuses the screen; the camera then stays off, as if nobody answered.
                runCatching { overImmersive(); startActivity(io.github.keplersj.selkie.CameraAskActivity.intent(this, owner, image, sealed = sealedName(owner) != null)) }
                    .onFailure { synchronized(gate) { gate.answer(io.github.keplersj.selkie.camera.CameraChoice.Deny); gate.forget() } }
                val question = gate.questions
                scope.launch { delay(PICKER_START_TIMEOUT_MS); synchronized(gate) { gate.abandonUnshown(question) } }
            }
            io.github.keplersj.selkie.camera.CameraGate.Action.Nothing -> {}
        }
    }

    /** The person said no to Android's screen-sharing question, or left it. */
    fun refuseScreenShare() { if (screen == null) screenWanted = false }

    /** The person said yes to Android's screen-sharing question: [resultCode] and [data] are its answer. */
    fun startScreenShare(resultCode: Int, data: Intent) {
        val make = screenIn
        val log = screenLog
        if (!screenWanted || screen != null || make == null || log == null) { screenWanted = false; return }
        // Android wants the service declared as sharing the screen before the capture is taken.
        screenDeclared = true
        updateForeground(force = true)
        if (Build.VERSION.SDK_INT >= 34 && declaredTypes and ForegroundUse.MEDIA_PROJECTION == 0) {
            screenWanted = false; screenDeclared = false; updateForeground(force = true); return
        }
        val projection = runCatching {
            getSystemService(android.media.projection.MediaProjectionManager::class.java).getMediaProjection(resultCode, data)
        }.getOrNull() ?: run { screenWanted = false; screenDeclared = false; updateForeground(force = true); return }
        val metrics = resources.displayMetrics
        val (w, h) = io.github.keplersj.selkie.screen.ScreenShare.size(metrics.widthPixels, metrics.heightPixels)
        val s = io.github.keplersj.selkie.screen.GuestScreen(make(w, h), log, projection, w, h, metrics.densityDpi) {
            scope.launch(Dispatchers.Main) { stopScreenShare() }
        }
        screen = s
        if (!s.start()) { screen = null; screenWanted = false; screenDeclared = false }
        updateForeground(force = true)
    }

    fun stopScreenShare() {
        val s = screen
        screen = null
        screenWanted = false
        screenDeclared = false
        s?.stop()
        if (s != null) updateForeground(force = true)
    }

    /** The page with the camera's question is up. */
    fun cameraAskShown() { val gate = cameraGate; synchronized(gate) { gate.onShown() } }

    /** The person's answer to the camera question. [remember] false: only close the question. */
    fun answerCamera(choice: io.github.keplersj.selkie.camera.CameraChoice, remember: Boolean = true) {
        val gate = cameraGate
        synchronized(gate) {
            val action = gate.answer(choice)
            if (!remember) gate.forget()
            applyCamera(gate, action)
        }
        // An app that asked ahead has this long to open the camera.
        if (choice == io.github.keplersj.selkie.camera.CameraChoice.Once)
            scope.launch { delay(CAMERA_AHEAD_MS); synchronized(gate) { gate.expireUnused() } }
    }

    /** Taking the microphone back takes effect at once; giving it waits for the next desktop. */
    private fun stopMicIfRefused() {
        if (AndroidState.Access.Microphone !in stateAccess() && mic != null) { mic?.stop(); mic = null; updateForeground(force = true) }
    }

    /** Android's answer to a permission changed: running containers see it now. */
    fun stateAccessChanged() { androidStateWatcher?.accessChanged(); stopMicIfRefused() }

    /** Whether [container] is shown Android's state. Blocking: call on IO. */
    fun androidStateShared(container: String): Boolean {
        refreshTrust(null)
        return allows(container, Bridge.StateFiles)
    }

    /** [imageCheck] by `container/deployment id`: an image's check doesn't change once it is deployed. */
    private val imageTrust = java.util.concurrent.ConcurrentHashMap<String, ImageCheck>()

    /** The engine's `seal-check`, by `container/deployment id`, and its features by the command that runs it. */
    private val sealChecks = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    private val engineFeatures = java.util.concurrent.ConcurrentHashMap<String, Set<String>>()

    /** The engine's features, read once for each command that runs it. Blocking the first time. */
    private fun featuresOf(env: EngineEnv): Set<String>? =
        engineFeatures[env.droidcCommand.joinToString(" ")]
            ?: kotlinx.coroutines.runBlocking { DroidcClient(env).versionInfo() }?.features
                ?.also { engineFeatures[env.droidcCommand.joinToString(" ")] = it }

    /**
     * How [env]'s container runs a whole session in root mode: null without root mode, and with an
     * engine that can only start one command in a container of its own (terminals only, as before).
     * Blocking: call on IO.
     */
    private fun rootLauncher(env: EngineEnv, id: String?): io.github.keplersj.selkie.proot.RootLauncher? {
        val su = env.su?.takeIf { env.useRoot } ?: return null
        if (io.github.keplersj.selkie.trust.Sealing.JOIN !in featuresOf(env).orEmpty()) return null
        return io.github.keplersj.selkie.proot.RootLauncher(su, File(env.rootSessions, "keeper.pid"), sealed(env, id))
    }

    /**
     * Whether [env]'s container, at deployment [id], runs sealed off from the others ([Sealing]).
     * Blocking the first time for each deployment: the engine is asked as root. Call on IO.
     */
    private fun sealed(env: EngineEnv, id: String?): Boolean {
        if (!env.useRoot) return false
        val client = DroidcClient(env)
        val features = featuresOf(env) ?: return false
        if (!io.github.keplersj.selkie.trust.Sealing.mayAsk(env.rootMode, env.su != null, features)) return false
        // A deployment Selkie can't name is asked about each time: the answer may be another's.
        val key = if (id.isNullOrEmpty()) null else "${env.container}/$id"
        key?.let { sealChecks[it] }?.let { return it }
        return kotlinx.coroutines.runBlocking { client.canSeal() }.also { if (key != null) sealChecks[key] = it }
    }

    // ---------------- what Android's backup carries ----------------

    private val memoPrefs by lazy { getSharedPreferences(ContainerMemo.FILE, MODE_PRIVATE) }

    /** Keeps the list Android's backup carries in step with what is installed; see [ContainerMemo]. */
    private fun rememberContainers(listed: List<io.github.keplersj.selkie.engine.ContainerInfo>) {
        refreshPulled()
        val versions = listed.mapNotNull { c -> c.current?.let { d -> d.imageRef?.let { Triple(c.name, it, d.id) } } }
        ImageNews.outdated(ImageNews.decodeInstalled(prefs.getString(ImageNews.KEY_INSTALLED, null)), versions, _state.value.news)
            .forEach { forgetNews(it) }
        prefs.edit().putString(ImageNews.KEY_INSTALLED, ImageNews.encodeInstalled(versions)).apply()
        UpdateCheckJob.schedule(this, prefs)
        UpdateCheckJob.retell(this, prefs, _state.value.news)
        val installed = listed.mapNotNull { c -> c.current?.imageRef?.let {
            ContainerMemo.Entry(c.name, it, io.github.keplersj.selkie.transfer.ContainerChoices.read(prefs, c.name)) } }
        io.github.keplersj.selkie.transfer.SettingsMemo.save(prefs, memoPrefs)
        val before = ContainerMemo.decode(memoPrefs.getString(ContainerMemo.KEY, null))
        val memo = ContainerMemo.remember(before, installed)
        if (memo != before) memoPrefs.edit().putString(ContainerMemo.KEY, ContainerMemo.encode(memo)).apply()
        // One that is being installed right now is on its way, not missing.
        val busy = (_state.value.operation as? Operation.Running)?.container
        _state.update { it.copy(missingContainers = ContainerMemo.missing(memo, listed.map { c -> c.name }).filter { m -> m.name != busy }) }
    }

    /** Drops [name] from that list: its container was removed, or the person doesn't want it back. */
    fun forgetRemembered(name: String) {
        val memo = ContainerMemo.forget(ContainerMemo.decode(memoPrefs.getString(ContainerMemo.KEY, null)), name)
        memoPrefs.edit().putString(ContainerMemo.KEY, ContainerMemo.encode(memo)).apply()
        _state.update { it.copy(missingContainers = it.missingContainers.filter { m -> m.name != name }) }
    }

    // ---------------- backups ----------------

    private var copyJob: Job? = null

    /** Keeps [r]'s files for the container made next; null forgets them. */
    fun restoreNext(r: io.github.keplersj.selkie.transfer.PendingRestore?) = _state.update { it.copy(restoreNext = r) }

    /** What comes back for a container that was just made: its sessions, and the files of a backup waiting for it. */
    private fun fillNew(container: String) {
        val waiting = _state.value.restoreNext
        val choices = waiting?.note?.choices
            ?: ContainerMemo.decode(memoPrefs.getString(ContainerMemo.KEY, null)).firstOrNull { it.name == container }?.choices
        choices?.let { io.github.keplersj.selkie.transfer.ContainerChoices.apply(prefs, container, it) }
        if (waiting == null) return
        restoreNext(null)
        restore(waiting.copy(note = waiting.note.copy(container = container)))
    }

    /** Puts a backup's files into its container, which has to be stopped. */
    fun restore(r: io.github.keplersj.selkie.transfer.PendingRestore) {
        // Another app's file is readable only while the screen it was shared to is open: the service takes a hold
        // of its own, so leaving that screen doesn't end the restore.
        runCatching {
            startForegroundService(Intent(this, SessionService::class.java).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .apply { clipData = android.content.ClipData.newRawUri("", r.uri) })
        }
        val total = runCatching { contentResolver.openAssetFileDescriptor(r.uri, "r")?.use { it.length } }.getOrNull()?.takeIf { it > 0 }
        copy("Restoring ${r.note.container}", total) { count ->
            contentResolver.openInputStream(r.uri)!!.use { raw ->
                val input = io.github.keplersj.selkie.transfer.CountingInput(raw, count).buffered()
                io.github.keplersj.selkie.ui.restoreResult(r.note.container,
                    io.github.keplersj.selkie.transfer.restoreBackup(this, newEnv(r.note.container).droidcRoot, r.note, input, r.system))
            }
        }
    }

    /**
     * Copies a backup's files in the foreground, so leaving Selkie doesn't end it. [work] reports the bytes
     * done, which also stops it once it is cancelled, and says what it came to. One at a time.
     */
    fun copy(text: String, total: Long?, work: suspend ((Long) -> Unit) -> String) {
        if (_state.value.copying != null) return
        _state.update { it.copy(copying = io.github.keplersj.selkie.transfer.Copying(text, 0, total), copied = null) }
        // Refused only from the background, where a running operation already keeps the service up.
        runCatching { startForegroundService(Intent(this, SessionService::class.java)) }
        updateForeground(force = true)
        copyJob = scope.launch {
            var shown = 0L
            val job = coroutineContext[Job]!!
            // Stopping goes through the count, so the file is closed and the screen told whatever happens.
            withContext(kotlinx.coroutines.NonCancellable) {
                val said = withContext(Dispatchers.IO) { runCatching {
                    work { n ->
                        if (!job.isActive) throw kotlinx.coroutines.CancellationException("stopped")
                        if (n - shown >= COPY_STEP) {
                            shown = n
                            _state.update { it.copy(copying = it.copying?.copy(done = n)) }
                            scope.launch { updateForeground() }
                        }
                    }
                }.getOrElse {
                    if (it is kotlinx.coroutines.CancellationException) "Stopped before it was done."
                    else "$text didn't finish: ${it.message ?: it.javaClass.simpleName}"
                } }
                _state.update { it.copy(copying = null, copied = said) }
                updateForeground(force = true)
                if (!MainActivity.onScreen) tellCopied(text, said)
            }
        }
    }

    fun cancelCopy() { copyJob?.cancel() }

    fun dismissCopied() = _state.update { it.copy(copied = null) }

    private fun tellCopied(title: String, said: String) {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(this, CHANNEL).setSmallIcon(io.github.keplersj.selkie.R.drawable.ic_tile)
            .setContentTitle(title).setContentText(said).setStyle(NotificationCompat.BigTextStyle().bigText(said))
            .setAutoCancel(true).setContentIntent(open).build()
        getSystemService(android.app.NotificationManager::class.java).notify(NotificationIds.COPIED, n)
    }

    // ---------------- trust ----------------

    /** The installed containers and whether each image passed its check; see [Trust]. */
    @Volatile private var trustMembers: List<Trust.Member> = emptyList()
    @Volatile private var trustChoices = Trust.Choices()

    private fun readChoices(): Trust.Choices {
        val (off, rootOff) = Trust.decodeOff(prefs.getStringSet(Trust.KEY_OFF, emptySet()).orEmpty())
        return Trust.Choices(prefs.getBoolean(Trust.KEY_GROUP, false),
            prefs.getStringSet(Trust.KEY_ROOT, emptySet()).orEmpty().toSet(), off, rootOff)
    }

    private fun saveChoices(c: Trust.Choices) {
        prefs.edit().putBoolean(Trust.KEY_GROUP, c.group).putStringSet(Trust.KEY_ROOT, c.root)
            .putStringSet(Trust.KEY_OFF, Trust.encodeOff(c)).apply()
    }

    /** [container]'s level, from what was last read. A container not read yet gets nothing. */
    fun trustLevel(container: String): TrustLevel = Trust.level(container, trustMembers, trustChoices)

    /** Whether [bridge] is open for [container] now. */
    fun allows(container: String, bridge: Bridge): Boolean =
        Trust.allows(container, bridge, trustMembers, trustChoices)

    /**
     * Reads every container's image trust again and applies what changed. Blocking: call on IO. [listed]
     * is droidc's list, or null to read it.
     */
    private fun refreshTrust(listed: List<io.github.keplersj.selkie.engine.ContainerInfo>?) {
        val all = listed ?: (kotlinx.coroutines.runBlocking { client(_state.value.container).listContainers() } as? DroidcOutcome.Success)
            ?.let { runCatching { it.containers() }.getOrNull() } ?: return
        val members = all.filter { it.current != null }.map { c ->
            val id = c.current?.id
            val check = if (id.isNullOrEmpty()) imageCheck(c.name)
                else imageTrust["${c.name}/$id"] ?: imageCheck(c.name)?.also { imageTrust["${c.name}/$id"] = it }
            // A root-mode container stands alone only where droidc can seal it; started the old way its
            // programs are real root on the device and reach every other container, so it counts in
            // the group like any other, and an unsigned one lowers everybody.
            Trust.Member(c.name, check?.trusted, root = sealed(newEnv(c.name), id), signer = check?.signer)
        }
        val held = Trust.reconcile(members, readChoices(), Trust.decodeSigners(prefs.getStringSet(Trust.KEY_SIGNERS, emptySet()).orEmpty()))
        prefs.edit().putStringSet(Trust.KEY_SIGNERS, Trust.encodeSigners(held.signers)).apply()
        val choices = Trust.prune(held.choices, members)
        if (choices != readChoices()) saveChoices(choices)
        if (held.changes.isNotEmpty()) {
            // The answers were about the publisher that was there: each is asked again.
            for (sealed in held.changes.map { c -> c.container.takeIf { c.sealed } }.distinct()) StateAccess.forget(prefs, sealed)
            androidStateWatcher?.accessChanged()
            stopMicIfRefused()
            val names = held.changes.map { it.container }.toSet()
            saveSignerChanges(Trust.decodeChanges(prefs.getStringSet(Trust.KEY_CHANGES, emptySet()).orEmpty())
                .filter { it.container !in names } + held.changes)
        }
        val told = Trust.decodeChanges(prefs.getStringSet(Trust.KEY_CHANGES, emptySet()).orEmpty())
        _state.update { it.copy(signerChanges = told.filter { c -> members.any { m -> m.name == c.container } }) }
        applyTrust(members, choices)
        // The list of containers may have changed with it.
        io.github.keplersj.selkie.platform.ContainerWidget.refresh(this)
        io.github.keplersj.selkie.files.ContainerDocuments.refresh(this)
    }

    /**
     * Sets which state files each running container may write: none unless it is connected, and
     * brightness only with Android's "Modify system settings". Call after either changes.
     */
    fun updateStateWrites() {
        if (stateTrees.isEmpty()) return
        val canWrite = android.provider.Settings.System.canWrite(this)
        val canDnd = getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted
        for ((name, tree) in stateTrees) tree.writable = AndroidState.writable(allows(name, Bridge.DeviceControls), canWrite, canDnd)
        androidStateWatcher?.let { it.refreshNow(); it.watchWrites() }
    }

    private fun saveSignerChanges(l: List<Trust.SignerChange>) =
        prefs.edit().putStringSet(Trust.KEY_CHANGES, Trust.encodeChanges(l)).apply()

    /** The person has read that an image's publisher changed. */
    fun dismissSignerChange(container: String) {
        val left = _state.value.signerChanges.filter { it.container != container }
        saveSignerChanges(left)
        _state.update { it.copy(signerChanges = left) }
    }

    /** Whether [container] gets the portal overlay ([GuestFiles.preparePortalWithoutDesktop]). Off unless turned on. */
    fun portalWithoutDesktop(container: String): Boolean = prefs.getBoolean(KEY_PORTAL_OVERLAY + container, false)

    /** Takes effect the next time [container] starts: the overlay is bound when its services start. */
    fun setPortalWithoutDesktop(container: String, on: Boolean) {
        prefs.edit().apply { if (on) putBoolean(KEY_PORTAL_OVERLAY + container, true) else remove(KEY_PORTAL_OVERLAY + container) }.apply()
    }

    private fun portalOverlay(env: EngineEnv, spec: io.github.keplersj.selkie.engine.ShellSpec): Map<String, java.io.File> =
        if (portalWithoutDesktop(env.container)) GuestFiles.preparePortalWithoutDesktop(env, spec) else emptyMap()

    /** Turns one part of being connected on or off, for the group or for a sealed-off [container]. */
    fun setBridge(container: String, bridge: Bridge, on: Boolean) {
        val member = trustMembers.firstOrNull { it.name == container } ?: return
        val next = trustChoices.withBridge(member, bridge, on)
        saveChoices(next)
        scope.launch(Dispatchers.IO) { applyTrust(trustMembers, next) }
    }

    /** Turns "Connect Selkie to Android" on or off: for the group, or for [container] alone in root mode. */
    fun setConnected(container: String, on: Boolean) {
        val member = trustMembers.firstOrNull { it.name == container } ?: return
        val next = trustChoices.with(member, on)
        saveChoices(next)
        scope.launch(Dispatchers.IO) { applyTrust(trustMembers, next) }
    }

    /**
     * Makes [members] and [choices] what the bridges go by. A container whose level rose is told what
     * Android is doing; one whose level fell loses what it had showing on Android. Sound, media controls
     * and shared folders are set when a desktop or terminal starts, so those follow at its next start.
     */
    @Synchronized
    private fun applyTrust(members: List<Trust.Member>, choices: Trust.Choices) {
        val before = trustMembers.associate { m -> m.name to Bridge.entries.filter { allows(m.name, it) }.toSet() }
        val levels = trustMembers.associate { it.name to trustLevel(it.name) }
        trustMembers = members
        trustChoices = choices
        _state.update { it.copy(trustMembers = members, trustChoices = choices, trustLoaded = true) }
        for ((name, tree) in stateTrees) tree.share = allows(name, Bridge.StateFiles)
        applyStateAccess()
        updateStateWrites()
        for (m in members) {
            val now = Bridge.entries.filter { allows(m.name, it) }.toSet()
            if (before[m.name] == now) continue
            if (Bridge.Notifications !in now) guestNotifier.cancelContainer(m.name)
            if (Bridge.HomeScreen !in now) AppShortcuts.removeContainer(this, m.name)
            if (Bridge.KeepAwake !in now && _state.value.desktopContainer == m.name) _keepAwake.value = null
            if (levels[m.name]?.let { trustLevel(m.name) > it } == true) sendCurrent(m.name)
        }
        usbBridge?.allowed = members.any { allows(it.name, Bridge.Devices) }
    }

    private fun ensureServices(env: EngineEnv, prepare: () -> ProotCommandBuilder): ProotCommandBuilder {
        // Off the lock: what this container ran last may still be ending, on the bus and in the /run that
        // new services would take over. An app opened right then would talk to a dying bus.
        awaitEnding(env.container)
        synchronized(services) {
            if (services[env.container]?.alive == true) return prepare()
        }
        val apps = kotlinx.coroutines.runBlocking { client(env.container).apps() }
        (apps as? DroidcOutcome.Success)?.let { result ->
            runCatching { result.apps() }.getOrNull()?.let {
                guestNotifier.setApps(env.container, it.apps, it.hidden.map { app -> app.id })
                AppShortcuts.removeUnavailable(this@SessionService, env.container, it.apps)
            }
        }
        // Before anything of this container starts: its level decides what it is started with.
        refreshTrust(null)
        val trusted = allows(env.container, Bridge.StateFiles)
        synchronized(services) {
            val cur = services[env.container]
            if (cur != null && cur.alive) return prepare()
            // One of them died (an image without a bus, say): start it again, so the next session has it. A
            // spawner that still runs stays: a new one would have to stop the root commands it started (#236).
            val spawner = cur?.spawner?.takeIf { it.process.isAlive }
            if (cur != null) android.util.Log.i(TAG, "${env.container}: services ended on their own (${cur.ended()}); starting them again, asked by ${asker()}")
            cur?.let { stopServices(it, wait = true, keepSpawner = spawner != null) }
            // What a root-mode container left in Selkie's /run and /tmp is root's: only root removes it.
            val rootKeeper = File(env.rootSessions, "keeper.pid").takeIf { env.useRoot }
            if (rootKeeper != null) env.su?.let { su ->
                runCatching { ProcessBuilder(RootShell.killFromFile(su, rootKeeper)).start().waitFor() }
                runCatching { ProcessBuilder(RootShell.clear(su, listOf(env.guestRun, env.guestTmp))).start().waitFor() }
            }
            // Before the spawner starts, so its log in the guest's /run is created after the clear.
            GuestRuntime.clearForBoot(env, servicesRunning = cur != null)
            ContainerLogs.begin(listOf(env.userServicesLog, env.hostLinkLog, env.audioLog, env.mediaLog))
            val b = prepare()
            // After the clear, which empties the guest's /run. An image nobody vouched for gets an empty
            // directory: what the phone is doing is for images the user chose to trust.
            stateTrees.put(env.container, AndroidStateTree(File(env.guestRun, AndroidState.DIR), share = trusted).apply {
                writable = AndroidState.writable(allows(env.container, Bridge.DeviceControls),
                    android.provider.Settings.System.canWrite(this@SessionService),
                    getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted)
            })?.remove()
            applyStateAccess()
            // Root mode's /run is this same directory, bound into the container: the manager there
            // writes the file as root, readable by all (droidc writes it so whatever the umask).
            timerAlarms.watch(env.container, File(env.guestRuntimeDir, "droidc"))
            services[env.container] = ContainerServices(
                container = env.container,
                keeper = startService(b.userServices(), env.userServicesLog),
                spawner = spawner ?: if (b.hasShims) startSpawner(env, b) else null,
                link = startLink(b, env),
                rootKeeper = rootKeeper?.let { f -> env.su?.let { it to f } },
            )
            return b
        }
    }

    /**
     * The container's spawn-server in ask mode: each root request shows on [RootRequestScreen] and in a
     * notification until it is answered, the guest gives up or the spawner stops.
     */
    private fun startSpawner(env: EngineEnv, b: ProotCommandBuilder): RootAskHost? {
        val container = env.container
        var host: RootAskHost? = null
        val stale = StaleSpawners(self = android.os.Process.myPid())
        val boot = bootCount()
        return try {
            val log = freshLog(env.spawnerLog)
            // Whatever still holds the socket (an earlier spawner's commands, or a spawner from an old app
            // process) would keep this one from binding and leave sudo and bwrap waiting on nothing (#236).
            val freed = stale.clear(env.spawnerSocket, env.spawnerListener, boot,
                kill = { android.os.Process.killProcess(it) }, bound = { abstractBound(env.spawnerSocket) },
                sessionRunning = sessionRunning(container))
            if (freed.isNotEmpty()) {
                freed.forEach { android.util.Log.w(TAG, it) }
                log.appendText(freed.joinToString("\n", postfix = "\n"))
            }
            RootAskHost.start(b.spawnServer(), log, container, b.rootfs,
                onEvent = { e ->
                    when (e) {
                        is SpawnerEvent.Asked -> _state.update { st ->
                            st.copy(rootRequests = st.rootRequests.filterNot { it.container == container && it.id == e.request.id } + e.request)
                        }
                        is SpawnerEvent.Settled -> _state.update { st ->
                            st.copy(rootRequests = st.rootRequests.filterNot { it.container == container && it.id == e.id })
                        }
                    }
                    scope.launch { updateRootNotification() }
                    if (e is SpawnerEvent.Asked) scope.launch {
                        // Nobody came: the command isn't run, and the program that asked is told so.
                        delay(ROOT_WAIT_MS)
                        if (_state.value.rootRequests.any { it.container == container && it.id == e.request.id })
                            answerRootRequest(e.request, RootChoice.Deny)
                    }
                },
                onEnd = {
                    // Only the spawner that asked them can answer them; a newer one for the container asks its own.
                    val current = synchronized(services) { services[container]?.spawner }
                    if (current == null || current === host) {
                        _state.update { st -> st.copy(rootRequests = st.rootRequests.filterNot { it.container == container }) }
                        scope.launch { updateRootNotification() }
                    }
                },
            ).also {
                host = it
                Thread({ stale.note(env.spawnerSocket, env.spawnerListener, boot) }, "spawner-note-$container").start()
            }
        } catch (e: Exception) {
            // Terminals still work; sudo says it can't reach the spawner.
            android.util.Log.w(TAG, "cannot start the spawner", e)
            null
        }
    }

    /**
     * [f] emptied for a new run. It is in the guest's /run, so a symlink there is removed, not followed, and
     * so is a symlink in place of its directory.
     */
    private fun freshLog(f: File): File {
        val dir = f.parentFile!!.toPath()
        if (java.nio.file.Files.isSymbolicLink(dir)) java.nio.file.Files.delete(dir)
        java.nio.file.Files.createDirectories(dir)
        java.nio.file.Files.deleteIfExists(f.toPath())
        java.nio.file.Files.createFile(f.toPath())
        return f
    }

    /**
     * Whether something has the abstract socket [name] bound. A listener whose backlog is full leaves
     * connect() waiting, so that counts as bound after a second.
     */
    private fun abstractBound(name: String): Boolean {
        val socket = android.net.LocalSocket()
        val probe = java.util.concurrent.FutureTask<Boolean> {
            socket.connect(android.net.LocalSocketAddress(name, android.net.LocalSocketAddress.Namespace.ABSTRACT))
            true
        }
        Thread(probe, "spawner-probe").apply { isDaemon = true }.start()
        return try {
            probe.get(1, java.util.concurrent.TimeUnit.SECONDS)
        } catch (_: java.util.concurrent.ExecutionException) {
            false
        } catch (_: java.util.concurrent.TimeoutException) {
            true
        } finally {
            runCatching { socket.close() }
        }
    }

    /** Answers a root request on the spawner that asked it. Refusing also ends a remembered allow. */
    fun answerRootRequest(request: RootRequest, choice: RootChoice) {
        val host = synchronized(services) { services[request.container]?.spawner }
        _state.update { st -> st.copy(rootRequests = st.rootRequests.filterNot { it.container == request.container && it.id == request.id }) }
        updateRootNotification()
        if (host == null) return
        Thread { host.answer(request.id, choice) }.start()
    }

    private fun startService(inv: Invocation, log: File): Process? = try {
        val pb = ProcessBuilder(inv.argv).redirectErrorStream(true).redirectOutput(log)
        pb.environment().apply { clear(); putAll(inv.env) }
        pb.start().also { watchExit(inv.argv.getOrNull(inv.argv.indexOf("--") + 1)?.substringAfterLast('/') ?: "service", it) }
    } catch (e: Exception) {
        // Sessions still work: supervise starts its own keeper after the wait, and sudo says why it can't.
        android.util.Log.w(TAG, "cannot start ${inv.argv.getOrNull(inv.argv.indexOf("--") + 1)}", e)
        null
    }

    /**
     * Logs when [p], a helper the desktop depends on, ends and how (137 is SIGKILL). A session bus that
     * goes away makes GNOME and the rest of the session exit with status 1, so without this line the
     * desktop's own "exited with 1" can't say whether Android closed a helper first (#328).
     */
    private fun watchExit(name: String, p: Process) {
        Thread({
            val code = try { p.waitFor() } catch (_: InterruptedException) { return@Thread }
            if (!destroying) android.util.Log.i(TAG, "$name exited with $code (app ${if (onScreen()) "on screen" else "in the background"})")
        }, "selkie-watch-$name").apply { isDaemon = true; start() }
    }

    private fun takeServices(container: String): ContainerServices? = synchronized(services) { services.remove(container) }

    /** The containers with a running terminal, a desktop, an app beside it, or a terminal on its way. */
    private fun busyContainers(): Set<String> {
        val busy = terminals.values.filter { it.session.isRunning }.mapTo(HashSet()) { it.container }
        _state.value.desktopContainer?.let { busy += it }
        _state.value.besideApps.filter { it.state is DesktopState.Running || it.state is DesktopState.Starting }
            .forEach { busy += it.container }
        busy += starting.keys
        return busy
    }

    /**
     * Whether nothing of [container] is open, starting, or kept by its services. Asked off the main
     * thread too, where a list changing underneath counts as "not stopped".
     */
    private fun stopped(container: String): Boolean = runCatching {
        container !in busyContainers() && synchronized(services) { services[container] } == null
    }.getOrDefault(false)

    private val containerProcesses by lazy { ContainerProcesses(self = android.os.Process.myPid()) }
    private val sweeping = java.util.concurrent.atomic.AtomicBoolean()

    /**
     * Ends what still runs of the containers Selkie shows as stopped, once ending their keeper has had its
     * time. Only processes that were there when this was called, of a container still stopped afterwards.
     */
    private fun sweepStopped() {
        if (destroying || !sweeping.compareAndSet(false, true)) return
        Thread({
            try {
                val seen = containerProcesses.find().filterKeys(::stopped)
                if (seen.isEmpty()) return@Thread
                Thread.sleep(SWEEP_MS)
                for ((container, processes) in seen) {
                    if (destroying || !stopped(container)) continue
                    val left = containerProcesses.remaining(container, processes)
                    if (left.isEmpty()) continue
                    android.util.Log.w(TAG, "$container: ${left.size} process(es) outlived its stop; ending them")
                    left.forEach { runCatching { android.os.Process.killProcess(it.pid) } }
                }
            } catch (_: Exception) {
            } finally { sweeping.set(false) }
        }, "selkie-sweep").apply { isDaemon = true; start() }
    }

    /** Stops the services of containers with no running terminal, no desktop and no terminal on its way. */
    private fun stopIdleServices() {
        val busy = busyContainers()
        val idle = synchronized(services) { services.keys.filter { it !in busy }.map { services.remove(it)!! } }
        idle.forEach { stopServices(it, wait = false) }
        sweepStopped()
        // "Until everything stops" ends here.
        if (busy.isEmpty() && StateAccess.endThisTime(prefs)) { applyStateAccess(); androidStateWatcher?.accessChanged() }
        stopLinkWatchersIfIdle()
        activateEngineIfIdle()
    }

    private fun stopAllServices() {
        val all = synchronized(services) { services.values.toList().also { services.clear() } }
        all.forEach { stopServices(it, wait = false) }
        stopLinkWatchersIfIdle()
    }

    /** Stops following Android's look, battery, battery saver, lock, Do Not Disturb, network and sensors once no container's host-link runs. */
    private fun stopLinkWatchersIfIdle() {
        if (synchronized(services) { services.isEmpty() })
            scope.launch(Dispatchers.Main) {
                appearanceWatcher?.stop(); appearanceWatcher = null
                androidStateWatcher?.stop(); androidStateWatcher = null
                batteryWatcher?.stop(); batteryWatcher = null
                powerSaveWatcher?.stop(); powerSaveWatcher = null
                memoryWatcher?.stop(); memoryWatcher = null
                io.github.keplersj.selkie.link.GuestPrint.clear(this@SessionService)
                lockStateWatcher?.stop(); lockStateWatcher = null
                doNotDisturbWatcher?.stop(); doNotDisturbWatcher = null
                networkWatcher?.stop(); networkWatcher = null
                sensorWatcher?.stop(); sensorWatcher = null
            }
    }

    /**
     * Ends both processes; proot's `--kill-on-exit` takes the keeper's bus and user manager with it. With
     * [keepSpawner], the spawner goes on running, for the services that replace these.
     */
    /** Threads ending what a container ran, each done within seconds. */
    private val ending = java.util.concurrent.ConcurrentHashMap<Thread, String>()

    private fun endLater(container: String, end: () -> Unit) {
        val t = object : Thread("selkie-end-$container") {
            override fun run() { try { end() } finally { ending.remove(this) } }
        }
        // Listed before it runs, so it can't finish before it is.
        ending[t] = container
        t.start()
    }

    private fun awaitEnding(container: String) {
        val until = SystemClock.elapsedRealtime() + ENDING_MS
        for (t in ending.filterValues { it == container }.keys)
            t.join((until - SystemClock.elapsedRealtime()).coerceAtLeast(1))
    }

    private fun stopServices(s: ContainerServices, wait: Boolean, keepSpawner: Boolean = false) {
        s.link?.stop()
        PortalAsks.forget(s.container)
        if (synchronized(services) { services[s.container] } == null) timerAlarms.unwatch(s.container)
        // The services that replace these have put their own tree in place by now.
        if (!keepSpawner && synchronized(services) { services[s.container] } == null) stateTrees.remove(s.container)?.remove()
        guestNotifier.cancelContainer(s.container)
        scope.launch(Dispatchers.Main) { sensorWatcher?.want(s.container, SensorsWanted()) }
        val procs = listOfNotNull(s.keeper, s.spawner?.process?.takeUnless { keepSpawner })
        // The keeper's `enter` is the container: ending it ends every command that joined it.
        s.rootKeeper?.let { (su, f) ->
            val kill = { runCatching { ProcessBuilder(RootShell.killFromFile(su, f)).start().waitFor() }; Unit }
            if (wait) kill() else endLater(s.container, kill)
        }
        procs.forEach { it.destroy() }
        val reap = { procs.forEach { if (!it.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) it.endNow() } }
        if (wait) reap() else endLater(s.container, reap)
    }

    /** The first callers outside this class's own plumbing, for the log. */
    private fun asker(): String = Throwable().stackTrace.drop(2).take(3)
        .joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }

    fun dismissDesktopError() {
        if (_state.value.desktop.let { it is DesktopState.Failed || it is DesktopState.Ended }) {
            pendingApp = null
            pendingInside = null
            _state.update { it.copy(desktop = DesktopState.Stopped, desktopApp = null) }
        }
    }

    private fun stopCompositor() {
        compositor?.stop()
        compositor = null
        closeGamepads()
    }

    // ---------------- game controllers (root mode) ----------------

    private val padWork = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "gamepads").apply { isDaemon = true } }
    // Touched on padWork only.
    private val padLines = Gamepads.Lines()
    private var padProcess: Process? = null
    private var padOut: java.io.Writer? = null
    private var padContainer: String? = null
    /** The headset for the containers' OpenXR apps, while the engine has the runtime for them. */
    private var xrHost: io.github.keplersj.selkie.platform.XrHost? = null
    /** The container whose controllers couldn't be passed on, so each input doesn't ask again. */
    @Volatile private var padRefused: String? = null

    private val padGone = object : android.hardware.input.InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) {}
        override fun onInputDeviceChanged(deviceId: Int) {}
        override fun onInputDeviceRemoved(deviceId: Int) { padWork.execute { padLines.remove(deviceId)?.let { padWrite(listOf(it)) } } }
    }

    /**
     * The root-mode container a controller's input goes to now: the one on screen, if it is one.
     * Without root it is [GamepadBridge]'s.
     */
    private fun padTarget(): String? =
        _state.value.desktopContainer?.takeIf { _state.value.rootMode && it != padRefused && guestVisibility.isShown(it) }

    /**
     * Starts passing controllers to [container] with `droidc gamepad`, as root. On padWork.
     */
    private fun padStart(container: String): Boolean {
        val env = newEnv(container)
        val su = env.su ?: return false
        if (Gamepads.FEATURE !in featuresOf(env).orEmpty()) return false
        // The device's node goes into the container its keeper made.
        if (synchronized(services) { services[container] } == null) return false
        val args = io.github.keplersj.selkie.engine.DroidcArgs.global(env, json = false) +
            listOf("gamepad", "--join", File(env.rootSessions, "keeper.pid").path)
        val engineEnv = linkedMapOf("HOME" to env.filesDir.path, "TMPDIR" to env.cacheDir.path, "PATH" to "/system/bin")
            .apply { putAll(env.droidcLaunchEnv) }
        val p = runCatching {
            ProcessBuilder(io.github.keplersj.selkie.engine.RootShell.su(su, args, engineEnv)).apply {
                environment().clear()
                environment().putAll(io.github.keplersj.selkie.engine.RootShell.suEnv(env.filesDir))
            }.start()
        }.getOrNull() ?: return false
        padProcess = p
        padOut = p.outputStream.bufferedWriter()
        padContainer = container
        kotlin.concurrent.thread(isDaemon = true, name = "gamepads-log") {
            runCatching { p.errorStream.bufferedReader().forEachLine { android.util.Log.w(TAG, "gamepad: $it") } }
        }
        kotlin.concurrent.thread(isDaemon = true, name = "gamepads-replies") {
            runCatching { p.inputStream.bufferedReader().forEachLine { line -> Gamepads.reply(line)?.let(::padReply) } }
            // It ended (no root, no uinput, the container stopped): don't start it for every input.
            padWork.execute { if (padProcess === p) { padRefused = container; padClose() } }
        }
        runCatching { getSystemService(android.hardware.input.InputManager::class.java)?.registerInputDeviceListener(padGone, android.os.Handler(android.os.Looper.getMainLooper())) }
        return true
    }

    private fun padWrite(lines: List<String>) {
        if (lines.isEmpty()) return
        val out = padOut ?: return
        runCatching { for (l in lines) { out.write(l); out.write("\n") }; out.flush() }.onFailure { padClose() }
    }

    /** Ends the engine's side: with its input closed it removes the devices it made. On padWork. */
    private fun padClose() {
        runCatching { getSystemService(android.hardware.input.InputManager::class.java)?.unregisterInputDeviceListener(padGone) }
        runCatching { padOut?.close() }
        padProcess?.let { p -> runCatching { p.destroy() } }
        padProcess = null; padOut = null; padContainer = null
        padLines.clear()
    }

    private fun closeGamepads() {
        padRefused = null
        padWork.execute { padClose() }
    }

    /** Rumble a game played, on the motors of the controller it was played on. */
    private fun padReply(reply: Reply) {
        val (id, rumble) = when (reply) {
            is Reply.Rumble -> reply.id to reply
            is Reply.Stop -> reply.id to null
            is Reply.Failed -> { android.util.Log.w(TAG, "gamepad ${reply.id}: ${reply.why}"); return }
            is Reply.Ready -> return
        }
        runCatching {
            val device = android.view.InputDevice.getDevice(id) ?: return
            @Suppress("DEPRECATION")
            val motor = if (android.os.Build.VERSION.SDK_INT >= 31) device.vibratorManager.defaultVibrator else device.vibrator
            val hard = rumble?.let { Gamepads.amplitude(it.strong, it.weak) }
            if (rumble == null || hard == null) motor.cancel()
            else motor.vibrate(android.os.VibrationEffect.createOneShot(Gamepads.duration(rumble.ms), hard))
        }
    }

    /** Passes [lines] for the controller [device] to [container]'s engine, starting it if need be. */
    private fun padSend(container: String, id: Int, vendor: Int, product: Int, name: String?, lines: (Gamepads.Lines) -> List<String>) {
        padWork.execute {
            if (padContainer != null && padContainer != container) padClose()
            if (padContainer == null && !padStart(container)) { padRefused = container; return@execute }
            padWrite(listOfNotNull(padLines.add(id, vendor, product, name)) + lines(padLines))
        }
    }

    /**
     * A key from a game controller while a root-mode container is on screen: true when it was passed
     * to that container as a controller's button, and so isn't also a key for the Linux screen.
     */
    fun gamepadKey(e: android.view.KeyEvent): Boolean {
        val pads = Gamepads
        if (e.source and android.view.InputDevice.SOURCE_GAMEPAD != android.view.InputDevice.SOURCE_GAMEPAD) return false
        val button = pads.button(e.keyCode)
        val hat = pads.hatKey(e.keyCode)
        if (button == null && hat == null) return false
        val container = padTarget() ?: return false
        val device = e.device ?: return false
        // The device root made for a controller, seen by Android as one more: never passed back.
        if (pads.ours(device.name) || e.repeatCount > 0) return true
        val down = e.action == android.view.KeyEvent.ACTION_DOWN
        padSend(container, e.deviceId, device.vendorId, device.productId, device.name) { l ->
            if (button != null) l.key(e.deviceId, button, down)
            else l.axes(e.deviceId, mapOf(hat!!.first to if (down) hat.second else 0))
        }
        return true
    }

    /** A controller's sticks, triggers and D-pad, as [gamepadKey]. */
    fun gamepadMotion(e: android.view.MotionEvent): Boolean {
        val pads = Gamepads
        if (e.source and android.view.InputDevice.SOURCE_JOYSTICK != android.view.InputDevice.SOURCE_JOYSTICK ||
            e.actionMasked != android.view.MotionEvent.ACTION_MOVE) return false
        val container = padTarget() ?: return false
        val device = e.device ?: return false
        if (pads.ours(device.name)) return true
        // Read now: Android takes the event back when this returns.
        val now = pads.axes { e.getAxisValue(it) }
        padSend(container, e.deviceId, device.vendorId, device.productId, device.name) { it.axes(e.deviceId, now) }
        return true
    }

    private fun logTail(env: EngineEnv, lines: Int = 40): String = try {
        env.desktopLog.readLines().takeLast(lines).joinToString("\n")
    } catch (_: Exception) { "" }

    /** [container]'s log files, for the screen that shows them. */
    fun logSources(container: String): List<ContainerLogs.Source> = ContainerLogs.sources(newEnv(container))

    /** Writes the session override (`droidc session set`) and refreshes. */
    fun configureSession(renderer: String, exec: String, services: String?, name: String?, formFactors: List<String>, onDone: (String?) -> Unit) {
        val env = newEnv()
        scope.launch {
            val error = withContext(Dispatchers.IO) {
                val outcome = DroidcClient(env).setSession(renderer, exec, services, name, formFactors)
                if (outcome is DroidcOutcome.Failure) outcome.error.message
                else try {
                    if (!env.useRoot) SessionDefaults.refresh(env)
                    null
                } catch (e: Exception) {
                    "Session saved, but could not update generated services: ${e.message ?: e.javaClass.simpleName}"
                }
            }
            onDone(error)
            refreshStatus()
        }
    }

    fun clearSessionOverride() {
        scope.launch { withContext(Dispatchers.IO) { client().clearSession() }; refreshStatus() }
    }

    /**
     * Whether [container] has a terminal or desktop running now (not the one being started). Assumes so if
     * the terminals can't be read from this thread, so nothing of the user's is stopped by mistake.
     */
    private fun sessionRunning(container: String): Boolean =
        (desktop?.isAlive == true && _state.value.desktopContainer == container) ||
            runCatching { terminals.values.toList() }.getOrNull()
                ?.any { it.container == container && it.session.isRunning } ?: true

    private fun desktopActive() = _state.value.desktop.let { it is DesktopState.Starting || it is DesktopState.Running }

    // ---------------- foreground + notification ----------------

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Selkie sessions",
            NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(ROOT_CHANNEL, "Root requests",
            NotificationManager.IMPORTANCE_HIGH).apply {
            description = "A container asks to run a command as root"
        })
    }

    /**
     * One notification for the oldest waiting root request. It can only refuse: allowing happens on
     * Selkie's own screen, which shows the whole command.
     */
    private fun updateRootNotification() {
        val nm = getSystemService(NotificationManager::class.java)
        val r = _state.value.rootRequests.firstOrNull()
        if (r == null) { nm.cancel(ROOT_NOTIF_ID); return }
        val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val deny = PendingIntent.getService(this, 3, Intent(this, SessionService::class.java)
            .setAction(ACTION_DENY_ROOT).putExtra(EXTRA_CONTAINER, r.container).putExtra(EXTRA_REQUEST, r.id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val more = _state.value.rootRequests.size - 1
        val n = NotificationCompat.Builder(this, ROOT_CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle(rootRequestTitle(r))
            .setContentText(r.commandLine + if (more > 0) " (and $more more)" else "")
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                "${r.commandLine}\nOpen Selkie to check it and allow it, or refuse it here."))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOngoing(true).setOnlyAlertOnce(false).setContentIntent(open)
            .addAction(0, "Don't run", deny)
            .build()
        nm.notify(ROOT_NOTIF_ID, n)
    }

    /**
     * Killing our `su` may not reach the root shell (with Magisk it is magiskd's child), so stop it by
     * the pid it wrote; droidc enter then tears the whole namespace down.
     */
    private fun stopRoot(id: String) {
        stopRootFile(rootPidFiles.remove(id))
    }

    /** Stops the root process that wrote its id to [f] (a root-mode desktop, app or terminal). */
    private fun stopRootFile(f: File?) {
        if (f == null) return
        val su = newEnv().su ?: return
        Thread { runCatching { ProcessBuilder(RootShell.killFromFile(su, f)).start().waitFor() } }.start()
    }

    /** The root process of a root-mode desktop or first app, which ending its `su` doesn't reach. */
    @Volatile private var desktopRootPid: File? = null

    /**
     * The commands of [env]'s container: proot's, or with [launcher] root mode's (`droidc enter`), which
     * has no shared storage yet and no identity to fake. Creates the host files they bind.
     */
    private fun builder(env: EngineEnv, spec: io.github.keplersj.selkie.engine.ShellSpec,
                        launcher: io.github.keplersj.selkie.proot.RootLauncher?): ProotCommandBuilder {
        val storage = storageFor(env, spec)
        if (launcher != null) {
            GuestFiles.prepare(env, spec, extraBinds = storage.binds)
            return ProotCommandBuilder(env, spec, overlays = GuestFiles.prepareSelinuxHiding(env) + portalOverlay(env, spec),
                guestEnv = GuestFiles.guestEnv(env, spec), root = launcher)
        }
        return withDirect(env, ProotCommandBuilder(env, spec, GuestFiles.prepare(env, spec, extraBinds = storage.binds),
            overlays = GuestFiles.prepareIdentity(env, spec) + GuestFiles.prepareSelinuxHiding(env) + portalOverlay(env, spec),
            guestEnv = GuestFiles.guestEnv(env, spec), storage = storage.binds, gpu = allows(env.container, Bridge.Gpu)))
    }

    /** Whether a container's deployment passed the direct launcher's check, by container and what the launcher is given. */
    private val directChecks = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    /** What became of the direct launcher the last time each container's commands were made ([ServiceState.directNote]). */
    private val directNotes = java.util.concurrent.ConcurrentHashMap<String, String>()

    /**
     * [b] with droidc's direct launcher for the container's terminals and root commands, where the
     * container is set to use it ([EngineEnv.directLauncher]), the engine has it and it passes its
     * check on this deployment ([DirectLauncher.selfTest]); [b] as it is, all proot, otherwise. The
     * check runs once for each deployment. Blocking: call on IO.
     */
    private fun withDirect(env: EngineEnv, b: ProotCommandBuilder): ProotCommandBuilder {
        if (!env.directLauncher) return b
        val container = env.container
        fun note(text: String) {
            if (directNotes.put(container, text) != text) noteTerminal(container, text)
            _state.update { if (it.container == container) it.copy(directNote = text) else it }
        }
        DirectLauncher.unavailable(env, featuresOf(env))?.let { note("$it. Using proot."); return b }
        val spec = (kotlinx.coroutines.runBlocking { DroidcClient(env).directShellSpec() } as? DroidcOutcome.Success)
            ?.let { runCatching { it.shellSpec() }.getOrNull() }?.takeIf { DirectLauncher.usable(it) }
        if (spec == null) { note("The engine could not prepare the direct launcher for this container. Using proot."); return b }
        val key = "$container/${spec.rootfs}/${spec.binds.hashCode()}"
        val ok = directChecks[key] ?: run {
            val (passed, output) = DirectLauncher.check(b.directSelfTest(spec))
            if (!passed) android.util.Log.w(TAG, "$container: the direct launcher failed its check: $output")
            passed.also { directChecks[key] = it }
        }
        if (!ok) { note("The direct launcher did not pass its check on this device. Using proot."); return b }
        note("Terminals and root commands use the direct launcher.")
        return b.withDirect(spec)
    }

    /**
     * Sets whether the selected container's terminals and root commands use the direct launcher.
     * Refused while that container runs: its root commands are served by one launcher at a time.
     */
    fun setDirectLauncher(on: Boolean) {
        val st = _state.value
        val container = st.container
        if (st.operation is Operation.Running || on == st.directLauncher) return
        if (terminals.values.any { it.container == container && it.session.isRunning } ||
            (desktopActive() && st.desktopContainer == container)) {
            _state.update { it.copy(directNote = "Close this container's terminals and desktop before changing this.") }
            return
        }
        setDirectLauncherEnabled(this, container, on)
        directNotes.remove(container)
        _state.update { if (it.container == container) it.copy(directLauncher = on, directNote = null) else it }
    }

    /**
     * Root mode: runs [guestCmd] in [container], which must be stopped, as a container of its own for
     * as long as the command takes, sealed off where the engine can, and gives its process to [use].
     * Fails where root mode can't run a command on this device.
     */
    suspend fun <T> rootOneOff(container: String, guestCmd: List<String>, use: (Process) -> T): T {
        val env = newEnv(container)
        val spec = (DroidcClient(env).shellSpec() as? DroidcOutcome.Success)?.shellSpec()
            ?: throw java.io.IOException("the engine couldn't describe $container")
        val launcher = rootLauncher(env, null)
            ?: throw java.io.IOException("root mode needs root and an engine that runs a container as root")
        val inv = builder(env, spec, launcher).command(guestCmd, keeper = true)
        val p = Runtime.getRuntime().exec(inv.argv.toTypedArray(), inv.envArray)
        try { return use(p) } finally {
            runCatching { p.destroy() }
            // The pid it left names no container any more: nothing may join it.
            runCatching { launcher.keeperPid.delete() }
        }
    }

    /**
     * Root mode: runs [guestCmd] in [container] and gives its process to [use]: joining the container
     * while its services run, and as a container of its own ([rootOneOff]) when they don't.
     */
    suspend fun <T> rootInContainer(container: String, guestCmd: List<String>, use: (Process) -> T): T {
        if (synchronized(services) { services[container] } == null) return rootOneOff(container, guestCmd, use)
        val env = newEnv(container)
        val spec = (DroidcClient(env).shellSpec() as? DroidcOutcome.Success)?.shellSpec()
            ?: throw java.io.IOException("the engine couldn't describe $container")
        val launcher = rootLauncher(env, null)
            ?: throw java.io.IOException("root mode needs root and an engine that runs a container as root")
        val inv = builder(env, spec, launcher).command(guestCmd)
        val p = Runtime.getRuntime().exec(inv.argv.toTypedArray(), inv.envArray)
        try { return use(p) } finally { runCatching { p.destroy() } }
    }

    /** Sets [ServiceState.rootSession] for the container on screen. Asks the engine once; off the main thread. */
    private fun refreshRootSession() {
        val container = _state.value.container
        scope.launch(Dispatchers.IO) {
            val env = newEnv(container)
            val full = env.useRoot && io.github.keplersj.selkie.trust.Sealing.JOIN in featuresOf(env).orEmpty()
            _state.update { if (it.container == container) it.copy(rootSession = full) else it }
        }
    }

    private fun stopEverything() {
        opJob?.cancel()
        copyJob?.cancel()
        stopDesktop()
        terminals.keys.toList().forEach { stopRoot(it) }
        terminals.values.forEach { it.session.finishIfRunning() }
        terminals.clear()
        publishSessions()
        stopCpuGroupMonitor()
        foreground = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        prefs.edit().remove(KEY_RUNNING).apply()
        stopSelf()
    }

    private var multicast: android.net.wifi.WifiManager.MulticastLock? = null

    /**
     * Lets answers sent to every device on the Wi-Fi network reach Linux programs, which is how they find
     * printers and servers by name: Android drops them otherwise. It costs battery, so only while
     * something runs and the person let containers reach the local network.
     */
    private fun syncMulticast() {
        val want = (runningSessions() > 0 || desktopActive()) && AndroidState.Access.LocalNetwork.let { a ->
            StateAccess.granted(this, a) && a in StateAccess.union(prefs, _state.value.trustMembers.filter { it.root }.map { it.name }) }
        if (want == (multicast != null)) return
        if (want) multicast = runCatching {
            applicationContext.getSystemService(android.net.wifi.WifiManager::class.java)?.createMulticastLock("selkie")
                ?.apply { setReferenceCounted(false); acquire() }
        }.getOrNull()
        else { runCatching { multicast?.release() }; multicast = null }
    }

    /** When Selkie next rings for a Linux timer that asked to wake the phone, or null. */
    val nextTimer: StateFlow<Long?> get() = timerAlarms.next

    private fun updateForeground(force: Boolean = false) {
        recordRunning()
        syncMulticast()
        val op = _state.value.operation
        if (op !is Operation.Running) operationNotifications?.update(op)
        val copying = _state.value.copying
        val active = op is Operation.Running || copying != null || runningSessions() > 0 || desktopActive()
        if (!active) {
            stopCpuGroupMonitor()
            if (foreground) { foreground = false; stopForeground(STOP_FOREGROUND_REMOVE) }
            if (_state.value.sessions.isEmpty() && op !is Operation.Running) {
                // Idle: keep service object alive only while bound; nothing else to do.
            }
            return
        }
        if (cpuGroupJob == null) {
            cpuGroupJob = scope.launch {
                while (isActive) {
                    val warning = withContext(Dispatchers.IO) {
                        cpuGroupWarning(runCatching { File("/proc/self/cpuset").readText() }.getOrNull())
                    }
                    if (warning != cpuWarning) {
                        cpuWarning = warning
                        updateForeground(force = true)
                    }
                    delay(CPU_GROUP_REFRESH_MS)
                }
            }
        }
        val now = System.currentTimeMillis()
        if (!force && now - lastNotify < 1000) return
        lastNotify = now
        if (op is Operation.Running) operationNotifications?.update(op)
        val n = buildNotification(op)
        val type = ForegroundUse.types(Build.VERSION.SDK_INT, micInUse(), cameraInUse(), screenDeclared)
        declaredTypes = type
        // Android refuses a capture type started from the background or without its permission:
        // then the service stays up as before, and capture stops when Selkie leaves the screen.
        try {
            ServiceCompat.startForeground(this, NOTIF_ID, n, type)
        } catch (e: Exception) {
            if (type == ForegroundUse.types(Build.VERSION.SDK_INT, false, false)) throw e
            android.util.Log.w(TAG, "capture not declared to Android: ${e.message}")
            declaredTypes = ForegroundUse.types(Build.VERSION.SDK_INT, false, false)
            ServiceCompat.startForeground(this, NOTIF_ID, n, ForegroundUse.types(Build.VERSION.SDK_INT, false, false))
        }
        foreground = true
    }

    private fun micInUse(): Boolean = mic != null &&
        checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED

    /** Where the camera stands for [container]: the answer that holds now, and when it was last on. */
    fun cameraStanding(container: String): io.github.keplersj.selkie.camera.CameraStanding = io.github.keplersj.selkie.camera.CameraStanding(
        cameraGate?.choice?.takeIf { cameraOwner == container }, cameraOwner == container && cameraInUse(),
        prefs.getLong(KEY_CAMERA_USED + container, 0).takeIf { it > 0 })

    /** What Selkie takes on this device: every container, and the downloads and links they share. */
    suspend fun storageUsed(): Long? = withContext(Dispatchers.IO) {
        val env = newEnv()
        runCatching { io.github.keplersj.selkie.storage.StorageUsage.measure(env.droidcRoot, env.prootL2s) }.getOrNull()
            ?.let { u -> u.containers.sumOf { it.total } + u.downloads + u.linked }
    }

    private fun cameraInUse(): Boolean = cameraSending &&
        checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun buildNotification(op: Operation): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 1,
            Intent(this, SessionService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val b = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(io.github.keplersj.selkie.R.drawable.ic_tile)
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open)
            .addAction(0, "Back to Selkie", open)
            .addAction(0, "Stop", stop)
        val text = if (op is Operation.Running && (Build.VERSION.SDK_INT < 36 ||
                op.kind !in LIVE_KINDS)) {
            b.setContentTitle(io.github.keplersj.selkie.ui.runningTitle(op.kind, op.container, op.creating))
            val total = op.total
            if (total != null && total > 0) b.setProgress(100, (op.current * 100 / total).toInt().coerceIn(0, 100), false)
            else b.setProgress(0, 0, true)
            op.message ?: op.phase
        } else if (_state.value.copying != null) {
            val c = _state.value.copying!!
            b.setContentTitle(c.text)
            b.setProgress(100, c.percent ?: 0, c.percent == null)
            // A backup is a Live Update too, where the person lets Selkie show them.
            if (Build.VERSION.SDK_INT >= 36) {
                b.addExtras(android.os.Bundle().apply {
                    putBoolean("android.requestPromotedOngoing", true)
                    c.percent?.let { putString("android.shortCriticalText", "$it%") }
                })
                // As in OperationNotifications: Android 16.0 wants a colorized one.
                if (Build.VERSION.SDK_INT_FULL < 3600001) b.setColorized(true)
            }
            io.github.keplersj.selkie.ui.copyingText(c)
        } else {
            val n = runningSessions()
            val st = _state.value
            b.setContentTitle(runningTitle(io.github.keplersj.selkie.ui.summaries(st).filter { it.running }.map { it.name }))
            val apps = if (desktopActive()) (if (st.desktopApp != null) 1 else 0) + st.besideApps.size else 0
            listOfNotNull(
                "Desktop running".takeIf { desktopActive() && st.desktopApp == null },
                "$apps app${if (apps == 1) "" else "s"}".takeIf { apps > 0 },
                "$n terminal${if (n == 1) "" else "s"} running".takeIf { n > 0 },
                ForegroundUse.text(micInUse(), cameraInUse(), screen != null, androidStateWatcher?.locating == true)
                    ?.let { use -> _state.value.desktopContainer?.let { "$use by $it" } ?: use },
            ).joinToString(" · ").ifEmpty { "Container operation running" }
        }
        val content = cpuGroupNotificationText(text, cpuWarning)
        b.setContentText(content)
        if (cpuWarning != null) b.setStyle(NotificationCompat.BigTextStyle().bigText(content))
        return b.build()
    }

    private fun stopCpuGroupMonitor() {
        cpuGroupJob?.cancel()
        cpuGroupJob = null
        cpuWarning = null
    }

    companion object {
        /** How long the document picker has to come up before its dialog is answered with an error. */
        private const val PICKER_START_TIMEOUT_MS = 15_000L
        /** What a Linux app's file dialog is told while its container isn't connected. */
        private const val NOT_TRUSTED = "Selkie keeps containers with an unsigned image away from Android."
        private const val CAMERA_AHEAD_MS = 60_000L
        private const val NOT_CONNECTED = "Selkie isn't connected to Android. Turn that on in Selkie's settings."
        private const val CPU_GROUP_REFRESH_MS = 5_000L
        /** Longer than the three seconds a process gets to end by itself. */
        private const val ENDING_MS = 5_000L
        /** How long ending a container's keeper gets (three seconds, then it is killed) before a sweep. */
        private const val SWEEP_MS = 4_000L
        /** The operations [OperationNotifications] shows as Live Updates. */
        private val LIVE_KINDS = setOf(OpKind.SWITCH, OpKind.UPGRADE, OpKind.ROLLBACK, OpKind.PULL)
        /** Bytes between two updates of a backup's progress. */
        private const val COPY_STEP = 8L * 1024 * 1024
        const val ACTION_STOP = "io.github.keplersj.selkie.STOP"
        const val ACTION_BOOT = "io.github.keplersj.selkie.BOOT"
        /** A Linux timer's alarm rang ([io.github.keplersj.selkie.platform.TimerAlarms]). */
        const val ACTION_TIMER = "io.github.keplersj.selkie.TIMER"
        const val ACTION_MEDIA = "io.github.keplersj.selkie.MEDIA"
        const val EXTRA_VERB = "verb"
        const val ACTION_DENY_ROOT = "io.github.keplersj.selkie.DENY_ROOT"
        const val EXTRA_CONTAINER = "container"
        const val EXTRA_REQUEST = "request"
        private const val ROOT_CHANNEL = "root"
        private const val ROOT_NOTIF_ID = NotificationIds.ROOT_PROMPT
        private const val UPTIME_REFRESH_MS = 1000L
        private const val TAG = "SelkieDesktop"
        private const val CHANNEL = "sessions"
        private const val NOTIF_ID = NotificationIds.SESSION
        internal const val PREFS = "selkie"
        internal const val KEY_CONTAINER = "container"
        private const val KEY_DESKTOP_OF = "desktop_of."
        private const val KEY_PORTAL_OVERLAY = "portal_overlay."
        private const val KEY_TV_APPS_OF = "tv_apps_of."
        /** What ran, as [encodeRunRecords] writes it; left behind when Android ends the process. */
        internal const val KEY_RUNNING = "running"
        /** When the camera was last on for a container, followed by its name. */
        private const val KEY_CAMERA_USED = "camera_used."
        /** When the last engine update check finished (wall clock, ms). */
        private const val KEY_ENGINE_CHECK = "engine_update_check"
        private const val ENGINE_CHECK_INTERVAL_MS = 24L * 60 * 60 * 1000
        private const val ENGINE_TAG = "SelkieEngine"
        /** [noticeRestart] ran in this process. */
        @Volatile private var restartChecked = false

        fun intent(context: Context) = Intent(context, SessionService::class.java)
    }
}
