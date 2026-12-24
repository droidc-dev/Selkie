package io.github.keplersj.selkie.link

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import io.github.keplersj.selkie.files.HomeFiles
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

/**
 * Android's apps in a container's app grid (canvas: Perm-Quiet, "Android apps in Linux"): one desktop
 * entry each, in the person's `~/.local/share/applications`, that opens the app through `droidc open
 * android-app://<package>`. A per-container choice, only for a container connected to Android, and
 * only with an engine that passes those links. Selkie starts nothing but the package's own launcher
 * activity, so an entry can't carry data into an app.
 */
object AndroidApps {
    const val SCHEME = "android-app"
    /** What the engine's `ready` line lists when it passes these links. */
    const val CAPABILITY = "open-android-app"
    /** Every file Selkie writes starts with this, and it removes only those. */
    const val PREFIX = "selkie-android-"
    private const val PREF = "androidapps."
    private val PACKAGE = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")

    data class Launcher(val pkg: String, val label: String)

    fun enabled(prefs: SharedPreferences, container: String): Boolean = prefs.getBoolean(PREF + container, false)
    fun set(prefs: SharedPreferences, container: String, on: Boolean) =
        prefs.edit().apply { if (on) putBoolean(PREF + container, true) else remove(PREF + container) }.apply()

    fun validPackage(pkg: String): Boolean = pkg.length <= 255 && PACKAGE.matches(pkg)

    /** The package an `android-app://<package>` link names, or null for anything more than that. */
    fun packageFrom(uri: String): String? {
        val rest = uri.substringAfter("$SCHEME://", "").takeIf { uri.lowercase().startsWith("$SCHEME://") } ?: return null
        return rest.trimEnd('/').takeIf(::validPackage)
    }

    /** The apps Android's launcher shows, but for Selkie itself. */
    fun installed(context: Context): List<Launcher> {
        val pm = context.packageManager
        return pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .mapNotNull { r ->
                val pkg = r.activityInfo?.packageName?.takeIf { it != context.packageName && validPackage(it) } ?: return@mapNotNull null
                Launcher(pkg, r.loadLabel(pm)?.toString().orEmpty())
            }.distinctBy { it.pkg }.sortedBy { it.label.lowercase() }
    }

    fun fileName(pkg: String): String = "$PREFIX$pkg.desktop"

    /** One line of a desktop entry's value: no line breaks or control characters, and not endless. */
    internal fun clean(label: String): String =
        label.filter { !it.isISOControl() }.trim().take(80)

    fun desktopEntry(app: Launcher): String = buildString {
        append("[Desktop Entry]\nType=Application\n")
        append("Name=").append(clean(app.label).ifEmpty { app.pkg }).append('\n')
        append("Comment=Android app\n")
        append("Exec=droidc open $SCHEME://").append(app.pkg).append('\n')
        append("Icon=phone\nTerminal=false\nCategories=Android;\nX-Selkie-Android=true\n")
    }

    /** `~/.local/share/applications` of the one person in [homeDir], or null where there isn't exactly one. */
    fun appsDir(homeDir: File): File? {
        val top = HomeFiles.top(homeDir)?.takeIf { it != homeDir } ?: return null
        return File(top, ".local/share/applications")
    }

    /**
     * Makes [dir] hold one entry for each of [apps] and none of Selkie's others. Other files there are
     * left alone, and nothing is written through a link. Returns how many entries there are now.
     */
    fun sync(dir: File, apps: List<Launcher>): Int {
        if (!realDirs(dir, create = apps.isNotEmpty())) return 0
        val wanted = apps.filter { validPackage(it.pkg) }.associateBy { fileName(it.pkg) }
        for (f in dir.listFiles().orEmpty()) {
            if (f.name.startsWith(PREFIX) && f.name.endsWith(".desktop") && f.name !in wanted) Files.deleteIfExists(f.toPath())
        }
        var n = 0
        for ((name, app) in wanted) {
            val f = File(dir, name)
            if (Files.isSymbolicLink(f.toPath())) Files.delete(f.toPath())
            val text = desktopEntry(app)
            if (!f.isFile || f.readText() != text) f.writeText(text)
            n++
        }
        return n
    }

    /** Takes Selkie's entries out of [dir]. */
    fun clear(dir: File): Int = sync(dir, emptyList())

    /** Whether [dir] and its last three parents (`.local/share/applications`) are real directories. */
    private fun realDirs(dir: File, create: Boolean): Boolean {
        val chain = generateSequence(dir) { it.parentFile }.take(4).toList().reversed()
        for (d in chain) {
            val p = d.toPath()
            if (Files.isSymbolicLink(p)) return false
            if (!Files.exists(p, NOFOLLOW_LINKS)) { if (!create) return false; Files.createDirectory(p) }
            else if (!Files.isDirectory(p, NOFOLLOW_LINKS)) return false
        }
        return true
    }
}
