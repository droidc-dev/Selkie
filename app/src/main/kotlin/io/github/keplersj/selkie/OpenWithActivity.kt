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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import io.github.keplersj.selkie.engine.AppEntry
import io.github.keplersj.selkie.engine.engineEnvFrom
import io.github.keplersj.selkie.engine.rootModeEnabled
import io.github.keplersj.selkie.files.HomeFiles
import io.github.keplersj.selkie.files.OpenWith
import io.github.keplersj.selkie.files.ShareIn
import io.github.keplersj.selkie.platform.AppShortcuts
import io.github.keplersj.selkie.service.SessionService
import io.github.keplersj.selkie.trust.Bridge
import io.github.keplersj.selkie.ui.OpenWithContent
import io.github.keplersj.selkie.ui.OpenWithTarget
import io.github.keplersj.selkie.ui.SelkieTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Android's "Open with", after choosing Selkie (canvas: Phone-OpenWith): lists the Linux apps in
 * connected containers that open this kind of file, copies the file into the chosen container's
 * Downloads, and starts the app with the copy.
 */
class OpenWithActivity : ComponentActivity() {
    private val serviceState = mutableStateOf<SessionService?>(null)
    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            serviceState.value = (binder as SessionService.LocalBinder).service
        }
        override fun onServiceDisconnected(name: ComponentName?) { serviceState.value = null }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent?.data?.takeIf { intent?.action == Intent.ACTION_VIEW && it.scheme == "content" }
        val mime = uri?.let { runCatching { contentResolver.getType(it) }.getOrNull() } ?: intent?.type
        val name = uri?.let(::displayName) ?: "file"
        bindService(SessionService.intent(this), conn, Context.BIND_AUTO_CREATE)
        setContent {
            SelkieTheme {
                Surface(Modifier.fillMaxSize()) {
                    val service = serviceState.value
                    val state = service?.state?.collectAsState()?.value
                    val scope = rememberCoroutineScope()
                    var problem by remember { mutableStateOf<String?>(null) }
                    var busy by remember { mutableStateOf(false) }
                    val root = remember { engineEnvFrom(this, dns = emptyList()).droidcRoot }
                    val ready = service != null && state != null && state.trustLoaded
                    val names = if (!ready) emptyList() else state!!.containers.map { it.name }
                        .filter { service!!.allows(it, Bridge.Files) && (!rootModeEnabled(this, it) || rootSu != null) }
                    val targets by produceState<List<OpenWithTarget>?>(null, ready, names) {
                        if (!ready) return@produceState
                        value = names.flatMap { c ->
                            val home = HomeFiles.homeDir(root, c)
                            // Without one person's home folder, Selkie can't tell the app where the copy is.
                            // A root-mode container's home isn't Selkie's to read: root finds it when it copies.
                            if (!rootModeEnabled(this@OpenWithActivity, c) && HomeFiles.top(home)?.let { OpenWith.guestHome(home, it) } == null) emptyList()
                            else OpenWith.apps(service!!.readApps(c).getOrNull()?.apps.orEmpty(), mime).map { OpenWithTarget(c, it) }
                        }
                    }
                    val prefs = remember { getSharedPreferences("open_with", Context.MODE_PRIVATE) }
                    val known = mime?.takeIf { it != "application/octet-stream" && it.length <= 100 }
                    var always by remember { mutableStateOf(false) }
                    var kept by remember { mutableStateOf(known?.let { prefs.getString(it, null) }) }
                    val opening = targets?.firstOrNull { "${it.container}/${it.app.id}" == kept }
                    // Each container's own default, where its settings are Selkie's to read.
                    val defaults by produceState(emptyMap<String, String>(), names) {
                        value = withContext(Dispatchers.IO) { names.mapNotNull { c ->
                            if (rootModeEnabled(this@OpenWithActivity, c)) return@mapNotNull null
                            val home = HomeFiles.homeDir(root, c)
                            // The person's own choice, then the image's.
                            val lists = listOfNotNull(HomeFiles.top(home)?.let(OpenWith::readDefaults)) +
                                OpenWith.imageDefaults(java.io.File(home.parentFile, "current/rootfs"))
                            lists.firstNotNullOfOrNull { OpenWith.defaultApp(it, mime) }?.let { c to it }
                        }.toMap() }
                    }
                    val line = remember { OpenWith.line(name, uri?.let { OpenWith.size(this, listOf(it)) }, OpenWith.sender(this)) }
                    val open: (OpenWithTarget) -> Unit = { t ->
                            busy = true
                            if (always && known != null) prefs.edit().putString(known, "${t.container}/${t.app.id}").apply()
                            scope.launch {
                                val copy = withContext(Dispatchers.IO) { copyIn(root, t.container, uri!!, name) }
                                busy = false
                                if (copy == null) problem = "Selkie couldn't copy $name into ${t.container}."
                                else {
                                    val open = AppShortcuts.intent(this@OpenWithActivity, t.container, t.app)
                                        .putExtra(AppActivity.EXTRA_FILE, copy.guestPath)
                                    // Only when Android let Selkie write to the file can a changed copy go back.
                                    if (intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0 && copy.fingerprint != null) {
                                        open.putExtra(AppActivity.EXTRA_SOURCE, uri.toString())
                                            .putExtra(AppActivity.EXTRA_SOURCE_NAME, name)
                                            .putExtra(AppActivity.EXTRA_COPY, copy.file.path)
                                            .putExtra(AppActivity.EXTRA_FINGERPRINT, copy.fingerprint)
                                        open.clipData = android.content.ClipData.newRawUri(name, uri)
                                        open.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                                    }
                                    startActivity(open)
                                    finish()
                                }
                            }
                    }
                    androidx.compose.runtime.LaunchedEffect(opening) {
                        if (opening == null) return@LaunchedEffect
                        kotlinx.coroutines.delay(1_500)
                        open(opening)
                    }
                    OpenWithContent(
                        name = if (uri == null) null else name,
                        kind = OpenWith.kind(mime),
                        targets = targets,
                        busy = busy,
                        problem = problem,
                        line = line, defaults = defaults,
                        running = { t -> state != null && state.desktopContainer == t.container &&
                            (state.desktopApp?.id == t.app.id || state.besideApps.any { it.app.id == t.app.id }) },
                        always = always.takeIf { known != null }, onAlways = { always = it },
                        opening = opening,
                        // Forgets the kept app, so this kind of file asks again.
                        onOther = { kept = null; known?.let { prefs.edit().remove(it).apply() } },
                        onOpen = open,
                        onOpenSelkie = {
                            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            finish()
                        },
                        onDone = { finish() })
                }
            }
        }
    }

    /** The copy on disk, its path as the container sees it, and what it held when it was made. */
    private class Copy(val file: java.io.File, val guestPath: String, val fingerprint: String?)

    /** Copies the file into [container]'s Downloads. */
    private val rootSu: String? by lazy { io.github.keplersj.selkie.engine.RootShell.findSu() }

    /**
     * Root mode's [copyIn]: through Selkie's cache, then by root. What it held is taken from the
     * staged file, since the copy itself isn't Selkie's to read.
     */
    private fun copyInAsRoot(su: String, home: java.io.File, uri: Uri, name: String): Copy? {
        val stage = java.io.File(cacheDir, "open-with/${java.util.UUID.randomUUID()}")
        return try {
            if (!stage.mkdirs()) return null
            val staged = java.io.File(stage, "0")
            contentResolver.openInputStream(uri)?.use { src -> staged.outputStream().use { src.copyTo(it) } } ?: return null
            val script = ShareIn.rootScript(home, OpenWith.FOLDER, listOf(staged to name)) ?: return null
            val saved = ShareIn.runRoot(su, script).singleOrNull() ?: return null
            OpenWith.guestPathOf(home, saved)?.let { Copy(saved, it, OpenWith.fingerprint(staged)) }
        } catch (_: Exception) {
            null
        } finally {
            stage.listFiles()?.forEach { it.delete() }
            stage.delete()
        }
    }

    private fun copyIn(root: java.io.File, container: String, uri: Uri, name: String): Copy? = runCatching {
        val home = HomeFiles.homeDir(root, container)
        rootSu?.takeIf { rootModeEnabled(this, container) }?.let { return copyInAsRoot(it, home, uri, name) }
        val top = HomeFiles.top(home) ?: return null
        val guestHome = OpenWith.guestHome(home, top) ?: return null
        val saved = contentResolver.openInputStream(uri)?.use { ShareIn.save(top, OpenWith.FOLDER, name, it) } ?: return null
        Copy(saved, OpenWith.guestPath(guestHome, saved), OpenWith.fingerprint(saved))
    }.getOrNull()

    private fun displayName(uri: Uri): String? = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    override fun onDestroy() {
        runCatching { unbindService(conn) }
        super.onDestroy()
    }
}
