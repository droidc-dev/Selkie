package io.github.keplersj.selkie.engine

import android.graphics.fonts.SystemFonts
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.IOException

private val updatedFontsDir = File("/data/fonts/files")

private fun File.isUpdatedEmojiFont(): Boolean =
    isAbsolute && name == "NotoColorEmoji.ttf" && ':' !in path && '\u0000' !in path &&
        parentFile?.parentFile == updatedFontsDir

internal fun selectUpdatedEmojiFont(files: Sequence<File?>, protect: (File) -> File?): File? =
    files.filterNotNull().filter { it.isUpdatedEmojiFont() }
        .mapNotNull(protect).firstOrNull { it.isUpdatedEmojiFont() }

/** Android can supply the exact path even though the app can't list the update directory. */
internal fun updatedAndroidEmojiFont(): File? {
    val fonts = try {
        SystemFonts.getAvailableFonts()
    } catch (_: RuntimeException) {
        return null
    }
    return selectUpdatedEmojiFont(fonts.asSequence().map { it.file }, ::protectedFont)
}

/** Mirror droidc's protected_font checks; droidc still validates the path and deployment itself. */
private fun protectedFont(file: File): File? = try {
    val path = file.canonicalFile
    val stat = Os.stat(path.path)
    val uid = Os.geteuid()
    if (uid != Os.getuid() || Os.getegid() != Os.getgid() ||
        !OsConstants.S_ISREG(stat.st_mode) || stat.st_uid == uid ||
        stat.st_mode and (OsConstants.S_IWGRP or OsConstants.S_IWOTH) != 0 ||
        !path.isUpdatedEmojiFont() ||
        generateSequence(path.parentFile) { it.parentFile }.any { !writeDenied(it) }
    ) null else {
        Os.close(Os.open(path.path, OsConstants.O_RDONLY or OsConstants.O_CLOEXEC, 0))
        val writableFd = try {
            Os.open(path.path, OsConstants.O_WRONLY or OsConstants.O_CLOEXEC, 0)
        } catch (_: ErrnoException) {
            null
        }
        if (writableFd == null) path else {
            Os.close(writableFd)
            null
        }
    }
} catch (_: ErrnoException) {
    null
} catch (_: IOException) {
    null
} catch (_: SecurityException) {
    null
}

private fun writeDenied(directory: File): Boolean = try {
    !Os.access(directory.path, OsConstants.W_OK)
} catch (e: ErrnoException) {
    e.errno == OsConstants.EACCES || e.errno == OsConstants.EROFS
}
