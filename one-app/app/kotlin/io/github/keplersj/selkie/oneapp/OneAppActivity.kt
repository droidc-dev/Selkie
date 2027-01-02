package io.github.keplersj.selkie.oneapp

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.keplersj.selkie.BuildConfig
import io.github.keplersj.selkie.engine.DroidcClient
import io.github.keplersj.selkie.engine.DroidcOutcome
import io.github.keplersj.selkie.engine.EngineEnv
import io.github.keplersj.selkie.engine.engineEnvFrom
import io.github.keplersj.selkie.engine.shellSpec
import io.github.keplersj.selkie.platform.AppShortcuts
import io.github.keplersj.selkie.proot.GuestFiles
import io.github.keplersj.selkie.proot.ProotCommandBuilder
import io.github.keplersj.selkie.service.Operation
import io.github.keplersj.selkie.service.SessionService
import io.github.keplersj.selkie.trust.TrustLevel
import io.github.keplersj.selkie.ui.SelkieTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File

/**
 * What opens in an APK that carries one Linux app (one-app/README.md). The first time it installs the Linux
 * system that came in the APK and the app in it; after that it opens the app at once, in Selkie's window for
 * one app.
 */
class OneAppActivity : ComponentActivity() {
    private val service = mutableStateOf<SessionService?>(null)
    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            service.value = (binder as SessionService.LocalBinder).service
        }
        override fun onServiceDisconnected(name: ComponentName?) { service.value = null }
    }
    private var step by mutableStateOf("Starting")
    private var done by mutableStateOf<Float?>(null)
    private var problem by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        bindService(SessionService.intent(this), conn, Context.BIND_AUTO_CREATE)
        setContent {
            var attempt by remember { mutableIntStateOf(0) }
            val bound = service.value
            LaunchedEffect(bound, attempt) {
                if (bound == null) return@LaunchedEffect
                problem = null
                try { open(bound) } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    Log.w(TAG, step, e)
                    problem = e.message ?: e.toString()
                }
            }
            SelkieTheme {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp), Arrangement.Center, Alignment.CenterHorizontally) {
                        Column(Modifier.widthIn(max = 480.dp), Arrangement.spacedBy(16.dp)) {
                            Text(applicationInfo.loadLabel(packageManager).toString(), style = MaterialTheme.typography.headlineSmall)
                            val why = problem
                            Text(if (why == null) step else "$step didn't work: $why")
                            val part = done
                            when {
                                why != null -> Button({ attempt++ }) { Text("Try again") }
                                part == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                                else -> LinearProgressIndicator({ part }, Modifier.fillMaxWidth())
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        runCatching { unbindService(conn) }
        super.onDestroy()
    }

    private suspend fun open(service: SessionService) {
        val container = EngineEnv.DEFAULT_CONTAINER
        val now = service.state.first { it.statusLoaded }
        if (now.status?.current?.id != CARRIED_ID) installLinux(service)
        // Android's picker, links and the rest are for this app alone, and it is the whole APK.
        service.state.first { st -> st.trustMembers.any { it.name == container && it.trusted == true } }
        service.setConnected(container, true)
        service.state.first { service.trustLevel(container) == TrustLevel.Connected }

        step = "Installing the app"; done = null
        val id = withContext(Dispatchers.IO) { installApp(container) }
        val app = service.readApps(container).getOrThrow().apps.firstOrNull { it.id == id } ?: error("$id isn't listed")
        startActivity(AppShortcuts.intent(this, container, app).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION))
        finish()
    }

    /** The image in the APK's assets, through a copy in the cache that goes again. */
    private suspend fun installLinux(service: SessionService) {
        step = "Unpacking Linux"; done = null
        val dir = File(cacheDir, IMAGE)
        try {
            withContext(Dispatchers.IO) { dir.deleteRecursively(); copyAssets(IMAGE, dir) }
            step = "Installing Linux"
            service.switchTo("oci:${dir.canonicalPath}@${BuildConfig.CARRIED_IMAGE}", insecure = true)
            val end = service.state.first { st ->
                val op = st.operation
                if (op is Operation.Running) done = op.total?.takeIf { it > 0 }?.let { (op.current.toFloat() / it).coerceIn(0f, 1f) }
                op !is Operation.Running
            }.operation
            service.dismissOperation()
            if (end is Operation.Failed) error(end.error.message)
            check(end is Operation.Done) { "it was stopped" }
        } finally {
            withContext(Dispatchers.IO) { dir.deleteRecursively() }
        }
    }

    private fun copyAssets(from: String, to: File) {
        val names = assets.list(from).orEmpty()
        if (names.isEmpty()) {
            to.parentFile!!.mkdirs()
            assets.open(from).use { i -> to.outputStream().use { i.copyTo(it) } }
        } else for (name in names) copyAssets("$from/$name", File(to, name))
    }

    /** Downloads and unpacks the AppImage in the container, unless it is there already; its desktop entry's id. */
    private suspend fun installApp(container: String): String {
        val env = engineEnvFrom(this, container)
        val outcome = DroidcClient(env).shellSpec()
        val spec = (outcome as? DroidcOutcome.Success)?.shellSpec() ?: error((outcome as DroidcOutcome.Failure).error.message)
        val command = ProotCommandBuilder(env, spec, GuestFiles.prepare(env, spec), overlays = GuestFiles.prepareIdentity(env, spec),
            guestEnv = GuestFiles.guestEnv(env, spec))
            .command(listOf("/usr/libexec/droidc/install-appimage", BuildConfig.ONE_APP_URL, BuildConfig.ONE_APP_SHA256))
        val p = ProcessBuilder(command.argv).apply { environment().apply { clear(); putAll(command.env) } }.start()
        p.outputStream.close()
        val said = ArrayDeque<String>()
        val errors = Thread { p.errorStream.bufferedReader().forEachLine { Log.i(TAG, it); said.addLast(it); if (said.size > 5) said.removeFirst() } }
            .apply { start() }
        val id = p.inputStream.bufferedReader().readLines().lastOrNull { it.endsWith(".desktop") }
        val code = p.waitFor()
        errors.join()
        if (code != 0 || id == null) error(said.joinToString("\n").ifEmpty { "it ended with $code" })
        return id
    }

    private companion object {
        const val TAG = "OneApp"
        /** The OCI image layout in the APK's assets. */
        const val IMAGE = "image"
        /** What droidc calls the deployment made from it. */
        val CARRIED_ID = BuildConfig.CARRIED_IMAGE.removePrefix("sha256:").take(16)
    }
}
