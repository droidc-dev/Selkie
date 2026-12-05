package io.github.keplersj.selkie.proot

import io.github.keplersj.selkie.engine.EngineEnv
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.SimpleFileVisitor
import java.nio.file.FileVisitResult
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermissions

/** Disk-backed equivalents of tmpfs, emptied only before a container's first process. */
object GuestRuntime {
    /**
     * The caller serializes this with keeper creation. Even without a tracked keeper, an old proot
     * may still be exiting or have survived the app: its /run bind identifies this container.
     */
    fun clearForBoot(env: EngineEnv, servicesRunning: Boolean, proc: File = File("/proc")): Boolean {
        if (servicesRunning || hasProot(env, proc)) return false
        for (dir in listOf(env.guestRun, env.guestTmp, env.guestShm, env.guestDev)) {
            val path = dir.toPath()
            if (!Files.exists(path, NOFOLLOW_LINKS)) continue
            // walkFileTree does not follow symlinks, including a replaced top-level mount point.
            Files.walkFileTree(path, object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwx------"))
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, exc: java.io.IOException): FileVisitResult {
                    if (!Files.isDirectory(file, NOFOLLOW_LINKS)) throw exc
                    // An unreadable directory fails before preVisitDirectory can repair it.
                    Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"))
                    Files.walkFileTree(file, this)
                    return FileVisitResult.CONTINUE
                }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    Files.delete(file)
                    return FileVisitResult.CONTINUE
                }

                override fun postVisitDirectory(dir: Path, exc: java.io.IOException?): FileVisitResult {
                    if (exc != null) throw exc
                    Files.delete(dir)
                    return FileVisitResult.CONTINUE
                }
            })
        }
        return true
    }

    private fun hasProot(env: EngineEnv, proc: File): Boolean {
        val processes = proc.listFiles() ?: return true
        for (process in processes) {
            if (process.name.toIntOrNull() == null) continue
            try {
                // Other Android uids cannot be this container; their cmdlines are usually hidden.
                if (Files.getAttribute(process.toPath(), "unix:uid") != env.uid) continue
                val args = File(process, "cmdline").readText().split('\u0000')
                if ("${env.guestRun.path}:/run" in args) return true
            } catch (_: NoSuchFileException) {
                // The process exited between listing /proc and reading it.
            } catch (_: java.io.FileNotFoundException) {
                if (process.exists()) return true
            } catch (_: Exception) {
                // If an app-owned process cannot be inspected, do not risk its runtime files.
                return true
            }
        }
        return false
    }
}
