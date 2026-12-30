package io.github.keplersj.selkie.engine

import android.content.Context
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.os.Build
import android.os.Process
import io.github.keplersj.selkie.BuildConfig
import java.io.File

/** Android-specific construction of [EngineEnv] for [container], with that container's root mode setting. */
fun engineEnvFrom(
    context: Context,
    container: String = EngineEnv.DEFAULT_CONTAINER,
    dns: List<String> = currentDns(context),
): EngineEnv {
    val app = context.applicationContext
    val uid = Process.myUid()
    // Canonical: droidc records absolute host paths in link2symlink entries, so the path droidc
    // sees and the path proot gets as -r must be the same (/data/user/0 vs /data/data).
    val filesDir = app.filesDir.canonicalFile
    return EngineEnv(
        nativeLibDir = java.io.File(app.applicationInfo.nativeLibraryDir),
        filesDir = filesDir,
        cacheDir = app.cacheDir,
        uid = uid,
        gid = uid,
        dns = dns,
        container = container,
        rootMode = rootModeEnabled(app, container),
        directLauncher = directLauncherEnabled(app, container),
        su = RootShell.findSu(),
        timeZone = java.util.TimeZone.getDefault().id,
        locale = java.util.Locale.getDefault().let { if (it.country.isEmpty()) it.language else "${it.language}_${it.country}" },
        device = app.resources.configuration.let { c ->
            DeviceInfo(
                chassis = DeviceInfo.chassisOf(c.uiMode and Configuration.UI_MODE_TYPE_MASK, c.smallestScreenWidthDp),
                vendor = DeviceInfo.vendorOf(Build.MANUFACTURER.orEmpty()),
                model = DeviceInfo.clean(Build.MODEL.orEmpty()),
            )
        },
        // A Play build never runs a downloaded engine, whatever is on disk.
        debug = BuildConfig.DEBUG,
        engineDir = EngineUpdater.activeEngineDir(BuildConfig.ENGINE_UPDATES, EngineStore(File(filesDir, "engines")), bundledEngine()),
    )
}

/**
 * The bundled engine as CI verified it. The stamp changes with every app update or new bundled engine,
 * so downloaded engines are checked again against the new build.
 */
fun bundledEngine() = EngineUpdater.BundledEngine(
    version = BuildConfig.BUNDLED_ENGINE_VERSION,
    revision = BuildConfig.BUNDLED_ENGINE_REVISION,
    stamp = listOf(
        BuildConfig.VERSION_CODE, BuildConfig.VERSION_NAME, BuildConfig.SELKIE_COMMIT,
        BuildConfig.BUNDLED_ENGINE_DIGEST, BuildConfig.BUNDLED_ENGINE_VERSION,
    ).joinToString(" "),
)

/**
 * The app's [EngineUpdater], or null in a build without engine updates (a Play build), which then never
 * asks the registry for anything. Pulls run the bundled engine on the default container's root.
 */
fun engineUpdaterFrom(context: Context): EngineUpdater? {
    if (!BuildConfig.ENGINE_UPDATES) return null
    val app = context.applicationContext
    fun bundled() = engineEnvFrom(app, dns = currentDns(app)).copy(engineDir = null, rootMode = false)
    return EngineUpdater(
        enabled = true,
        store = EngineStore(bundled().enginesDir),
        discover = { EngineRegistry().discover() },
        stage = { reference, accept -> bundled().let { EngineArtifact(it).stage(reference, accept) } },
        probe = { dir -> DroidcClient(bundled().copy(engineDir = dir)).versionInfo() },
        bundled = bundledEngine(),
    )
}

/** What Settings shows about the engine in this build, read from the store. Does file I/O. */
fun engineStatusFrom(context: Context, blockers: Set<EngineBlocker>): EngineStatus {
    val dir = File(context.applicationContext.filesDir.canonicalFile, "engines")
    return EngineStatus.read(BuildConfig.ENGINE_UPDATES, EngineStore(dir), bundledEngine(), blockers)
}

private const val PREFS = "selkie"
private const val ROOT_MODE = "root_mode"

/** Root mode is set per container: one may be image-owned while another still runs under proot. */
private fun rootModeKey(container: String) =
    if (container == EngineEnv.DEFAULT_CONTAINER) ROOT_MODE else "$ROOT_MODE:$container"

fun rootModeEnabled(context: Context, container: String = EngineEnv.DEFAULT_CONTAINER): Boolean =
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(rootModeKey(container), false)

fun setRootModeEnabled(context: Context, container: String, on: Boolean) {
    val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
    if (on) prefs.putBoolean(rootModeKey(container), true) else prefs.remove(rootModeKey(container))
    prefs.apply()
}

private const val DIRECT_LAUNCHER = "direct_launcher"

private fun directLauncherKey(container: String) =
    if (container == EngineEnv.DEFAULT_CONTAINER) DIRECT_LAUNCHER else "$DIRECT_LAUNCHER:$container"

/** Whether the container's terminals use droidc's direct launcher where it works; set per container, off by default. */
fun directLauncherEnabled(context: Context, container: String = EngineEnv.DEFAULT_CONTAINER): Boolean =
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(directLauncherKey(container), false)

fun setDirectLauncherEnabled(context: Context, container: String, on: Boolean) {
    val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
    if (on) prefs.putBoolean(directLauncherKey(container), true) else prefs.remove(directLauncherKey(container))
    prefs.apply()
}

/** DNS servers of the active network (Android has no resolv.conf for static binaries). */
fun currentDns(context: Context): List<String> = try {
    val cm = context.getSystemService(ConnectivityManager::class.java)
    val net = cm.activeNetwork
    cm.getLinkProperties(net)?.dnsServers?.mapNotNull { it.hostAddress?.substringBefore('%') }.orEmpty()
} catch (_: Exception) { emptyList() }
