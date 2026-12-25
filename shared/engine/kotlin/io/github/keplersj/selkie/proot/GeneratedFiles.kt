package io.github.keplersj.selkie.proot

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFileAttributes
import java.nio.file.attribute.PosixFilePermissions

/**
 * Writes the files in `generated/` that are bound into the guest. In proot mode the guest can remove
 * one and leave anything at its path, a link to another of the app's files included, so nothing here
 * follows what it finds there: no write or permission change goes through a link.
 */
internal object GeneratedFiles {
    private val READABLE = PosixFilePermissions.fromString("rw-r--r--")

    /**
     * Puts a new readable file with [bytes] at [file], replacing whatever is there. It is made beside
     * [file], where the guest cannot reach it, and renamed over it: renaming replaces a link itself.
     */
    fun replace(file: File, bytes: ByteArray): File {
        val target = file.toPath()
        val temporary = Files.createTempFile(file.parentFile!!.toPath(), "new-", ".tmp")
        try {
            Files.write(temporary, bytes)
            // Set explicitly: Android's umask is 077.
            Files.setPosixFilePermissions(temporary, READABLE)
            if (Files.isDirectory(target, NOFOLLOW_LINKS)) deleteTree(target)
            Files.move(temporary, target, ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temporary)
        }
        return file
    }

    fun replace(file: File, text: String): File = replace(file, text.toByteArray())

    /**
     * As [replace], but keeps the same file when it is a readable one already: procps holds some open
     * and seeks back to 0, so a new file would leave it reading the old one.
     */
    fun update(file: File, text: String): File {
        val bytes = text.toByteArray()
        val readable = attributes(file)?.let { it.isRegularFile && it.permissions() == READABLE } == true
        return if (readable && rewrite(file, bytes)) file else replace(file, bytes)
    }

    /**
     * Rewrites [file] in place if it is a regular file, never making one or writing through a link.
     * Returns whether it did.
     */
    fun rewrite(file: File, bytes: ByteArray): Boolean {
        // Checked first, as opening a pipe would wait for a reader.
        if (attributes(file)?.isRegularFile != true) return false
        return try {
            FileChannel.open(file.toPath(), WRITE, NOFOLLOW_LINKS).use {
                val buffer = ByteBuffer.wrap(bytes)
                while (buffer.hasRemaining()) it.write(buffer)
                it.truncate(bytes.size.toLong())
            }
            true
        } catch (_: IOException) {
            false
        }
    }

    private fun attributes(file: File): PosixFileAttributes? = try {
        Files.readAttributes(file.toPath(), PosixFileAttributes::class.java, NOFOLLOW_LINKS)
    } catch (_: NoSuchFileException) {
        null
    }

    /** Removes a directory the guest left where a file belongs; links in it are removed, not followed. */
    private fun deleteTree(top: Path) {
        Files.walkFileTree(top, object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.delete(file)
                return FileVisitResult.CONTINUE
            }

            // A directory that cannot be listed can still be removed when empty.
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
}
