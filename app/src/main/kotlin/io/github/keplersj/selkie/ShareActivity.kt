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
 * a container's home folder. Nothing is opened or run. Only containers connected to Android are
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
                                running = summary.running || state.desktopContainer == note.container,
                                rootMode = rootModeEnabled(this, note.container)))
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
                                                            io.github.keplersj.selkie.transfer.ContainerBackup.restore(input,
                                                                HomeFiles.homeDir(root, note.container)))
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
                    ShareContent(
                        what = if (items.isEmpty()) null else ShareIn.count(items.map { it.mime }),
                        targets = targets,
                        busy = busy,
                        result = result,
                        onSave = { t ->
                            busy = true
                            scope.launch {
                                val su = rootSu.takeIf { rootModeEnabled(this@ShareActivity, t.container) }
                                val top = if (su != null) null else HomeFiles.top(HomeFiles.homeDir(root, t.container))
                                val saved = withContext(Dispatchers.IO) {
                                    if (su != null) saveAsRoot(su, HomeFiles.homeDir(root, t.container), t.folder, items)
                                    else items.count { top != null && save(top, t.folder, it) }
                                }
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

    /**
     * Root mode: the items are copied to Selkie's cache, then by root into the container's home. Returns
     * how many arrived.
     */
    private fun saveAsRoot(su: String, homeDir: File, folder: String, items: List<Item>): Int {
        val stage = File(cacheDir, "share-in/${java.util.UUID.randomUUID()}")
        return try {
            if (!stage.mkdirs()) return 0
            val staged = items.mapIndexedNotNull { i, item ->
                runCatching {
                    val input = item.uri?.let { contentResolver.openInputStream(it) } ?: item.text?.byteInputStream() ?: return@runCatching null
                    val f = File(stage, "$i")
                    input.use { src -> f.outputStream().use { src.copyTo(it) } }
                    f to item.name
                }.getOrNull()
            }
            val script = ShareIn.rootScript(homeDir, folder, staged) ?: return 0
            val p = ProcessBuilder(io.github.keplersj.selkie.engine.RootShell.script(su, script)).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readLines()
            p.waitFor()
            out.count { it == "saved" }
        } catch (_: Exception) {
            0
        } finally {
            stage.listFiles()?.forEach { it.delete() }
            stage.delete()
        }
    }

    private fun save(top: File, folder: String, item: Item): Boolean = runCatching {
        val input = item.uri?.let { contentResolver.openInputStream(it) } ?: item.text?.byteInputStream() ?: return false
        input.use { ShareIn.save(top, folder, item.name, it) != null }
    }.getOrDefault(false)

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
