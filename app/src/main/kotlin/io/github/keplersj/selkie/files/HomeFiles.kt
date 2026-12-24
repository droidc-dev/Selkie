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

    /** `Linux home folder · running` */
    fun summary(running: Boolean): String = "Linux home folder · " + if (running) "running" else "stopped"

    private fun isRealDir(f: File): Boolean = f.toPath().let { Files.isDirectory(it, NOFOLLOW_LINKS) && !Files.isSymbolicLink(it) }
}
