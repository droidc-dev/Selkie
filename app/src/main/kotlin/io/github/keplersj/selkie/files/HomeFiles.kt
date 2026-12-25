package io.github.keplersj.selkie.files

import io.github.keplersj.selkie.engine.EngineEnv
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

/**
 * The rules for showing a container's home folder in Android's Files app and in every app's open and
 * save chooser ([ContainerDocuments]). Only the home folder is offered: hidden files and the system
 * stay out. Whatever is in that folder was put there by programs in the container, so nothing in it
 * is trusted: a link is never followed, and no name can lead outside the folder.
 */
object HomeFiles {
    /** A document's id: the container, a colon, and the path under its home folder (`default:Documents/a.txt`). */
    data class Doc(val container: String, val path: String) {
        val id: String get() = "$container:$path"
        val name: String get() = path.substringAfterLast('/')
        val parent: Doc? get() = if (path.isEmpty()) null else Doc(container, path.substringBeforeLast('/', ""))
        fun child(name: String): Doc = Doc(container, if (path.isEmpty()) name else "$path/$name")
    }

    /** Null for anything that isn't a well-formed id: ids come back from other apps. */
    fun parse(id: String?): Doc? {
        val i = id?.indexOf(':') ?: return null
        if (i <= 0) return null
        val container = id.substring(0, i)
        val path = id.substring(i + 1)
        if (!EngineEnv.isValidContainerName(container)) return null
        if (path.isNotEmpty() && !path.split('/').all(::isShown)) return null
        return Doc(container, path)
    }

    /** A name Files shows and accepts: not hidden, not a way up, and one path segment. */
    fun isShown(name: String): Boolean =
        name.isNotEmpty() && name.length <= 255 && !name.startsWith('.') && '/' !in name && '\u0000' !in name

    /**
     * The folder offered for a container whose guest `/home` is [homeDir]: the one person's folder in it
     * when there is exactly one (the usual case), else `/home` itself. Null when there is none yet.
     */
    fun top(homeDir: File): File? {
        if (!isRealDir(homeDir)) return null
        val people = homeDir.listFiles().orEmpty().filter { isShown(it.name) && isRealDir(it) }
        return people.singleOrNull() ?: homeDir
    }

    /** Where droidc keeps a container's `/var` (droidc `layout.rs`). */
    fun varDir(droidcRoot: File, container: String): File =
        if (container == EngineEnv.DEFAULT_CONTAINER) File(droidcRoot, "var") else File(droidcRoot, "containers/$container/var")

    /** Where droidc keeps a container's `/home` (droidc `layout.rs`). */
    fun homeDir(droidcRoot: File, container: String): File =
        if (container == EngineEnv.DEFAULT_CONTAINER) File(droidcRoot, "home") else File(droidcRoot, "containers/$container/home")

    /**
     * The file for [path] under [top], or null if any step is hidden, missing, or a link. Checked
     * step by step without following links, so a link planted in the folder leads nowhere.
     */
    fun resolve(top: File, path: String): File? {
        var at = top
        if (!isRealDir(at)) return null
        if (path.isEmpty()) return at
        val steps = path.split('/')
        for ((i, step) in steps.withIndex()) {
            if (!isShown(step)) return null
            at = File(at, step)
            val p = at.toPath()
            if (!Files.exists(p, NOFOLLOW_LINKS) || Files.isSymbolicLink(p)) return null
            val last = i == steps.lastIndex
            if (!last && !Files.isDirectory(p, NOFOLLOW_LINKS)) return null
            if (last && !Files.isDirectory(p, NOFOLLOW_LINKS) && !Files.isRegularFile(p, NOFOLLOW_LINKS)) return null
        }
        return at
    }

    /** The names Files lists in [dir]: plain files and folders, folders first, no links, nothing hidden. */
    fun children(dir: File): List<File> = dir.listFiles().orEmpty()
        .filter { f ->
            val p = f.toPath()
            isShown(f.name) && !Files.isSymbolicLink(p) &&
                (Files.isDirectory(p, NOFOLLOW_LINKS) || Files.isRegularFile(p, NOFOLLOW_LINKS))
        }
        .sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }, { it.name }))

    /** A name for a new file in [dir] that takes nothing's place: `notes.txt`, then `notes (1).txt`. */
    fun freeName(dir: File, wanted: String): String? {
        val clean = wanted.replace('/', '_').replace("\u0000", "").trim().trimStart('.').take(200)
        if (!isShown(clean)) return null
        if (!Files.exists(File(dir, clean).toPath(), NOFOLLOW_LINKS)) return clean
        val dot = clean.lastIndexOf('.').takeIf { it > 0 }
        val stem = dot?.let { clean.substring(0, it) } ?: clean
        val ext = dot?.let { clean.substring(it) } ?: ""
        for (n in 1..999) {
            val name = "$stem ($n)$ext"
            if (!Files.exists(File(dir, name).toPath(), NOFOLLOW_LINKS)) return name
        }
        return null
    }

    /**
     * The files changed last under [top], newest first, as paths from it: what Files shows under Recent. Looks at
     * the folders it lists, a few levels down and at most [visit] entries, so a big source tree can't hold it up.
     */
    fun recent(top: File, most: Int = 40, visit: Int = 4000, depth: Int = 4): List<Pair<String, File>> {
        val found = mutableListOf<Pair<String, File>>()
        val folders = ArrayDeque(listOf(Triple("", top, 0)))
        var seen = 0
        while (folders.isNotEmpty() && seen < visit) {
            val (path, dir, level) = folders.removeFirst()
            for (f in children(dir)) {
                if (++seen > visit) break
                val at = if (path.isEmpty()) f.name else "$path/${f.name}"
                if (!f.isDirectory) found += at to f
                else if (level < depth) folders += Triple(at, f, level + 1)
            }
        }
        return found.map { it to it.second.lastModified() }.sortedByDescending { it.second }.take(most).map { it.first }
    }

    /**
     * Moves [f] to the Trash of the desktop whose home is [top], as its file manager does (freedesktop.org Trash 1.0),
     * noting that it was at [guestPath]. False, and nothing moved, when that home has no Trash: an image without a
     * file manager would only fill up with files nobody can see.
     */
    fun trash(top: File, f: File, guestPath: String, now: java.time.LocalDateTime = java.time.LocalDateTime.now()): Boolean {
        var bin = top
        for (step in listOf(".local", "share", "Trash")) { bin = File(bin, step); if (!isRealDir(bin)) return false }
        val files = File(bin, "files"); val info = File(bin, "info")
        if (!isRealDir(files) || !isRealDir(info)) return false
        val name = (0..999).map { if (it == 0) f.name else "${f.name}.$it" }.firstOrNull { n ->
            !Files.exists(File(files, n).toPath(), NOFOLLOW_LINKS) && !Files.exists(File(info, "$n.trashinfo").toPath(), NOFOLLOW_LINKS)
        } ?: return false
        val note = File(info, "$name.trashinfo")
        val path = guestPath.split('/').joinToString("/") { java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
        return try {
            Files.write(note.toPath(), "[Trash Info]\nPath=$path\nDeletionDate=${now.withNano(0).format(java.time.format.DateTimeFormatter.ISO_LOCAL_DATE_TIME)}\n"
                .toByteArray(), java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE)
            // A rename, so nothing is copied and what is inside moves as it is.
            f.renameTo(File(files, name)).also { if (!it) note.delete() }
        } catch (_: java.io.IOException) { false }
    }

    /** `Linux home folder · running` */
    fun summary(running: Boolean): String = "Linux home folder · " + if (running) "running" else "stopped"

    private fun isRealDir(f: File): Boolean = f.toPath().let { Files.isDirectory(it, NOFOLLOW_LINKS) && !Files.isSymbolicLink(it) }
}
