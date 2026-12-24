package io.github.keplersj.selkie

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import io.github.keplersj.selkie.engine.engineEnvFrom
import io.github.keplersj.selkie.engine.rootModeEnabled
import io.github.keplersj.selkie.files.HomeFiles
import io.github.keplersj.selkie.files.ShareIn
import io.github.keplersj.selkie.service.SessionService
import io.github.keplersj.selkie.trust.Bridge
import io.github.keplersj.selkie.ui.SelkieTheme
import io.github.keplersj.selkie.ui.ShareContent
import io.github.keplersj.selkie.ui.ShareTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Android's share sheet, after choosing Selkie (canvas: Phone-ShareTo): what was shared is copied into
 * a container's home folder, and opened there only if the person picks an app or a terminal. Only containers connected to Android are
 * offered, since this is Android handing files to Linux.
 */
class ShareActivity : ComponentActivity() {
    private val serviceState = mutableStateOf<SessionService?>(null)
    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            serviceState.value = (binder as SessionService.LocalBinder).service
        }
        override fun onServiceDisconnected(name: ComponentName?) { serviceState.value = null }
    }

    /** One thing that was shared: a document from another app, or text. */
    private data class Item(val uri: Uri?, val text: String?, val name: String, val mime: String?)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val items = items(intent)
        bindService(SessionService.intent(this), conn, Context.BIND_AUTO_CREATE)
        setContent {
            SelkieTheme {
                Surface(Modifier.fillMaxSize()) {
                    val service = serviceState.value
                    val state = service?.state?.collectAsState()?.value
                    val scope = rememberCoroutineScope()
                    var result by remember { mutableStateOf<String?>(null) }
                    var busy by remember { mutableStateOf(false) }
                    val folder = ShareIn.folder(items.map { it.mime })
                    val root = remember { engineEnvFrom(this, dns = emptyList()).droidcRoot }
                    val targets = if (service == null || state == null || !state.trustLoaded) null
                    else state.containers.map { it.name }
                        .filter { service.allows(it, Bridge.Files) }
                        // A root-mode container's home isn't Selkie's to read: root copies into it.
                        .mapNotNull { name ->
                            if (rootModeEnabled(this, name)) ShareTarget(name, folder).takeIf { rootSu != null }
                            else HomeFiles.top(HomeFiles.homeDir(root, name))?.let { ShareTarget(name, folder) }
                        }
                    // One shared file that is a Selkie backup: offer to restore it, as its sender meant.
                    val backup by androidx.compose.runtime.produceState<io.github.keplersj.selkie.transfer.ContainerBackup.Note?>(null) {
                        value = items.singleOrNull()?.uri?.let { u ->
                            withContext(Dispatchers.IO) {
                                runCatching { contentResolver.openInputStream(u)?.buffered()
                                    ?.use(io.github.keplersj.selkie.transfer.ContainerBackup::readNote) }.getOrNull()
                            }
                        }
                    }
                    var asFile by remember { mutableStateOf(false) }
                    val note = backup
                    if (note != null && !asFile && result == null && state != null) {
                        val summary = io.github.keplersj.selkie.ui.summaries(state).firstOrNull { it.name == note.container }
                        val ask = io.github.keplersj.selkie.ui.backupArrived(note.container,
                            io.github.keplersj.selkie.ui.imageTitle(note.image), here = summary != null,
                            blocked = if (summary == null) null else io.github.keplersj.selkie.ui.backupBlocked(
                                running = summary.running || state.desktopContainer == note.container))
                        androidx.compose.material3.AlertDialog(
                            onDismissRequest = { finish() },
                            title = { androidx.compose.material3.Text(ask.title) },
                            text = { androidx.compose.material3.Text(ask.body) },
                            confirmButton = {
                                androidx.compose.material3.TextButton(enabled = !busy, onClick = {
                                    if (!ask.canRestore) {
                                        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                        finish()
                                    } else {
                                        busy = true
                                        scope.launch {
                                            result = withContext(Dispatchers.IO) {
                                                runCatching {
                                                    contentResolver.openInputStream(items.single().uri!!)!!.buffered().use { input ->
                                                        io.github.keplersj.selkie.ui.restoreResult(note.container,
                                                            io.github.keplersj.selkie.transfer.restoreBackup(service!!, root, note, input, system = false))
                                                    }
                                                }.getOrElse { "Couldn't restore the backup: ${it.message ?: it.javaClass.simpleName}" }
                                            }
                                            busy = false
                                        }
                                    }
                                }) { androidx.compose.material3.Text(if (ask.canRestore) "Restore" else "Open Selkie") }
                            },
                            dismissButton = {
                                androidx.compose.material3.TextButton(enabled = !busy, onClick = { asFile = true }) {
                                    androidx.compose.material3.Text("Keep as a file")
                                }
                            })
                    }
                    // The Linux apps that open everything shared, in the containers that can take it.
                    val names = targets?.map { it.container }
                    val apps by androidx.compose.runtime.produceState(emptyList<io.github.keplersj.selkie.ui.OpenWithTarget>(), names) {
                        value = names.orEmpty().flatMap { c ->
                            if (!rootModeEnabled(this@ShareActivity, c) && guestHome(root, c) == null) emptyList()
                            else io.github.keplersj.selkie.files.OpenWith.appsForAll(service!!.readApps(c).getOrNull()?.apps.orEmpty(), items.map { it.mime })
                                .map { io.github.keplersj.selkie.ui.OpenWithTarget(c, it) }
                        }
                    }
                    // Chosen by name in Android's share sheet. Still a tap away: any app can claim that.
                    val suggested = remember { io.github.keplersj.selkie.platform.AppShortcuts.fromId(intent?.getStringExtra(Intent.EXTRA_SHORTCUT_ID)) }
                    val line = remember {
                        val uris = items.mapNotNull { it.uri }
                        io.github.keplersj.selkie.files.OpenWith.line(ShareIn.count(items.map { it.mime }),
                            if (uris.size == items.size) io.github.keplersj.selkie.files.OpenWith.size(this, uris) else null,
                            io.github.keplersj.selkie.files.OpenWith.sender(this))
                    }
                    // Copies everything in, and hands on where the container finds it.
                    fun bring(container: String, then: suspend (List<String>) -> Unit) {
                        busy = true
                        scope.launch {
                            val files = withContext(Dispatchers.IO) { copyIn(root, container, folder, items) }
                            busy = false
                            if (files.size < items.size) {
                                result = ShareIn.result(files.size, items.size - files.size, ShareIn.count(items.map { it.mime }), container, folder)
                                return@launch
                            }
                            runCatching { then(files) }.onSuccess { finish() }
                                .onFailure { result = "The files are in $container's $folder, but nothing could be opened: ${it.message}" }
                        }
                    }
                    ShareContent(
                        what = if (items.isEmpty()) null else ShareIn.count(items.map { it.mime }),
                        line = line,
                        targets = targets,
                        apps = apps,
                        suggested = suggested,
                        onApp = { t -> bring(t.container) { files ->
                            io.github.keplersj.selkie.platform.AppShortcuts.shared(this@ShareActivity, t.container, t.app)
                            startActivity(io.github.keplersj.selkie.platform.AppShortcuts.intent(this@ShareActivity, t.container, t.app)
                                .putExtra(AppActivity.EXTRA_FILES, files.toTypedArray()))
                        } },
                        onTerminal = { c -> bring(c) { files ->
                            val id = service?.openTerminalWith(c, io.github.keplersj.selkie.files.OpenWith.promptLine(files))
                            startActivity(Intent(this@ShareActivity, MainActivity::class.java).setAction(MainActivity.ACTION_TERMINAL)
                                .putExtra(MainActivity.EXTRA_CONTAINER, c).putExtra(MainActivity.EXTRA_TERMINAL, id)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        } },
                        busy = busy,
                        result = result,
                        onSave = { t ->
                            busy = true
                            scope.launch {
                                val saved = withContext(Dispatchers.IO) { copyFiles(root, t.container, t.folder, items).size }
                                busy = false
                                result = ShareIn.result(saved, items.size - saved, ShareIn.count(items.map { it.mime }), t.container, t.folder)
                            }
                        },
                        onOpenSelkie = {
                            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            finish()
                        },
                        onDone = { finish() })
                }
            }
        }
    }

    private val rootSu: String? by lazy { io.github.keplersj.selkie.engine.RootShell.findSu() }

    private fun guestHome(root: File, container: String): String? = HomeFiles.homeDir(root, container)
        .let { home -> HomeFiles.top(home)?.let { io.github.keplersj.selkie.files.OpenWith.guestHome(home, it) } }

    private fun copyFiles(root: File, container: String, folder: String, items: List<Item>): List<File> {
        val home = HomeFiles.homeDir(root, container)
        rootSu?.takeIf { rootModeEnabled(this, container) }?.let { return saveAsRoot(it, home, folder, items) }
        val top = HomeFiles.top(home) ?: return emptyList()
        return items.mapNotNull { save(top, folder, it) }
    }

    /** [copyFiles], as the paths programs in the container open. */
    private fun copyIn(root: File, container: String, folder: String, items: List<Item>): List<String> {
        val home = HomeFiles.homeDir(root, container)
        return copyFiles(root, container, folder, items)
            .mapNotNull { io.github.keplersj.selkie.files.OpenWith.guestPathOf(home, it, folder) }
    }

    /**
     * Root mode: the items are copied to Selkie's cache, then by root into the container's home. Returns
     * the files that arrived.
     */
    private fun saveAsRoot(su: String, homeDir: File, folder: String, items: List<Item>): List<File> {
        val stage = File(cacheDir, "share-in/${java.util.UUID.randomUUID()}")
        return try {
            if (!stage.mkdirs()) return emptyList()
            val staged = items.mapIndexedNotNull { i, item ->
                runCatching {
                    val input = item.uri?.let { contentResolver.openInputStream(it) } ?: item.text?.byteInputStream() ?: return@runCatching null
                    val f = File(stage, "$i")
                    input.use { src -> f.outputStream().use { src.copyTo(it) } }
                    f to item.name
                }.getOrNull()
            }
            val script = ShareIn.rootScript(homeDir, folder, staged) ?: return emptyList()
            ShareIn.runRoot(su, script)
        } catch (_: Exception) {
            emptyList()
        } finally {
            stage.listFiles()?.forEach { it.delete() }
            stage.delete()
        }
    }

    private fun save(top: File, folder: String, item: Item): File? = runCatching {
        val input = item.uri?.let { contentResolver.openInputStream(it) } ?: item.text?.byteInputStream() ?: return null
        input.use { ShareIn.save(top, folder, item.name, it) }
    }.getOrNull()

    private fun items(intent: Intent?): List<Item> {
        if (intent == null) return emptyList()
        val uris: List<Uri> = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(stream(intent))
            Intent.ACTION_SEND_MULTIPLE -> streams(intent)
            else -> emptyList()
        }
        if (uris.isNotEmpty()) return uris.take(MAX_ITEMS).map { u ->
            Item(u, null, displayName(u) ?: "shared", runCatching { contentResolver.getType(u) }.getOrNull() ?: intent.type)
        }
        val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.takeIf { it.isNotBlank() } ?: return emptyList()
        val title = intent.getStringExtra(Intent.EXTRA_SUBJECT)?.takeIf { it.isNotBlank() } ?: "Shared text"
        return listOf(Item(null, text + "\n", "$title.txt", "text/plain"))
    }

    @Suppress("DEPRECATION")
    private fun stream(intent: Intent): Uri? = (intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri)?.takeIf { it.scheme == "content" }

    @Suppress("DEPRECATION")
    private fun streams(intent: Intent): List<Uri> =
        intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty().filter { it.scheme == "content" }

    private fun displayName(uri: Uri): String? = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    override fun onDestroy() {
        runCatching { unbindService(conn) }
        super.onDestroy()
    }

    private companion object {
        const val MAX_ITEMS = 200
    }
}
