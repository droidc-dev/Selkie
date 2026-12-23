package io.github.keplersj.selkie.storage

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/** What one container takes: what the user put in it, and the image's own files. */
data class ContainerUse(
    val name: String,
    /** Its home folder and `/var`. */
    val yourFiles: Long,
    /** Its deployments: the running version and the one kept to go back to. */
    val system: Long,
    /** How many versions it holds. */
    val versions: Int,
) {
    val total: Long get() = yourFiles + system
}

/** Where Selkie's storage goes, for the screen Android opens in place of "Clear storage". */
data class StorageUse(
    val containers: List<ContainerUse>,
    /** Downloaded image layers droidc keeps, which `droidc gc` trims to what containers use. */
    val downloads: Long,
    /** Files several names in an image share: proot keeps each once, outside the containers. */
    val linked: Long,
)

/**
 * Measures droidc's state on disk by its layout (droidc `layout.rs`): the default container's
 * `deployments`, `var` and `home` sit in the root, every other container's under `containers/<name>`,
 * and `blobs` holds the downloads for all of them.
 */
object StorageUsage {
    const val DEFAULT_CONTAINER = "default"

    fun measure(droidcRoot: File, linkedDir: File?): StorageUse {
        val named = File(droidcRoot, "containers").listFiles { f -> f.isDirectory }.orEmpty()
            .filter { it.name != DEFAULT_CONTAINER }.sortedBy { it.name }
        val default = droidcRoot.takeIf { File(it, "deployments").list().orEmpty().isNotEmpty() || isLink(File(it, "current")) }
        val dirs = listOfNotNull(default?.let { DEFAULT_CONTAINER to it }) + named.map { it.name to it }
        return StorageUse(
            containers = dirs.map { (name, dir) ->
                ContainerUse(
                    name = name,
                    yourFiles = bytes(File(dir, "home")) + bytes(File(dir, "var")),
                    system = bytes(File(dir, "deployments")) + bytes(File(dir, "staging")),
                    versions = File(dir, "deployments").listFiles { f -> f.isDirectory }.orEmpty().size,
                )
            },
            downloads = bytes(File(droidcRoot, "blobs")),
            linked = linkedDir?.let(::bytes) ?: 0,
        )
    }

    private fun isLink(f: File) = Files.isSymbolicLink(f.toPath())

    /** The bytes of every file under [dir]. Links are counted as links, never followed out of the tree. */
    fun bytes(dir: File): Long {
        val top = dir.toPath()
        if (!Files.exists(top, NOFOLLOW_LINKS)) return 0
        var total = 0L
        try {
            Files.walkFileTree(top, object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (attrs.isRegularFile) total += attrs.size()
                    return FileVisitResult.CONTINUE
                }

                // A directory the app can't list (an image's 0700 one) is skipped, not fatal.
                override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult = FileVisitResult.CONTINUE
                override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult = FileVisitResult.CONTINUE
            })
        } catch (_: IOException) {
            // What was counted so far still tells the user more than nothing.
        }
        return total
    }
}
