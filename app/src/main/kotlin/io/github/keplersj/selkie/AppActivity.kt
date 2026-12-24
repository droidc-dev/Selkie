package io.github.keplersj.selkie

import androidx.compose.runtime.rememberCoroutineScope
import io.github.keplersj.selkie.engine.engineEnvFrom
import io.github.keplersj.selkie.engine.rootModeEnabled
import io.github.keplersj.selkie.files.HomeFiles
import io.github.keplersj.selkie.files.OpenWith
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import io.github.keplersj.selkie.trust.Bridge
import io.github.keplersj.selkie.trust.TrustLevel
import android.os.IBinder
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.keplersj.selkie.platform.AppShortcuts
import io.github.keplersj.selkie.engine.unavailableDescription
import io.github.keplersj.selkie.platform.GuestBranding
import io.github.keplersj.selkie.service.DesktopState
import io.github.keplersj.selkie.service.Operation
import io.github.keplersj.selkie.service.SessionService
import io.github.keplersj.selkie.ui.*

/**
 * One Linux app on its own, opened from a home screen shortcut (canvas: Phone-Launcher). Each app is
 * its own document, so it gets its own task in Recents beside Selkie. It shares Selkie's one
 * compositor: opening a second app while one is showing asks to close the first.
 */
class AppActivity : ComponentActivity() {
    private val serviceState = mutableStateOf<SessionService?>(null)
    private val targetState = mutableStateOf<AppShortcuts.Target?>(null)
    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            serviceState.value = (binder as SessionService.LocalBinder).service
        }
        override fun onServiceDisconnected(name: ComponentName?) { serviceState.value = null }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setTarget(intent)
        bindService(SessionService.intent(this), conn, Context.BIND_AUTO_CREATE)
        setContent {
            val fold by rememberFold(this)
            SelkieTheme {
                CompositionLocalProvider(LocalFold provides fold) {
                    Surface(Modifier.fillMaxSize()) {
                        val target = targetState.value
                        val service = serviceState.value
                        when {
                            target == null -> LaunchedEffect(Unit) { finishAndRemoveTask() }
                            service == null -> Starting(target.name, null)
                            else -> key(target) { AppRoot(service, target) }
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        setTarget(intent)
    }

    private fun setTarget(intent: Intent?) {
        val t = AppShortcuts.target(intent)
        targetState.value = t
        if (t != null) setTaskDescription(taskDescription(t))
    }

    internal companion object {
        /** A file for the app to open, as a path in the container: set only by [OpenWithActivity]. */
        const val EXTRA_FILE = "file"
        /** Several files for the app to open at once, the same way: set only by [ShareActivity]. */
        const val EXTRA_FILES = "files"
        /** The Android file the copy was made from, when Android let Selkie write to it. */
        const val EXTRA_SOURCE = "source"
        const val EXTRA_SOURCE_NAME = "source-name"
        /** The copy on disk, and what it held when it was made. */
        const val EXTRA_COPY = "copy"
        const val EXTRA_FINGERPRINT = "fingerprint"
        /** In the cache: root-mode copies read back to be offered to Android. */
        private const val ROOT_COPIES = "open-with-back"

        fun taskDescription(target: AppShortcuts.Target): ActivityManager.TaskDescription =
            GuestBranding(target.container).taskDescription(target.name)
    }

    override fun onDestroy() {
        runCatching { unbindService(conn) }
        super.onDestroy()
    }

    /**
     * Root mode: the copy the app was given, read back through the container into Selkie's cache, if
     * it no longer holds what it did. Null when it is unchanged or couldn't be read.
     */
    private suspend fun rootCopy(service: SessionService, container: String): java.io.File? {
        val path = intent?.getStringExtra(EXTRA_FILE)?.takeIf { it.startsWith("/home/") && ".." !in it.split('/') } ?: return null
        val before = intent?.getStringExtra(EXTRA_FINGERPRINT) ?: return null
        val dir = java.io.File(cacheDir, ROOT_COPIES)
        // What an earlier window left behind, had it been closed before it was answered.
        dir.listFiles()?.forEach { it.delete() }
        if (!dir.isDirectory && !dir.mkdirs()) return null
        val back = java.io.File(dir, java.util.UUID.randomUUID().toString())
        val read = runCatching {
            service.rootInContainer(container, OpenWith.readCommand(path)) { OpenWith.readBack(it, back) }
        }.getOrDefault(false)
        if (read && OpenWith.fingerprint(back).let { it != null && it != before }) return back
        back.delete()
        return null
    }

    /** Removes a copy [rootCopy] read back; any other file is left alone. */
    private fun dropRootCopy(copy: java.io.File) {
        if (copy.parentFile == java.io.File(cacheDir, ROOT_COPIES)) copy.delete()
    }

    private fun openLogs(container: String) {
        startActivity(Intent(this, MainActivity::class.java).setAction(MainActivity.ACTION_LOGS)
            .putExtra(MainActivity.EXTRA_CONTAINER, container).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun openSelkie() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    @Composable
    private fun AppRoot(service: SessionService, target: AppShortcuts.Target) {
        val state by service.state.collectAsState()
        var opened by remember { mutableStateOf(false) }
        var problem by remember { mutableStateOf<String?>(null) }
        /** Set when this app opens beside another that is already showing, in a compositor of its own. */
        var beside by remember { mutableStateOf<io.github.keplersj.selkie.engine.AppEntry?>(null) }
        var gone by remember { mutableStateOf(false) }
        /** This app was sent to the whole desktop, so this window shows that and stays while it runs. */
        var inside by remember { mutableStateOf(false) }
        var wasRunning by remember { mutableStateOf(false) }
        /** The copy the app changed, once the app has closed: asked about before this window goes. */
        var changed by remember { mutableStateOf<java.io.File?>(null) }
        var sendProblem by remember { mutableStateOf<String?>(null) }
        val scope = rememberCoroutineScope()
        val source = remember { intent?.getStringExtra(EXTRA_SOURCE)?.let(android.net.Uri::parse)?.takeIf { it.scheme == "content" } }
        val sourceName = remember { intent?.getStringExtra(EXTRA_SOURCE_NAME) ?: "the file" }

        LaunchedEffect(Unit) { service.selectContainer(target.container) }

        // Waits for the container's apps, then opens this one. Reads the service's state itself, since
        // the collected copy can lag the selectContainer call above by a frame.
        LaunchedEffect(state.container, state.statusLoaded, state.status, state.apps, state.appsError, state.operation,
            state.trustLoaded) {
            if (opened || beside != null || problem != null) return@LaunchedEffect
            val st = service.state.value
            if (st.container != target.container && st.operation is Operation.Running) {
                problem = "Selkie is busy with another container. Open Selkie to see it."; return@LaunchedEffect
            }
            if (!st.statusLoaded) return@LaunchedEffect
            if (st.containers.none { it.name == target.container }) {
                gone = true; problem = "${target.container} isn't on this device any more."; return@LaunchedEffect
            }
            if (st.container != target.container) return@LaunchedEffect
            st.statusError?.let { problem = it; return@LaunchedEffect }
            if (st.status?.current == null) {
                problem = "${target.container} has no image yet. Open Selkie to set it up."; return@LaunchedEffect
            }
            val list = service.readApps(target.container).getOrElse {
                problem = it.message ?: "Selkie couldn't read this container's apps."; return@LaunchedEffect
            }
            if (service.state.value.container != target.container) return@LaunchedEffect
            if (list.container.isNotEmpty() && list.container != target.container) {
                problem = "Selkie received the app list for another container."; return@LaunchedEffect
            }
            val app = AppShortcuts.resolve(list.apps, target.app)
            if (app == null) {
                gone = true; problem = "${target.name} isn't in ${target.container} any more."; return@LaunchedEffect
            }
            withContext(Dispatchers.IO) { runCatching { AppShortcuts.recentsIcon(this@AppActivity, target.container, app) }.getOrNull() }
                ?.let { setTaskDescription(GuestBranding(target.container).taskDescription(target.name, it)) }
            if (!app.available) {
                problem = app.unavailableDescription(); return@LaunchedEffect
            }
            // A home screen icon is Android's, so it works only while its container is connected to Android.
            if (!service.state.value.trustLoaded) return@LaunchedEffect
            if (!service.allows(target.container, Bridge.HomeScreen)) {
                problem = if (service.trustLevel(target.container) == TrustLevel.Unsigned)
                    "Home screen icons are off while an unsigned image is installed. Open Selkie to see which."
                else "Home screen icons need Selkie connected to Android. Open Selkie's settings to turn that on."
                return@LaunchedEffect
            }
            // "Open with": the app starts with the copy Selkie just put in the container.
            val file = intent?.getStringExtra(EXTRA_FILE)?.takeIf { it.startsWith("/home/") && ".." !in it.split('/') }
            val files = listOfNotNull(file) + intent?.getStringArrayExtra(EXTRA_FILES).orEmpty()
                .filter { it.startsWith("/home/") && ".." !in it.split('/') }
            val wanted = if (files.isNotEmpty()) app.copy(argv = app.argv + files) else app
            // Chosen in the app's sheet: the desktop opens, and the app is opened in it.
            if (files.isEmpty() && service.state.value.graphical?.configured == true &&
                io.github.keplersj.selkie.platform.InsideDesktop.chosen(this@AppActivity, target.container, app.id)) {
                val refused = service.openInside(app)
                if (refused != null) problem = refused else { inside = true; opened = true }
                return@LaunchedEffect
            }
            val message = service.prepareApp(wanted)
            // Another app of this container is showing: this one opens beside it, in its own window.
            if (message != null && io.github.keplersj.selkie.service.BesideApps.problem(service.state.value, wanted) == null) {
                beside = wanted
                AppShortcuts.opened(this@AppActivity, target.container, app)
            }
            else if (message != null) problem = message
            else {
                opened = true
                AppShortcuts.opened(this@AppActivity, target.container, app)
            }
        }

        // The app closing (or being closed from Selkie) ends this window, as closing a phone app does.
        val desktop = state.desktop
        // A failed one has let go of the container, but still shows why here.
        val mine = if (desktop is DesktopState.Failed) desktop.container == target.container && (inside || state.desktopApp?.id == target.app)
            else state.desktopContainer == target.container && (inside || state.desktopApp?.id == target.app)
        LaunchedEffect(opened, desktop, mine) {
            if (!opened || beside != null) return@LaunchedEffect
            if (desktop is DesktopState.Running && mine) wasRunning = true
            if (wasRunning && (desktop is DesktopState.Stopped || !mine)) {
                val copy = if (source == null) null else withContext(Dispatchers.IO) {
                    if (rootModeEnabled(this@AppActivity, target.container)) return@withContext rootCopy(service, target.container)
                    val root = engineEnvFrom(this@AppActivity, dns = emptyList()).droidcRoot
                    OpenWith.changedCopy(HomeFiles.homeDir(root, target.container), intent?.getStringExtra(EXTRA_COPY),
                        intent?.getStringExtra(EXTRA_FINGERPRINT))
                }
                if (copy == null) finishAndRemoveTask() else changed = copy
            }
        }

        changed?.let { copy ->
            BackHandler { finishAndRemoveTask() }
            SendBack(sourceName, target.container, sendProblem,
                onSave = {
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            runCatching {
                                contentResolver.openOutputStream(source!!, "wt")!!.use { OpenWith.sendBack(copy, it) }
                            }.isSuccess
                        }
                        if (ok) { dropRootCopy(copy); finishAndRemoveTask() }
                        else sendProblem = "Android didn't let Selkie write to $sourceName. The changed copy is still in ${target.container}'s Downloads."
                    }
                },
                onKeep = { dropRootCopy(copy); finishAndRemoveTask() })
            return
        }

        // On a flip phone's cover, as in Selkie's own window: it keeps running, not drawn there unless asked for.
        val conf = androidx.compose.ui.platform.LocalConfiguration.current
        val cover = io.github.keplersj.selkie.ui.Cover.isCover(conf.screenWidthDp, conf.screenHeightDp, isInMultiWindowMode)
        var coverShow by remember { mutableStateOf(false) }
        if (!cover && coverShow) coverShow = false
        when {
            cover && !coverShow && problem == null && (opened || beside != null) -> {
                BackHandler { moveTaskToBack(true) }
                io.github.keplersj.selkie.ui.CoverHidden(target.name, onShow = { coverShow = true }, onBack = { moveTaskToBack(true) })
            }
            problem != null -> {
                BackHandler { finishAndRemoveTask() }
                Problem(target, problem!!,
                    onTurnOff = if (gone) ({
                        AppShortcuts.disable(this, target, problem!!)
                        finishAndRemoveTask()
                    }) else null,
                    onOpenSelkie = { openSelkie(); finishAndRemoveTask() })
            }
            beside != null -> {
                BackHandler { moveTaskToBack(true) }
                io.github.keplersj.selkie.ui.BesideAppScreen(service, target.container, beside!!, onClosed = { finishAndRemoveTask() },
                    onLogs = ::openLogs, onInside = { inside = true; opened = true; beside = null })
            }
            !opened -> {
                BackHandler { finishAndRemoveTask() }
                Starting(target.name, target.container)
            }
            else -> DesktopScreen(service,
                onTerminal = { openSelkie() },
                onLogs = ::openLogs,
                onInside = { inside = true },
                onBack = { if (state.desktop is DesktopState.Stopped) finishAndRemoveTask() else moveTaskToBack(true) })
        }
    }
}

/** Asked when the app has closed and the copy it was given has changed (canvas: Phone-OpenWith). */
@Composable
internal fun SendBack(name: String, container: String, problem: String?, onSave: () -> Unit, onKeep: () -> Unit) {
    Box(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp), Alignment.Center) {
        SelkieCard(Modifier.widthIn(max = 480.dp).fillMaxWidth(), tone = CardTone.Low) {
            Text("Save the changes to $name?", style = MaterialTheme.typography.titleLarge)
            MutedText(problem ?: ("The app worked on a copy in $container's Downloads, and the copy has changed. Saving " +
                "replaces the Android file with it. Either way, the copy stays in $container."))
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp, Alignment.End)) {
                TextButton(onKeep) { Text(if (problem == null) "Not now" else "Done") }
                if (problem == null) Button(onSave) { Text("Save") }
            }
        }
    }
}

@Composable
private fun Starting(name: String, container: String?) {
    Box(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp), Alignment.Center) {
        io.github.keplersj.selkie.ui.AppStarting(name, container, io.github.keplersj.selkie.ui.AppStartStep.Container)
    }
}

@Composable
private fun Problem(target: AppShortcuts.Target, message: String, onTurnOff: (() -> Unit)?, onOpenSelkie: () -> Unit) {
    Box(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp), Alignment.Center) {
        SelkieCard(Modifier.widthIn(max = 480.dp).fillMaxWidth(), tone = CardTone.Low) {
            Text("Can't open ${target.name}", style = MaterialTheme.typography.titleLarge)
            MutedText(message)
            if (onTurnOff != null) MutedText("Android won't let Selkie delete the icon. Press and hold it on your home screen to remove it.")
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp, Alignment.End)) {
                if (onTurnOff != null) TextButton(onTurnOff) { Text("Turn off this icon") }
                Button(onOpenSelkie) { Text("Open Selkie") }
            }
        }
    }
}
