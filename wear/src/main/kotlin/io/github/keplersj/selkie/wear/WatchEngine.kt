package io.github.keplersj.selkie.wear

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.os.Process
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import io.github.keplersj.selkie.engine.DeviceInfo
import io.github.keplersj.selkie.engine.DroidcClient
import io.github.keplersj.selkie.engine.DroidcEvent
import io.github.keplersj.selkie.engine.DroidcOutcome
import io.github.keplersj.selkie.engine.EngineEnv
import io.github.keplersj.selkie.engine.shellSpec
import io.github.keplersj.selkie.engine.status
import io.github.keplersj.selkie.proot.GuestFiles
import io.github.keplersj.selkie.proot.GuestRuntime
import io.github.keplersj.selkie.proot.Invocation
import io.github.keplersj.selkie.proot.ProotCommandBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Containers on the watch itself (the canvas's Watch artboard, "On this watch"): the same engine
 * the phone app runs, with the same client and command line (shared/engine), for one container and
 * its terminal. No desktop, no root mode, no bridges to the watch's sensors or accounts: a watch
 * image with a screen of its own (Baikal) doesn't exist yet.
 *
 * The engine is built for 64-bit watches only. On any other, [available] is false and the watch
 * stays a remote for the phone.
 */
class WatchEngine(context: Context) {
    private val app = context.applicationContext

    fun env(): EngineEnv = EngineEnv(
        nativeLibDir = File(app.applicationInfo.nativeLibraryDir),
        // Canonical, as on the phone: what the guest sees and what proot is given must be one path.
        filesDir = app.filesDir.canonicalFile,
        cacheDir = app.cacheDir,
        uid = Process.myUid(),
        gid = Process.myUid(),
        dns = dns(),
        timeZone = java.util.TimeZone.getDefault().id,
        locale = java.util.Locale.getDefault().let { if (it.country.isEmpty()) it.language else "${it.language}_${it.country}" },
        device = DeviceInfo("watch", DeviceInfo.vendorOf(Build.MANUFACTURER.orEmpty()), DeviceInfo.clean(Build.MODEL.orEmpty())),
        debug = BuildConfig.DEBUG,
    )

    /** Whether this watch has an engine it can run. */
    val available: Boolean get() = env().let { it.droidcBin.isFile && it.prootBin.isFile && it.prootLoader.isFile }

    private fun dns(): List<String> = try {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        cm.getLinkProperties(cm.activeNetwork)?.dnsServers?.mapNotNull { it.hostAddress?.substringBefore('%') }.orEmpty()
    } catch (_: Exception) { emptyList() }

    /** The image of the watch's container, or null when it has none (or no engine). */
    suspend fun image(): String? = installed()?.first

    /** That image, and what it takes on the watch in bytes. */
    suspend fun installed(): Pair<String, Long>? {
        if (!available) return null
        val outcome = withContext(Dispatchers.IO) { DroidcClient(env()).status() }
        return (outcome as? DroidcOutcome.Success)?.let { runCatching { it.status() }.getOrNull() }
            ?.current?.takeIf { it.imageRef.isNotBlank() }?.let { it.imageRef to (it.stats?.bytesOnDisk ?: 0) }
    }

    /** Downloads [ref] and makes it the watch's container. Signed images only: nothing is installed unchecked. */
    fun create(ref: String): Flow<DroidcEvent> = DroidcClient(env()).switch(ref, insecure = false)

    /**
     * The command for a login shell in the container. Its supervisor starts the container's session
     * bus itself, since nothing else on the watch keeps one; it ends with the shell.
     */
    suspend fun shell(): Invocation = withContext(Dispatchers.IO) {
        val env = env()
        val outcome = DroidcClient(env).shellSpec()
        val spec = (outcome as? DroidcOutcome.Success)?.shellSpec()
            ?: error((outcome as? DroidcOutcome.Failure)?.error?.message ?: "The container couldn't be read")
        GuestRuntime.clearForBoot(env, servicesRunning = false)
        ProotCommandBuilder(env, spec, GuestFiles.prepare(env, spec),
            overlays = GuestFiles.prepareIdentity(env, spec) + GuestFiles.prepareSelinuxHiding(env),
            guestEnv = GuestFiles.guestEnv(env, spec))
            .command(listOf("/usr/bin/droidc", "supervise", "--", "/bin/bash", "-l"))
    }

    /** As the phone starts one (see `TerminalLaunch.kt` there): the program is named in both places. */
    fun terminal(inv: Invocation, client: TerminalSessionClient): TerminalSession =
        TerminalSession(inv.argv.first(), env().filesDir.path, inv.argv.toTypedArray(), inv.envArray, 500, client)
}

/**
 * The watch's one terminal, kept while the app's process lives so leaving the screen doesn't end
 * it. Android may end the process of an app that isn't on screen, and the shell with it.
 */
object WatchTerminal {
    @Volatile var session: TerminalSession? = null
        private set
    /** When it started, in milliseconds since boot. */
    @Volatile var since: Long = 0
        private set

    val running: Boolean get() = session?.isRunning == true

    fun set(s: TerminalSession) {
        stop()
        session = s
        since = android.os.SystemClock.elapsedRealtime()
    }

    fun stop() {
        session?.finishIfRunning()
        session = null
    }
}
