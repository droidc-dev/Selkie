package io.github.keplersj.selkie.files

import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption

/**
 * Taking what another Android app shares into a container's home folder: copies, into the folder that
 * suits them. Nothing is opened or run. The folder is the container's, so the same care as
 * [HomeFiles] applies: no link is followed and no name leads out of it.
 */
object ShareIn {
    /** The home folder that suits what is shared: photos to Pictures, and Downloads for a mix or anything else. */
    fun folder(mimeTypes: List<String?>): String {
        val kinds = mimeTypes.map { it?.substringBefore('/') }.distinct()
        return when (kinds.singleOrNull()) {
            "image" -> "Pictures"
            "video" -> "Videos"
            "audio" -> "Music"
            else -> "Downloads"
        }
    }

    /** `3 photos`, `1 video`, `2 files`, by what they all are. */
    fun count(mimeTypes: List<String?>): String {
        val n = mimeTypes.size
        val noun = when (folder(mimeTypes)) {
            "Pictures" -> if (n == 1) "photo" else "photos"
            "Videos" -> if (n == 1) "video" else "videos"
            "Music" -> if (n == 1) "sound" else "sounds"
            else -> if (n == 1) "file" else "files"
        }
        return "$n $noun"
    }

    /** `Saved 3 photos to default's Pictures`, or what went wrong for the ones that didn't. */
    fun result(saved: Int, failed: Int, what: String, container: String, folder: String): String = when {
        failed == 0 -> "Saved $what to $container's $folder"
        saved == 0 -> "Couldn't save to $container's $folder"
        else -> "Saved $saved to $container's $folder. $failed couldn't be copied."
    }

    /** The name [wanted] becomes ([HomeFiles.freeName]'s cleaning), split where a number would go; null if unusable. */
    fun nameParts(wanted: String): Pair<String, String>? {
        // No line breaks either: the script answers a line for each file.
        val clean = wanted.ifBlank { "shared" }.replace('/', '_').filter { it >= ' ' && it != '\u007f' }.trim().trimStart('.').take(200)
        if (!HomeFiles.isShown(clean)) return null
        val dot = clean.lastIndexOf('.').takeIf { it > 0 } ?: return clean to ""
        return clean.substring(0, dot) to clean.substring(dot)
    }

    /**
     * Root mode's [save]: a shell script, for root, that copies each of [files] (a file of Selkie's and
     * the name to give it) into [folder] of the one person's home under [homeDir], owned like that home.
     * The container's files belong to its own users, so Selkie can't write them itself. Prints `saved`
     * and the new file's path for each file it copied ([runRoot] reads them). Nothing is followed through a link, and nothing is replaced.
     */
    fun rootScript(homeDir: File, folder: String, files: List<Pair<File, String>>): String? {
        if (!HomeFiles.isShown(folder)) return null
        val q = io.github.keplersj.selkie.engine.RootShell::quote
        val copies = files.mapNotNull { (src, name) -> nameParts(name)?.let { (stem, ext) -> "put ${q(src.path)} ${q(stem)} ${q(ext)}" } }
        return """
            |home=${q(homeDir.path)}
            |top=; n=0
            |for d in "${'$'}home"/*; do
            |  [ -d "${'$'}d" ] && [ ! -L "${'$'}d" ] || continue
            |  case "${'$'}{d##*/}" in .*) continue;; esac
            |  top=${'$'}d; n=${'$'}((n+1))
            |done
            |[ "${'$'}n" = 1 ] || exit 3
            |own=${'$'}(stat -c %u:%g "${'$'}top") || exit 3
            |dir="${'$'}top"/${q(folder)}
            |[ -L "${'$'}dir" ] && exit 4
            |if [ ! -e "${'$'}dir" ]; then mkdir "${'$'}dir" && chown "${'$'}own" "${'$'}dir" || exit 4; fi
            |[ -d "${'$'}dir" ] || exit 4
            |put() {
            |  t="${'$'}dir/${'$'}2${'$'}3"; i=1
            |  while [ -e "${'$'}t" ] || [ -L "${'$'}t" ]; do
            |    [ "${'$'}i" -gt 999 ] && return 1
            |    t="${'$'}dir/${'$'}2 (${'$'}i)${'$'}3"; i=${'$'}((i+1))
            |  done
            |  (set -C; cat "${'$'}1" > "${'$'}t") 2>/dev/null && chown "${'$'}own" "${'$'}t" && chmod 644 "${'$'}t" && printf 'saved %s\n' "${'$'}t"
            |}
            |${copies.joinToString("\n")}
            |exit 0
        """.trimMargin()
    }

    /** Runs [script] ([rootScript]) as root and returns the files it made. Blocking. */
    fun runRoot(su: String, script: String): List<File> = runCatching {
        val p = ProcessBuilder(io.github.keplersj.selkie.engine.RootShell.script(su, script)).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readLines()
        p.waitFor()
        saved(out)
    }.getOrDefault(emptyList())

    /** The files a run of [rootScript] says it made. */
    fun saved(lines: List<String>): List<File> = lines.filter { it.startsWith("saved /") }.map { File(it.removePrefix("saved ")) }

    /**
     * Copies [input] into [folder] of the home folder [top] as [name], or the next free name, and returns
     * the file. Null when the folder is a link or can't be made, or the name can't be used.
     */
    fun save(top: File, folder: String, name: String, input: InputStream): File? {
        if (!HomeFiles.isShown(folder)) return null
        val dir = File(top, folder)
        val p = dir.toPath()
        if (!Files.exists(p, NOFOLLOW_LINKS)) { if (!dir.mkdir()) return null }
        // Checked through HomeFiles so a planted link named Downloads is refused, not followed.
        if (HomeFiles.resolve(top, folder)?.isDirectory != true) return null
        val free = HomeFiles.freeName(dir, name.ifBlank { "shared" }) ?: HomeFiles.freeName(dir, "shared") ?: return null
        val out = File(dir, free)
        return try {
            // CREATE_NEW never writes through something already there, link or file.
            Files.newOutputStream(out.toPath(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use { input.copyTo(it) }
            out
        } catch (_: Exception) {
            runCatching { Files.deleteIfExists(out.toPath()) }
            null
        }
    }
}
