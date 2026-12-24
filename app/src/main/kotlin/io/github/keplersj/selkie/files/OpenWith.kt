package io.github.keplersj.selkie.files

import io.github.keplersj.selkie.engine.AppEntry
import java.io.File

/**
 * Opening one of Android's files with a Linux app (canvas: Phone-OpenWith): the file is copied into
 * the container's Downloads and the app is started with the copy. When the app closes and the copy
 * has changed, Selkie offers to save it over the Android file, if Android let Selkie write there.
 *
 * In root mode the copy belongs to the container's user: root puts it there, and reads it back
 * through the container ([readCommand]) into Selkie's cache to see whether it changed.
 */
object OpenWith {
    /** The folder of the home the copy goes in. */
    const val FOLDER = "Downloads"

    /** Whether [app] says it opens [mime], by its desktop entry's MimeType list. */
    fun opens(app: AppEntry, mime: String?): Boolean =
        app.available && !app.needsDesktop && mime != null && app.mimeTypes.any { it.equals(mime, ignoreCase = true) }

    /** The apps of a container that open [mime], by name. */
    fun apps(all: List<AppEntry>, mime: String?): List<AppEntry> = all.filter { opens(it, mime) }.sortedBy { it.name.lowercase() }

    /** Whether [app] can be started with several files at once, by the field code in its Exec line. */
    fun takesMany(app: AppEntry): Boolean = "%F" in app.exec || "%U" in app.exec

    /** The apps that open everything in [mimes] in one go, by name. */
    fun appsForAll(all: List<AppEntry>, mimes: List<String?>): List<AppEntry> =
        if (mimes.isEmpty()) emptyList()
        else all.filter { a -> mimes.distinct().all { opens(a, it) } && (mimes.size == 1 || takesMany(a)) }.sortedBy { it.name.lowercase() }

    /** [paths] as one line for a shell prompt: each quoted, nothing that would run or end the line. */
    fun promptLine(paths: List<String>): String =
        paths.filter { p -> p.none { it.isISOControl() } }.joinToString(" ") { "'" + it.replace("'", "'\\''") + "'" } + " "

    /** `~/.config/mimeapps.list` under [top], unless a link leads elsewhere or it is oddly large. */
    fun readDefaults(top: File): String? = runCatching {
        val f = File(top, ".config/mimeapps.list")
        f.takeIf { it.isFile && it.length() <= 256 * 1024 && it.canonicalFile == File(top.canonicalFile, ".config/mimeapps.list") }?.readText()
    }.getOrNull()

    /**
     * The image's own defaults under [rootfs]: a desktop's (`gnome-mimeapps.list`) before the plain list, as
     * the specification orders them. A file that is a link out of the image is not read.
     */
    fun imageDefaults(rootfs: File): List<String> = runCatching {
        val top = rootfs.canonicalPath + "/"
        File(rootfs, "usr/share/applications").listFiles { f -> f.name.endsWith("mimeapps.list") }.orEmpty()
            .sortedWith(compareBy({ it.name == "mimeapps.list" }, { it.name }))
            .filter { it.canonicalPath.startsWith(top) && it.isFile && it.length() <= 256 * 1024 }
            .map { it.readText() }
    }.getOrDefault(emptyList())

    /** The desktop file a person's own settings name for [mime] (`~/.config/mimeapps.list`), or null. */
    fun defaultApp(mimeapps: String?, mime: String?): String? {
        if (mimeapps == null || mime == null) return null
        var on = false
        for (line in mimeapps.lineSequence().take(5_000)) {
            val l = line.trim()
            if (l.startsWith("[")) on = l == "[Default Applications]"
            else if (on && l.substringBefore('=').trim().equals(mime, ignoreCase = true))
                return l.substringAfter('=', "").split(';').map { it.trim() }.firstOrNull { it.isNotEmpty() }
        }
        return null
    }

    /** `meeting-notes.md · 4 KB · from Files`, with what isn't known left out. */
    fun line(what: String, size: Long?, from: String?): String =
        listOfNotNull(what, size?.takeIf { it > 0 }?.let { io.github.keplersj.selkie.ui.formatBytes(it) }, from?.let { "from $it" }).joinToString(" · ")

    /** The name of the Android app that sent this, for the screen only: the sender chooses what it says. */
    fun sender(activity: android.app.Activity): String? = runCatching {
        val pkg = activity.referrer?.takeIf { it.scheme == "android-app" }?.host ?: return null
        val pm = activity.packageManager
        pm.getApplicationInfo(pkg, 0).loadLabel(pm).toString().filterNot { it.isISOControl() }.take(40)
    }.getOrNull()

    /** The bytes in [uris], or null when one of them doesn't say. */
    fun size(activity: android.app.Activity, uris: List<android.net.Uri>): Long? = runCatching {
        uris.sumOf { u ->
            activity.contentResolver.query(u, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
            } ?: return null
        }
    }.getOrNull()

    /**
     * The home folder as programs in the container see it, when [top] is one person's folder directly
     * under the container's `/home` ([homeDir] on disk). Null otherwise: Selkie then can't name the path.
     */
    fun guestHome(homeDir: File, top: File): String? =
        top.takeIf { it.parentFile == homeDir && HomeFiles.isShown(it.name) }?.let { "/home/${it.name}" }

    /** Where the copy [saved] is for the app: `/home/kepler/Downloads/notes.md`. */
    fun guestPath(guestHome: String, saved: File): String = "$guestHome/$FOLDER/${saved.name}"

    /**
     * Root mode: where the copy root made at [saved] is for the app, when it is in one person's folder
     * under the container's `/home` ([homeDir] on disk). Null otherwise.
     */
    fun guestPathOf(homeDir: File, saved: File, folder: String = FOLDER): String? {
        val rel = saved.relativeToOrNull(homeDir)?.path?.split(File.separatorChar) ?: return null
        if (rel.size != 3 || rel[1] != folder || rel.any { !HomeFiles.isShown(it) }) return null
        return "/home/" + rel.joinToString("/")
    }

    /** What a file holds, to tell later whether an app changed it: its SHA-256. Null when it can't be read. */
    fun fingerprint(file: File): String? = runCatching {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    }.getOrNull()

    /**
     * The copy at [path] if it may be sent back: a plain file inside [homeDir], reached through no
     * link, whose content is no longer what [before] says. A program in the container can swap the copy
     * for a link to something else of Selkie's, so nothing reached through one is sent.
     */
    fun changedCopy(homeDir: File, path: String?, before: String?): File? {
        if (path == null || before == null) return null
        val abs = File(path).absoluteFile.normalize()
        val rel = abs.relativeToOrNull(homeDir.absoluteFile.normalize())?.path ?: return null
        if (rel.isEmpty() || rel.split(File.separatorChar).contains("..")) return null
        val canon = runCatching { abs.canonicalFile }.getOrNull() ?: return null
        if (canon != runCatching { File(homeDir.canonicalFile, rel) }.getOrNull() || !canon.isFile) return null
        val now = fingerprint(canon) ?: return null
        return canon.takeIf { now != before }
    }

    /** What [readCommand] sends before the file, so nothing else on its output is taken for the file. */
    const val MARK = "selkie-copy\n"
    /** The most of a root-mode copy Selkie reads back: past this it isn't offered to Android. */
    const val MOST = 1L shl 30

    /**
     * Root mode: the command, run in the container, that sends the copy at [guestPath] to its output
     * after [MARK]. The copy is the container's users', not Selkie's, so root reads it, and from
     * inside the container: whatever a program there swapped the copy for, the command reaches only
     * what that container already could.
     */
    fun readCommand(guestPath: String): List<String> = listOf("/bin/sh", "-c", """
        [ -f "${'$'}1" ] && [ ! -L "${'$'}1" ] || exit 3
        printf 'selkie-copy\n'
        exec cat -- "${'$'}1"
    """.trimIndent(), "sh", guestPath)

    /**
     * Saves what [process] (a [readCommand]) sends to [to]. False, with nothing left at [to], when it
     * didn't start with [MARK], sent more than [most], or didn't end well.
     */
    fun readBack(process: Process, to: File, most: Long = MOST): Boolean {
        val said = kotlin.concurrent.thread(isDaemon = true) { runCatching { val e = process.errorStream; val b = ByteArray(4096); while (e.read(b) >= 0) { /* dropped */ } } }
        runCatching { process.outputStream.close() }
        val ok = runCatching {
            val input = process.inputStream
            val mark = MARK.toByteArray()
            val first = ByteArray(mark.size)
            var n = 0
            while (n < first.size) { val r = input.read(first, n, first.size - n); if (r < 0) break; n += r }
            if (n < first.size || !first.contentEquals(mark)) return@runCatching false
            var total = 0L
            to.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val r = input.read(buf)
                    if (r < 0) break
                    total += r
                    if (total > most) return@runCatching false
                    out.write(buf, 0, r)
                }
            }
            process.waitFor() == 0
        }.getOrDefault(false)
        if (!ok) { runCatching { process.destroy() }; to.delete() }
        said.join(1_000)
        return ok
    }

    /** Writes the copy over the Android file. Returns the bytes written. */
    fun sendBack(copy: File, out: java.io.OutputStream): Long = copy.inputStream().use { it.copyTo(out) }

    /** `text/markdown`, as a few words for the screen. */
    fun kind(mime: String?): String = when {
        mime == null || mime == "application/octet-stream" -> "this kind of file"
        else -> mime
    }
}
