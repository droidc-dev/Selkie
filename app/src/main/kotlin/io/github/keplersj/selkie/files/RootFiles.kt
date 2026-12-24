package io.github.keplersj.selkie.files

import io.github.keplersj.selkie.engine.RootShell
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * A root-mode container's home folder for [ContainerDocuments]. Its files belong to the container's
 * users, so every step is a short script run by root, built here so it can be tested with a plain
 * shell. The rules are [HomeFiles]': the home folder only, nothing hidden, no link followed.
 *
 * Root follows a link wherever it leads, and a program in the container can swap a folder for one
 * while a script runs. So a script never trusts a path: it changes into the folder and checks where
 * it ended up, and it opens a file before checking that what it opened is the plain file of that
 * name. A file is carried through Selkie's cache: root copies it out to be read, and back in when
 * the app that wrote it closes it.
 */
object RootFiles {
    /** The folder isn't there, or isn't a folder of this home. */
    const val NO_FOLDER = 3
    /** Not a plain file, or something else took the name. */
    const val NOT_A_FILE = 4
    /** No name was free, or the name is taken. */
    const val NO_NAME = 5
    const val FAILED = 6

    /** First line of a listing, so an empty folder isn't mistaken for a script that didn't run. */
    const val LISTING = "selkie-listing"
    private const val MADE = "made/"
    /** A file's type and permissions in hex, size, seconds since 1970, name. */
    private const val STAT = "stat -c '%f/%s/%Y/%n' --"

    data class Entry(val name: String, val dir: Boolean, val size: Long, val modified: Long)
    data class Ran(val code: Int, val lines: List<String>)

    private fun q(s: String) = "'" + s.replace("'", "'\\''") + "'"

    /**
     * Changes into the folder [path] of the home offered for [homeDir] (the one person's folder when
     * there is exactly one, as [HomeFiles.top]), leaving its real path in `h`.
     */
    private fun enter(homeDir: File, path: String): String = buildString {
        append("""
            cd ${q(homeDir.path)} || exit $NO_FOLDER
            h=${'$'}(pwd -P)
            n=0
            for d in *; do if [ -d "./${'$'}d" ] && [ ! -L "./${'$'}d" ]; then n=${'$'}((n+1)); t=${'$'}d; fi; done
            if [ "${'$'}n" -eq 1 ]; then
              cd "./${'$'}t" || exit $NO_FOLDER
              [ "${'$'}(pwd -P)" = "${'$'}h/${'$'}t" ] || exit $NO_FOLDER
              h=${'$'}h/${'$'}t
            fi
        """.trimIndent()).append('\n')
        if (path.isNotEmpty()) append("""
            p=${q(path)}
            cd "./${'$'}p" || exit $NO_FOLDER
            [ "${'$'}(pwd -P)" = "${'$'}h/${'$'}p" ] || exit $NO_FOLDER
        """.trimIndent()).append('\n')
    }

    private fun parent(path: String) = path.substringBeforeLast('/', "")
    private fun name(path: String) = path.substringAfterLast('/')

    /** Lists the folder [path]: [LISTING], then a line for each name that isn't hidden. */
    fun listScript(homeDir: File, path: String): String = enter(homeDir, path) + """
        echo $LISTING
        for f in *; do $STAT "./${'$'}f" 2>/dev/null; done
        exit 0
    """.trimIndent()

    /** One line for the file or folder at [path], which isn't the home folder itself. */
    fun statScript(homeDir: File, path: String): String = enter(homeDir, parent(path)) + """
        echo $LISTING
        $STAT ./${q(name(path))}
    """.trimIndent()

    /** What a listing names: plain files and folders, folders first, as [HomeFiles.children]. */
    fun entries(lines: List<String>): List<Entry>? {
        val at = lines.indexOf(LISTING)
        if (at < 0) return null
        return lines.drop(at + 1).mapNotNull { line ->
            val parts = line.split('/', limit = 4)
            if (parts.size != 4) return@mapNotNull null
            val kind = (parts[0].toIntOrNull(16) ?: return@mapNotNull null) and 0xF000
            val name = parts[3].removePrefix("./")
            if (!HomeFiles.isShown(name) || (kind != 0x8000 && kind != 0x4000)) return@mapNotNull null
            Entry(name, kind == 0x4000, parts[1].toLongOrNull() ?: 0, parts[2].toLongOrNull() ?: 0)
        }.sortedWith(compareBy<Entry>({ !it.dir }, { it.name.lowercase() }, { it.name }))
    }

    /** Opens the file named in `f` on descriptor [fd] and stops unless that is the plain file of that name. */
    private fun opened(fd: Int, how: String) = """
        exec $fd$how "${'$'}f" || exit $NOT_A_FILE
        a=${'$'}(stat -L -c '%f:%d:%i' /proc/${'$'}${'$'}/fd/$fd)
        b=${'$'}(stat -c '%f:%d:%i' -- "${'$'}f")
        [ "${'$'}a" = "${'$'}b" ] || exit $NOT_A_FILE
        case ${'$'}a in 8*) ;; *) exit $NOT_A_FILE ;; esac
    """.trimIndent()

    /** Copies the file at [path] out to [to], a file of Selkie's that is already there. */
    fun readScript(homeDir: File, path: String, to: File): String = enter(homeDir, parent(path)) + """
        f=./${q(name(path))}
        [ -f "${'$'}f" ] && [ ! -L "${'$'}f" ] || exit $NOT_A_FILE
    """.trimIndent() + "\n" + opened(3, "<") + "\n" + """
        cat <&3 > ${q(to.path)} || exit $FAILED
    """.trimIndent()

    /**
     * Puts what [from] holds at [path], in one step: written beside it under a name of its own, given
     * to the folder's owner, then moved into place, so a link waiting at [path] is replaced, not followed.
     */
    fun writeScript(homeDir: File, path: String, from: File): String = enter(homeDir, parent(path)) + """
        n=./${q(name(path))}
        [ -d "${'$'}n" ] && [ ! -L "${'$'}n" ] && exit $NOT_A_FILE
        f=${'$'}(mktemp -p . .selkie.XXXXXX) || exit $FAILED
    """.trimIndent() + "\n" + opened(4, ">") + "\n" + """
        fd=/proc/${'$'}${'$'}/fd/4
        if cat ${q(from.path)} >&4 && chown "${'$'}(stat -c %u:%g .)" "${'$'}fd" && chmod 644 "${'$'}fd" && mv -f -- "${'$'}f" "${'$'}n"; then exit 0; fi
        rm -f -- "${'$'}f"
        exit $FAILED
    """.trimIndent()

    /**
     * Makes a new file, or folder with [dir], in the folder [parentPath] under the first of [names]
     * that nothing has, and says which: a name is never taken from what is already there.
     */
    fun createScript(homeDir: File, parentPath: String, names: List<String>, dir: Boolean): String = enter(homeDir, parentPath) + """
        for c in ${names.joinToString(" ") { q(it) }}; do
          if ${if (dir) """mkdir -- "./${'$'}c" 2>/dev/null""" else """( set -C; : > "./${'$'}c" ) 2>/dev/null"""}; then
            chown -h "${'$'}(stat -c %u:%g .)" "./${'$'}c"
            printf '$MADE%s\n' "${'$'}c"
            exit 0
          fi
        done
        exit $NO_NAME
    """.trimIndent()

    /** The name [createScript] made, from what it printed. */
    fun made(lines: List<String>): String? = lines.firstOrNull { it.startsWith(MADE) }?.removePrefix(MADE)?.takeIf(HomeFiles::isShown)

    /** Names to try for a new file called [wanted]: `notes.txt`, `notes (1).txt`, … as [HomeFiles.freeName]. */
    fun candidates(wanted: String, most: Int = 30): List<String>? {
        val clean = wanted.replace('/', '_').replace("\u0000", "").replace('\n', '_').trim().trimStart('.').take(200)
        if (!HomeFiles.isShown(clean)) return null
        val dot = clean.lastIndexOf('.').takeIf { it > 0 }
        val stem = dot?.let { clean.substring(0, it) } ?: clean
        val ext = dot?.let { clean.substring(it) } ?: ""
        return listOf(clean) + (1 until most).map { "$stem ($it)$ext" }
    }

    /** Removes the file or folder at [path], a link as a link. */
    fun deleteScript(homeDir: File, path: String): String = enter(homeDir, parent(path)) + """
        n=./${q(name(path))}
        rm -rf -- "${'$'}n"
        [ ! -e "${'$'}n" ] && [ ! -L "${'$'}n" ] || exit $FAILED
    """.trimIndent()

    /** Renames [path] to [newName] in the same folder, unless something has that name. */
    fun renameScript(homeDir: File, path: String, newName: String): String = enter(homeDir, parent(path)) + """
        o=./${q(name(path))}
        n=./${q(newName)}
        if [ -e "${'$'}n" ] || [ -L "${'$'}n" ]; then exit $NO_NAME; fi
        [ -e "${'$'}o" ] || exit $NOT_A_FILE
        mv -n -- "${'$'}o" "${'$'}n" || exit $FAILED
        [ ! -e "${'$'}o" ] || exit $NO_NAME
    """.trimIndent()

    /** Runs [script] with [shell] (`su -c`, or a plain shell in tests). Blocking; gives up after [seconds]. */
    fun run(shell: List<String>, script: String, seconds: Long = 120): Ran = runCatching {
        val p = ProcessBuilder(shell + script).redirectErrorStream(false).start()
        runCatching { p.outputStream.close() }
        val err = kotlin.concurrent.thread(isDaemon = true) {
            runCatching { val e = p.errorStream; val b = ByteArray(4096); while (e.read(b) >= 0) { /* dropped */ } }
        }
        var lines = emptyList<String>()
        val out = kotlin.concurrent.thread(isDaemon = true) { lines = runCatching { p.inputStream.bufferedReader().readLines() }.getOrDefault(emptyList()) }
        if (!p.waitFor(seconds, TimeUnit.SECONDS)) { p.destroyForcibly(); return Ran(-1, emptyList()) }
        out.join(2_000); err.join(500)
        Ran(p.exitValue(), lines)
    }.getOrDefault(Ran(-1, emptyList()))

    fun su(su: String): List<String> = RootShell.script(su, "").dropLast(1)
}
