package io.github.keplersj.selkie.transfer

import io.github.keplersj.selkie.engine.EngineEnv
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermission

/**
 * A container's backup: one tar file a person keeps outside Selkie. It holds the container's `/home`
 * and a note of its name and image, and `/var` too if the person asked for the system's changes. Not
 * the image, which is downloaded and checked again; and nothing about trust, root mode or what Android
 * allowed.
 *
 * A backup file comes from outside, so restoring trusts nothing in it: no name leaves the home folder,
 * and nothing is written through a link, whether the archive made it or the container did.
 */
object ContainerBackup {
    const val NOTE = "selkie-backup.json"
    const val PREFIX = "home/"
    /** The container's `/var`: what was changed in the system outside the home folder. Only when asked for. */
    const val SYSTEM_PREFIX = "var/"
    const val VERSION = 1

    @Serializable
    data class Note(val version: Int = VERSION, val container: String = "", val image: String = "", val created: String = "",
                    /** Whether the file also holds `/var`. */
                    val system: Boolean = false,
                    /** Whether the files carry their owners: a root-mode container's backup ([RootBackup]). */
                    val owners: Boolean = false,
                    /** Who had signed the image, for the person to compare. The image is checked again regardless. */
                    val signer: String? = null,
                    /** The sessions chosen for the container; given back only where nothing was chosen. */
                    val choices: ContainerChoices? = null)

    data class Saved(val files: Int, val skipped: Int)
    /** [leftOut] counts the system's files in a backup that were not asked for at restore. */
    data class Restored(val files: Int, val refused: Int, val leftOut: Int = 0)

    private val json = Json { ignoreUnknownKeys = true }

    /** `default.selkie-backup.tar` */
    fun fileName(container: String): String = "$container.selkie-backup.tar"

    /** The note, if it names a container and an image Selkie could make: it came from outside. */
    fun parseNote(text: String): Note? = runCatching { json.decodeFromString<Note>(text) }.getOrNull()
        ?.takeIf { it.version == VERSION && EngineEnv.isValidContainerName(it.container) && ContainerMemo.isImageRef(it.image) }
        // Extras that Selkie couldn't have written are dropped, not the backup.
        ?.let { n -> n.copy(signer = n.signer?.filter { !it.isISOControl() }?.take(120), choices = n.choices?.takeIf { it.valid() }) }

    /**
     * Writes [note] and everything under [home] to [out], and under [system] (the container's `/var`)
     * when it is given. A file that can't be read is skipped and counted.
     */
    fun save(home: File, note: Note, out: OutputStream, system: File? = null): Saved {
        @Suppress("NAME_SHADOWING") val note = note.copy(system = system != null)
        val tar = Tar.Writer(out)
        putNote(tar, note)
        var files = 0
        var skipped = 0
        fun walk(dir: File, rel: String) {
            for (f in dir.listFiles().orEmpty().sortedBy { it.name }) {
                val p = f.toPath()
                val name = "$rel${f.name}"
                val mtime = runCatching { Files.getLastModifiedTime(p, NOFOLLOW_LINKS).toMillis() / 1000 }.getOrDefault(0)
                when {
                    Files.isSymbolicLink(p) -> runCatching {
                        tar.put(Tar.Entry(name, Tar.Kind.Link, 0x1ff, mtime = mtime, target = Files.readSymbolicLink(p).toString())); files++
                    }.onFailure { if (it is IOException && it !is java.nio.file.FileSystemException) throw it else skipped++ }
                    Files.isDirectory(p, NOFOLLOW_LINKS) -> { tar.put(Tar.Entry(name, Tar.Kind.Dir, mode(p), mtime = mtime)); walk(f, "$name/") }
                    Files.isRegularFile(p, NOFOLLOW_LINKS) -> {
                        val input = runCatching { Files.newInputStream(p, NOFOLLOW_LINKS) }.getOrNull()
                        if (input == null) skipped++
                        else input.use { tar.put(Tar.Entry(name, Tar.Kind.File, mode(p), Files.size(p), mtime), it); files++ }
                    }
                    // Sockets and pipes are a running program's, not something to keep.
                    else -> skipped++
                }
            }
        }
        if (Files.isDirectory(home.toPath(), NOFOLLOW_LINKS)) walk(home, PREFIX)
        if (system != null && Files.isDirectory(system.toPath(), NOFOLLOW_LINKS)) walk(system, SYSTEM_PREFIX)
        tar.finish()
        return Saved(files, skipped)
    }

    /** [note] as a backup's first entry. */
    internal fun putNote(tar: Tar.Writer, note: Note) {
        val text = json.encodeToString(Note.serializer(), note).toByteArray()
        tar.put(Tar.Entry(NOTE, Tar.Kind.File, 0x1a4, text.size.toLong(), System.currentTimeMillis() / 1000), text.inputStream())
    }

    /** The note at the start of a backup, or null if [input] isn't one. Reads no further. */
    fun readNote(input: InputStream): Note? = runCatching {
        val tar = Tar.Reader(input)
        val first = tar.next() ?: return null
        if (first.name != NOTE || first.kind != Tar.Kind.File || first.size > 64 * 1024) return null
        parseNote(String(readAll(tar)))
    }.getOrNull()

    /**
     * Unpacks a backup's `home/` into [home]. A file in the backup replaces one of the same name; files
     * only in the container are left. Entries that would leave the folder or pass through a link are
     * refused and counted. A backup's `var/` goes into [system] by the same rules when it is given;
     * otherwise it is left out and counted.
     */
    fun restore(input: InputStream, home: File, system: File? = null): Restored {
        val tar = Tar.Reader(input)
        val homeTop = home.toPath()
        if (Files.isSymbolicLink(homeTop)) throw IOException("the home folder is a link")
        Files.createDirectories(homeTop)
        val systemTop = system?.toPath()?.also {
            if (Files.isSymbolicLink(it)) throw IOException("the system folder is a link")
            Files.createDirectories(it)
        }
        var files = 0
        var refused = 0
        var leftOut = 0
        val buf = ByteArray(64 * 1024)
        while (true) {
            val e = tar.next() ?: break
            if (e.name == NOTE) continue
            // Another tar lists the two folders themselves; they are already there.
            if (e.kind == Tar.Kind.Dir && (e.name + "/" == PREFIX || e.name + "/" == SYSTEM_PREFIX)) continue
            val inSystem = e.name.startsWith(SYSTEM_PREFIX)
            if (inSystem && systemTop == null) { leftOut++; continue }
            if (!inSystem && !e.name.startsWith(PREFIX)) { refused++; continue }
            val top = if (inSystem) systemTop!! else homeTop
            val steps = e.name.removePrefix(if (inSystem) SYSTEM_PREFIX else PREFIX).split('/')
            if (steps.any { it.isEmpty() || it == "." || it == ".." || '\u0000' in it }) { refused++; continue }
            val parent = parentOf(top, steps.dropLast(1))
            if (parent == null) { refused++; continue }
            val target = parent.resolve(steps.last())
            try {
                when (e.kind) {
                    Tar.Kind.Dir -> {
                        if (Files.isSymbolicLink(target) || (Files.exists(target, NOFOLLOW_LINKS) && !Files.isDirectory(target, NOFOLLOW_LINKS)))
                            Files.delete(target)
                        if (!Files.exists(target, NOFOLLOW_LINKS)) Files.createDirectory(target)
                        // Always enterable by Selkie, or nothing could be put inside.
                        setMode(target, e.mode or 0x1c0)
                    }
                    Tar.Kind.Link -> { replace(target); Files.createSymbolicLink(target, java.nio.file.Paths.get(e.target)) }
                    Tar.Kind.File -> {
                        replace(target)
                        Files.newOutputStream(target, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use { out ->
                            while (true) { val n = tar.read(buf); if (n < 0) break; out.write(buf, 0, n) }
                        }
                        setMode(target, e.mode)
                        runCatching { Files.setLastModifiedTime(target, java.nio.file.attribute.FileTime.fromMillis(e.mtime * 1000)) }
                    }
                }
                files++
            } catch (_: java.nio.file.FileSystemException) {
                refused++
            }
        }
        return Restored(files, refused, leftOut)
    }

    /** The folder for [steps] under [top], made if missing; null if any step is a link or not a folder. */
    private fun parentOf(top: Path, steps: List<String>): Path? {
        var at = top
        for (s in steps) {
            at = at.resolve(s)
            if (Files.isSymbolicLink(at)) return null
            if (!Files.exists(at, NOFOLLOW_LINKS)) runCatching { Files.createDirectory(at) }.getOrElse { return null }
            else if (!Files.isDirectory(at, NOFOLLOW_LINKS)) return null
        }
        return at
    }

    /** Removes what is at [target] so a new file or link takes its place; a folder there is left, and the write then fails. */
    private fun replace(target: Path) {
        if (Files.isSymbolicLink(target) || Files.isRegularFile(target, NOFOLLOW_LINKS)) Files.delete(target)
    }

    private fun readAll(tar: Tar.Reader): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) { val n = tar.read(buf); if (n < 0) break; out.write(buf, 0, n) }
        return out.toByteArray()
    }

    private val BITS = listOf(
        0x100 to PosixFilePermission.OWNER_READ, 0x80 to PosixFilePermission.OWNER_WRITE, 0x40 to PosixFilePermission.OWNER_EXECUTE,
        0x20 to PosixFilePermission.GROUP_READ, 0x10 to PosixFilePermission.GROUP_WRITE, 0x8 to PosixFilePermission.GROUP_EXECUTE,
        0x4 to PosixFilePermission.OTHERS_READ, 0x2 to PosixFilePermission.OTHERS_WRITE, 0x1 to PosixFilePermission.OTHERS_EXECUTE)

    private fun mode(p: Path): Int = runCatching {
        val perms = Files.getPosixFilePermissions(p, NOFOLLOW_LINKS)
        BITS.filter { it.second in perms }.sumOf { it.first }
    }.getOrDefault(0x1a4)

    private fun setMode(p: Path, mode: Int) {
        runCatching { Files.setPosixFilePermissions(p, BITS.filter { mode and it.first != 0 }.map { it.second }.toSet()) }
    }
}
