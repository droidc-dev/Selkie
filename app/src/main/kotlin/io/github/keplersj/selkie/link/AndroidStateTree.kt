package io.github.keplersj.selkie.link

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermissions

/**
 * One container's `/run/android`: [root] is its host directory, inside the guest's writable `/run`.
 * The guest can remove anything here and leave a link in its place, so nothing is written through
 * what is found: a directory that is not a plain directory is removed and made again, and each file
 * is written beside its place and renamed over it, which replaces a link itself.
 *
 * While [share] is false the container gets the directory and nothing in it: see [AndroidState.groupShares].
 */
class AndroidStateTree(private val root: File, @Volatile var share: Boolean) {
    /** What the last [write] left, by path; null for a refused file. */
    private val written = HashMap<String, String?>()
    /** Which of [written] were left writable. */
    private val leftWritable = HashSet<String>()
    private var started = false

    /**
     * The files the container may write now ([AndroidState.writable]); the rest are read-only. A change
     * shows in the files' modes at the next [write].
     */
    @Volatile var writable: Set<String> = emptySet()

    /**
     * Files, and everything under them, that this container is not given although another is
     * ([StateAccess.withheld]): written as files that can't be read, as if Android had refused them.
     */
    @Volatile var withheld: Set<String> = emptySet()

    /** Directories this container is not shown at all: what is offered to one container only. */
    @Volatile var omitted: Set<String> = emptySet()

    private fun own(values: Map<String, String?>): Map<String, String?> {
        val keep = withheld
        val out = omitted
        if (keep.isEmpty() && out.isEmpty()) return values
        fun kept(path: String) = keep.any { path == it || path.startsWith("$it/") }
        fun left(path: String) = out.any { path == it || path.startsWith("$it/") }
        return values.filterKeys { !kept(it) && !left(it) } + keep.associateWith { null }
    }

    /**
     * Makes the tree hold exactly [values] (a null value is a file that can't be read) and
     * [AndroidState.README]. Files that still hold their value are left alone, so a watcher on one
     * only wakes when it changes.
     */
    @Synchronized
    fun write(values: Map<String, String?>) {
        val want = if (share) own(values) + (AndroidState.README to AndroidState.README_TEXT.trimEnd('\n')) else emptyMap()
        try {
            if (!started) {
                // Whatever an earlier run or the guest left: the tree starts from nothing.
                deleteTree(root.toPath())
                written.clear()
                started = true
            }
            val top = directory(root.toPath())
            for (gone in written.keys - want.keys) {
                val file = top.resolve(gone)
                Files.deleteIfExists(file)
                // Its directory goes with its last file; one that still holds something stays.
                if (file.parent != top) try { Files.delete(file.parent) } catch (_: IOException) {}
                written.remove(gone)
                leftWritable.remove(gone)
            }
            for ((name, value) in want) {
                require(isName(name)) { "not a state file: $name" }
                val file = top.resolve(name)
                val open = value != null && name in writable
                if (written.containsKey(name) && written[name] == value && (name in leftWritable) == open &&
                    Files.isRegularFile(file, NOFOLLOW_LINKS)) continue
                var dir = top
                for (part in name.split('/').dropLast(1)) dir = directory(dir.resolve(part))
                put(dir, file, value, open)
                written[name] = value
                if (open) leftWritable.add(name) else leftWritable.remove(name)
            }
        } catch (_: IOException) {
            // The next write starts over: half a tree would be read as the phone's state.
            started = false
        }
    }

    /**
     * What the container wrote into its writable files since the last look, by name. Each is put back to
     * the value Selkie last wrote, so a write that changes nothing (a word, a number out of range) simply
     * reverts, and one that works shows the phone's new value at the next [write].
     */
    @Synchronized
    fun takeWrites(): Map<String, String> {
        if (!started || !share) return emptyMap()
        val found = HashMap<String, String>()
        val top = root.toPath()
        for (name in leftWritable.toList()) {
            val was = written[name] ?: continue
            val file = top.resolve(name)
            try {
                // Never through a link, and never more than a number's worth: the guest owns this directory.
                if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) { put(file.parent, file, was, true); continue }
                if (Files.size(file) > MAX_WRITE_BYTES) { put(file.parent, file, was, true); found[name] = ""; continue }
                val now = String(Files.readAllBytes(file))
                if (now == was + "\n") continue
                found[name] = now
                put(file.parent, file, was, true)
            } catch (_: IOException) {
                started = false
            }
        }
        return found
    }

    /** Removes the tree, when the container's services stop. */
    @Synchronized
    fun remove() {
        runCatching { deleteTree(root.toPath()) }
        written.clear()
        leftWritable.clear()
        started = false
    }

    private fun put(dir: Path, file: Path, value: String?, open: Boolean = false) {
        val temporary = Files.createTempFile(dir, ".new-", ".tmp")
        try {
            if (value != null) Files.write(temporary, (value + "\n").toByteArray())
            // Set explicitly: Android's umask is 077. A refused file has no permission at all, so the
            // guest, which runs as the app's own uid, gets EACCES from the kernel.
            Files.setPosixFilePermissions(temporary, if (value == null) REFUSED else if (open) WRITABLE else READABLE)
            if (Files.isDirectory(file, NOFOLLOW_LINKS)) deleteTree(file)
            Files.move(temporary, file, ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    /** [path] as a plain directory the guest can list, whatever was there. */
    private fun directory(path: Path): Path {
        if (!Files.isDirectory(path, NOFOLLOW_LINKS)) {
            Files.deleteIfExists(path)
            Files.createDirectories(path)
        }
        Files.setPosixFilePermissions(path, LISTABLE)
        return path
    }

    private fun deleteTree(top: Path) {
        if (!Files.exists(top, NOFOLLOW_LINKS)) return
        Files.walkFileTree(top, object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.delete(file)
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                Files.delete(file)
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                if (exc != null) throw exc
                Files.delete(dir)
                return FileVisitResult.CONTINUE
            }
        })
    }

    companion object {
        private val READABLE = PosixFilePermissions.fromString("r--r--r--")
        private val REFUSED = PosixFilePermissions.fromString("---------")
        private val WRITABLE = PosixFilePermissions.fromString("rw-r--r--")
        private const val MAX_WRITE_BYTES = 64L
        private val LISTABLE = PosixFilePermissions.fromString("rwxr-xr-x")
        private val NAME = Regex("[a-z0-9_]+(/[a-z0-9_]+)?|${AndroidState.README}")

        /** A file directly in the tree or one directory down, in lowercase: nothing that climbs out. */
        fun isName(name: String): Boolean = NAME.matches(name)
    }
}
