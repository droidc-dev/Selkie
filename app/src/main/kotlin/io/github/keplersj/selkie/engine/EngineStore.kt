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

    fun markBad(digest: String) {
        validate(digest)
        val bad = lines("bad").filter { DIGEST.matches(it) }.toMutableSet()
        bad.add(digest)
        writeAtomically("bad", bad.joinToString(separator = "\n", postfix = "\n"))
        if (current() == digest) setCurrent(null)
    }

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
            Files.walkFileTree(dir.toPath(), object : SimpleFileVisitor<Path>() {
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
    }
}
