package io.github.keplersj.selkie

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/**
 * Deletes this file or directory tree, removing symbolic links without following them.
 *
 * Tests must clean up with this, not Kotlin's recursive delete, which walks into a link to a directory
 * and deletes what is there. Guest trees built by tests hold links such as `/proc/self/fd`, which
 * resolve on the machine that runs the tests. Best effort: what cannot be deleted is left behind.
 */
fun File.deleteTree() {
    val root = toPath()
    if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) return
    // walkFileTree does not follow links unless asked to.
    Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
        override fun visitFile(file: Path, attrs: BasicFileAttributes) = remove(file)
        override fun visitFileFailed(file: Path, exc: IOException) = remove(file)
        override fun postVisitDirectory(dir: Path, exc: IOException?) = remove(dir)

        private fun remove(path: Path): FileVisitResult {
            path.toFile().delete()
            return FileVisitResult.CONTINUE
        }
    })
}
