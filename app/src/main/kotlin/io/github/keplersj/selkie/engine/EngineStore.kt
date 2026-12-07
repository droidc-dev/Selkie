package io.github.keplersj.selkie.engine

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.BasicFileAttributes

/**
 * Downloaded engines under `filesDir/engines`: one sealed directory per index digest, and small files
 * naming the active engine (`current`), one verified but not yet activated (`pending`), the digests
 * that failed (`bad`) and each staged engine's signed version (`versions`).
 */
class EngineStore(private val root: File) {
    fun dirFor(digest: String): File {
        validate(digest)
        return File(root, digest.replace(':', '-'))
    }

    fun seal(digest: String) = sealDirectory(dirFor(digest).toPath())

    internal fun sealDirectory(dir: Path) {
        if (!Files.isDirectory(dir, NOFOLLOW_LINKS)) throw IOException("Not an engine directory: $dir")
        Files.walkFileTree(dir, object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (!attrs.isSymbolicLink) makeReadOnly(file)
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                if (exc != null) throw exc
                makeReadOnly(dir)
                return FileVisitResult.CONTINUE
            }
        })
    }

    fun current(): String? = lines("current").singleOrNull()?.takeIf { DIGEST.matches(it) }

    fun setCurrent(digest: String?) {
        if (digest == null) {
            Files.deleteIfExists(File(root, "current").toPath())
        } else {
            validate(digest)
            writeAtomically("current", "$digest\n")
        }
    }

    /** A staged engine waiting for no session to run before it becomes [current]. */
    fun pending(): String? = lines("pending").singleOrNull()?.takeIf { DIGEST.matches(it) }

    fun setPending(digest: String?) {
        if (digest == null) {
            Files.deleteIfExists(File(root, "pending").toPath())
        } else {
            validate(digest)
            writeAtomically("pending", "$digest\n")
        }
    }

    /**
     * Never used again; stops being [current] or [pending] at once, so the bundled engine takes over.
     * [reason] and the engine's recorded version are kept (apart from `bad`, whose format stays one digest
     * per line) so Settings can say what failed.
     */
    fun markBad(digest: String, reason: String? = null) {
        validate(digest)
        val version = versionOf(digest)
        val bad = lines("bad").filter { DIGEST.matches(it) }.toMutableSet()
        bad.add(digest)
        writeAtomically("bad", bad.joinToString(separator = "\n", postfix = "\n"))
        if (reason != null || version != null) {
            val others = lines("bad-info").filter { it.substringBefore(' ') != digest }
            writeAtomically("bad-info",
                (others + "$digest ${version ?: "-"} ${oneLine(reason ?: "")}").joinToString(separator = "\n", postfix = "\n"))
        }
        if (current() == digest) setCurrent(null)
        if (pending() == digest) setPending(null)
    }

    /** An engine that was marked bad. [version] and [reason] are null for one marked before they were kept. */
    data class BadEngine(val digest: String, val version: String?, val reason: String?)

    /** Every engine marked bad, in the order they were marked. */
    fun badEngines(): List<BadEngine> {
        val info = lines("bad-info").mapNotNull { line ->
            val parts = line.split(' ', limit = 3)
            if (parts.size < 3 || !DIGEST.matches(parts[0])) null else parts[0] to parts
        }.toMap()
        return lines("bad").filter { DIGEST.matches(it) }.distinct().map { digest ->
            val parts = info[digest]
            BadEngine(
                digest,
                parts?.get(1)?.takeIf { it != "-" && VERSION.matches(it) },
                parts?.get(2)?.takeIf { it.isNotBlank() },
            )
        }
    }

    /** The signed `org.opencontainers.image.version` [digest] was staged with, if recorded. */
    fun versionOf(digest: String): String? {
        validate(digest)
        return lines("versions").firstNotNullOfOrNull { line ->
            line.split(' ').takeIf { it.size == 2 && it[0] == digest && VERSION.matches(it[1]) }?.get(1)
        }
    }

    fun recordVersion(digest: String, version: String) {
        validate(digest)
        require(VERSION.matches(version)) { "Invalid engine version: $version" }
        val kept = lines("versions").filter { line ->
            line.split(' ').let { it.size == 2 && DIGEST.matches(it[0]) && it[0] != digest && dirFor(it[0]).exists() }
        }
        writeAtomically("versions", (kept + "$digest $version").joinToString(separator = "\n", postfix = "\n"))
    }

    /** Forgets every recorded version, so each engine must be pulled and checked again. */
    fun clearVersions() {
        Files.deleteIfExists(File(root, "versions").toPath())
        Files.deleteIfExists(File(root, "revisions").toPath())
    }

    /** The signed `org.opencontainers.image.revision` [digest] was staged with, if recorded. */
    fun revisionOf(digest: String): String? {
        validate(digest)
        return lines("revisions").firstNotNullOfOrNull { line ->
            line.split(' ').takeIf { it.size == 2 && it[0] == digest && REVISION.matches(it[1]) }?.get(1)
        }
    }

    fun recordRevision(digest: String, revision: String) {
        validate(digest)
        require(REVISION.matches(revision)) { "Invalid engine revision: $revision" }
        val kept = lines("revisions").filter { line ->
            line.split(' ').let { it.size == 2 && DIGEST.matches(it[0]) && it[0] != digest && dirFor(it[0]).exists() }
        }
        writeAtomically("revisions", (kept + "$digest $revision").joinToString(separator = "\n", postfix = "\n"))
    }

    /** How a check for a newer engine ended. */
    enum class CheckKind { UP_TO_DATE, STAGED, REJECTED, FAILED }

    /** The last check for a newer engine: when ([at], epoch ms), how it ended, and the version or reason. */
    data class CheckRecord(val at: Long, val kind: CheckKind, val detail: String)

    fun lastCheck(): CheckRecord? {
        val parts = lines("check").singleOrNull()?.split(' ', limit = 3) ?: return null
        if (parts.size < 3) return null
        val at = parts[0].toLongOrNull()?.takeIf { it >= 0 } ?: return null
        val kind = CheckKind.entries.firstOrNull { it.name == parts[1] } ?: return null
        return CheckRecord(at, kind, parts[2])
    }

    fun recordCheck(at: Long, kind: CheckKind, detail: String) {
        require(at >= 0) { "Invalid check time: $at" }
        writeAtomically("check", "$at ${kind.name} ${oneLine(detail)}\n")
    }

    fun clearCheck() {
        Files.deleteIfExists(File(root, "check").toPath())
    }

    /** The build of the app that accepted the downloaded engines (see [EngineUpdater.BundledEngine.stamp]). */
    fun appStamp(): String? = lines("app").singleOrNull()

    fun setAppStamp(stamp: String) {
        require(stamp.isNotEmpty() && '\n' !in stamp) { "Invalid app stamp" }
        writeAtomically("app", "$stamp\n")
    }

    /**
     * The directory of [digest] if it is a real directory (not a link) holding every engine file as a
     * regular file; null otherwise.
     */
    fun engineDir(digest: String): File? {
        val dir = dirFor(digest)
        if (!Files.isDirectory(dir.toPath(), NOFOLLOW_LINKS)) return null
        return dir.takeIf { d -> EngineArtifact.REQUIRED_FILES.all { Files.isRegularFile(File(d, it).toPath(), NOFOLLOW_LINKS) } }
    }

    /** The digest a directory from [dirFor] belongs to, or null for any other path. */
    fun digestOfDir(dir: File): String? =
        dir.name.replaceFirst("sha256-", "sha256:").takeIf { DIGEST.matches(it) && dirFor(it) == dir }

    fun isBad(digest: String): Boolean {
        validate(digest)
        return digest in lines("bad")
    }

    fun prune(keep: Set<String>) {
        keep.forEach(::validate)
        val retained = keep + listOfNotNull(current())
        for (dir in root.listFiles().orEmpty()) {
            val digest = dir.name.replaceFirst("sha256-", "sha256:")
            if (!DIGEST.matches(digest) || digest in retained ||
                !Files.isDirectory(dir.toPath(), NOFOLLOW_LINKS)) continue
            deleteTree(dir.toPath())
        }
    }

    /** Removes one engine directory, for instance a staged one that has no recorded version. */
    fun remove(digest: String) {
        val dir = dirFor(digest).toPath()
        if (Files.isDirectory(dir, NOFOLLOW_LINKS)) deleteTree(dir) else Files.deleteIfExists(dir)
    }

    /** Removes what an interrupted pull left: Selkie's `.pull-*` staging and droidc's own partial directory. */
    fun removeLeftovers() {
        for (f in root.listFiles().orEmpty()) {
            if (!f.name.startsWith(".pull-") && !f.name.startsWith(".droidc-artifact.partial-")) continue
            if (Files.isDirectory(f.toPath(), NOFOLLOW_LINKS)) deleteTree(f.toPath()) else Files.deleteIfExists(f.toPath())
        }
    }

    private fun deleteTree(top: Path) {
        Files.walkFileTree(top, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                makeWritable(dir)
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (!attrs.isSymbolicLink) makeWritable(file)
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

    private fun lines(name: String): List<String> = try {
        Files.newInputStream(File(root, name).toPath()).bufferedReader().use { it.readLines() }
    } catch (_: NoSuchFileException) {
        emptyList()
    }

    private fun writeAtomically(name: String, text: String) {
        Files.createDirectories(root.toPath())
        val temp = Files.createTempFile(root.toPath(), ".$name-", ".tmp")
        try {
            temp.toFile().writeText(text)
            Files.move(temp, File(root, name).toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    /** One line, so a multi-line message from droidc fits a line-per-record file; capped so a file stays small. */
    private fun oneLine(text: String): String =
        text.replace(Regex("\\s+"), " ").trim().take(MAX_TEXT)

    private fun validate(digest: String) {
        require(DIGEST.matches(digest)) { "Invalid engine digest: $digest" }
    }

    private fun makeReadOnly(path: Path) {
        if (!path.toFile().setWritable(false, false)) throw IOException("Cannot seal $path")
    }

    private fun makeWritable(path: Path) {
        if (!path.toFile().setWritable(true)) throw IOException("Cannot make writable: $path")
    }

    companion object {
        private val DIGEST = Regex("sha256:[0-9a-f]{64}")
        private val VERSION = Regex("[0-9A-Za-z.+-]{1,256}")
        private val REVISION = Regex("[0-9A-Za-z]{7,64}")
        private const val MAX_TEXT = 300
    }
}
