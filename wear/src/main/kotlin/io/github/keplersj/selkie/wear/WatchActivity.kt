package io.github.keplersj.selkie.wear

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import android.speech.RecognizerIntent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import io.github.keplersj.selkie.watch.WatchImages
import kotlinx.coroutines.launch
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.wear.compose.foundation.BasicSwipeToDismissBox
import androidx.wear.remote.interactions.RemoteActivityHelper
import io.github.keplersj.selkie.watch.WatchProtocol

class WatchActivity : ComponentActivity() {
    override fun onStart() {
        super.onStart()
        RootNotice.opened(applicationContext)
    }

    override fun onStop() {
        RootNotice.appOpen = false
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // For root requests waiting on the phone and for what runs on the watch. Android asks at most twice.
        if (savedInstanceState == null && android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        val link = PhoneLink(this)
        val remote = RemoteActivityHelper(this)
        setContent {
            WatchTheme {
                WatchApp(link) { node, container ->
                    // Opens Selkie on the phone at this container. A browsable VIEW link is what a watch may start
                    // there; if the phone can't take it, the button's line still says where to look.
                    val intent = Intent(Intent.ACTION_VIEW)
                        .addCategory(Intent.CATEGORY_BROWSABLE)
                        .setData(Uri.parse(WatchProtocol.containerLink(container)))
                    runCatching { remote.startRemoteActivity(intent, node) }
                }
            }
        }
    }
}

@Composable
private fun WatchApp(link: PhoneLink, openOnPhone: (node: String, container: String) -> Unit) {
    var phone by remember { mutableStateOf<PhoneState?>(null) }
    var loaded by remember { mutableStateOf(false) }
    DisposableEffect(link) {
        val watching = link.watch { phone = it; loaded = true }
        onDispose { watching.close() }
    }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    // Root requests left for the phone with Later, as container and id. They stay listed on Home.
    var later by remember { mutableStateOf(setOf<Pair<String, Long>>()) }
    var openRoot by remember { mutableStateOf<Pair<String, Long>?>(null) }
    val current = phone
    // A container the phone no longer lists closes its screen.
    val shown = current?.containers?.firstOrNull { it.name == open }
    // A new request comes up by itself; one that the phone settled goes away.
    val root = current?.rootRequests?.firstOrNull { (it.container to it.id) == openRoot }
        ?: current?.rootRequests?.firstOrNull { (it.container to it.id) !in later }
    val leaveRoot = { r: io.github.keplersj.selkie.watch.WatchRootRequest -> later = later + (r.container to r.id); openRoot = null }
    val context = LocalContext.current
    val engine = remember { WatchEngine(context) }
    val canRun = remember { engine.available }
    var local by rememberSaveable { mutableStateOf(LocalScreen.None) }
    LaunchedEffect(engine) { if (canRun) WatchWork.refresh(engine) }
    BackHandler(enabled = root != null) { root?.let(leaveRoot) }
    BackHandler(enabled = root == null && local != LocalScreen.None) { local = local.back }
    BackHandler(enabled = root == null && local == LocalScreen.None && shown != null) { open = null }
    BasicSwipeToDismissBox(
        onDismissed = { if (root != null) leaveRoot(root) else if (local != LocalScreen.None) local = local.back else open = null },
        // A container's own screen sorts its swipes itself: a shell has pages of its own.
        userSwipeEnabled = root != null || (local != LocalScreen.Desktop && (shown != null || local != LocalScreen.None))) { isBackground ->
        if (!isBackground && root != null && current != null) {
            WatchRootScreen(current.device, root,
                onRefuse = { current.node?.let { link.refuseRoot(it, root.container, root.id) }; leaveRoot(root) },
                onLater = { leaveRoot(root) })
        } else if (!isBackground && local != LocalScreen.None) {
            WatchLocalApp(local, { local = it }, engine, link, current?.node != null)
        } else if (isBackground || shown == null || current == null) {
            val image by WatchWork.image.collectAsState()
            val running by WatchWork.running.collectAsState()
            val creating by WatchWork.create.collectAsState()
            WatchHome(current, loaded, onOpen = { open = it }, onOpenRoot = { openRoot = it.container to it.id },
                canRun = canRun, local = image?.let { WatchLocal(it, running, WatchWork.minutes(), WatchWork.bytes.value) },
                onOpenLocal = { local = LocalScreen.Detail },
                onNew = { local = if (creating != null) LocalScreen.Create else LocalScreen.New })
        } else {
            WatchContainerScreen(
                current.device, shown,
                onStopDesktop = { current.node?.let(link::stopDesktop) },
                onCloseTerminals = { current.node?.let { link.closeTerminals(it, shown.name) } },
                onOpenOnPhone = current.node?.let { node -> { openOnPhone(node, shown.name) } },
            )
        }
    }
}

/** The screens of the watch's own container, and where Back leads from each. */
enum class LocalScreen {
    None, Detail, New, Address, Type, Create, Terminal, Desktop;

    val back: LocalScreen get() = when (this) {
        Terminal, Desktop -> Detail
        Address -> New
        Type -> Address
        else -> None
    }
}

@Composable
private fun WatchLocalApp(screen: LocalScreen, go: (LocalScreen) -> Unit, engine: WatchEngine, link: PhoneLink, hasPhone: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val image by WatchWork.image.collectAsState()
    val running by WatchWork.running.collectAsState()
    val creating by WatchWork.create.collectAsState()
    val session by WatchWork.session.collectAsState()
    var problem by remember { mutableStateOf<String?>(null) }
    var waiting by remember { mutableStateOf(false) }
    val client = remember { WatchSessionClient { WatchWork.stop(context) } }
    val take = { text: String? ->
        val ref = WatchImages.address(text)
        if (ref == null) problem = "That isn't an image address." else {
            problem = null; waiting = false
            WatchWork.start(context, engine, ref); go(LocalScreen.Create)
        }
    }
    // An address from the phone is taken only while this watch is asking for one.
    DisposableEffect(waiting) {
        val listening = if (waiting) link.onImage { take(it) } else null
        onDispose { listening?.close() }
    }
    val speech = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        take(result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull())
    }
    when (screen) {
        LocalScreen.New -> WatchNewScreen(
            onPick = { picked -> picked.ref?.let { WatchWork.start(context, engine, it); go(LocalScreen.Create) } },
            onAddress = { problem = null; waiting = false; go(LocalScreen.Address) })
        LocalScreen.Address -> WatchAddressScreen(waiting, problem, hasPhone,
            onSay = {
                val ask = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_PROMPT, "Image address")
                runCatching { speech.launch(ask) }.onFailure { problem = "This watch has no voice input." }
            },
            onType = { go(LocalScreen.Type) },
            onFromPhone = { problem = null; waiting = true })
        LocalScreen.Type -> WatchTypeScreen(problem) { take(it); if (WatchImages.address(it) == null) go(LocalScreen.Address) }
        LocalScreen.Create -> creating?.let { c ->
            WatchCreateScreen(c) { WatchWork.dismiss(context); go(LocalScreen.None) }
        } ?: LaunchedEffect(Unit) { go(if (image != null) LocalScreen.Detail else LocalScreen.None) }
        LocalScreen.Terminal -> WatchTerminal.session?.takeIf { running }?.let { WatchTerminalScreen(it, client) }
            ?: LaunchedEffect(Unit) { go(LocalScreen.Detail) }
        LocalScreen.Desktop -> WatchDesktop.compositor?.takeIf { running && WatchDesktop.running }
            ?.let { WatchDesktopScreen(it) { go(LocalScreen.Detail) } }
            ?: LaunchedEffect(Unit) { go(LocalScreen.Detail) }
        else -> image?.let { ref ->
            // A session set from the terminal (`droidc session set`) shows when this screen comes back.
            LaunchedEffect(Unit) { WatchWork.refresh(engine) }
            WatchLocalScreen(WatchLocal(ref, running, WatchWork.minutes(), WatchWork.bytes.value), problem,
                onStop = { WatchWork.stop(context) },
                session = session,
                onScreen = {
                    problem = null
                    scope.launch {
                        val metrics = context.resources.displayMetrics
                        runCatching {
                            WatchWork.desktop(context, engine, metrics.widthPixels, metrics.heightPixels,
                                context.resources.configuration.isScreenRound)
                        }.onSuccess { go(LocalScreen.Desktop) }
                            .onFailure { problem = it.message ?: "The screen couldn't start." }
                    }
                },
                onOpen = {
                    problem = null
                    scope.launch {
                        runCatching { WatchWork.terminal(context, engine, client) }
                            .onSuccess { go(LocalScreen.Terminal) }
                            .onFailure { problem = it.message ?: "The terminal couldn't start." }
                    }
                })
        } ?: LaunchedEffect(Unit) { go(LocalScreen.None) }
    }
}
