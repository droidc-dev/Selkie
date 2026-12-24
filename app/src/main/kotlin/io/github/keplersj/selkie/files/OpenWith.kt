package io.github.keplersj.selkie.files

import io.github.keplersj.selkie.engine.AppEntry
import java.io.File

/**
 * Opening one of Android's files with a Linux app (canvas: Phone-OpenWith): the file is copied into
 * the container's Downloads and the app is started with the copy. When the app closes and the copy
 * has changed, Selkie offers to save it over the Android file, if Android let Selkie write there.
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

    /** Writes the copy over the Android file. Returns the bytes written. */
    fun sendBack(copy: File, out: java.io.OutputStream): Long = copy.inputStream().use { it.copyTo(out) }

    /** `text/markdown`, as a few words for the screen. */
    fun kind(mime: String?): String = when {
        mime == null || mime == "application/octet-stream" -> "this kind of file"
        else -> mime
    }
}
