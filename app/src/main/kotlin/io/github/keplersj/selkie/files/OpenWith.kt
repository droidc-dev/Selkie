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
    fun guestPathOf(homeDir: File, saved: File): String? {
        val rel = saved.relativeToOrNull(homeDir)?.path?.split(File.separatorChar) ?: return null
        if (rel.size != 3 || rel[1] != FOLDER || rel.any { !HomeFiles.isShown(it) }) return null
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
