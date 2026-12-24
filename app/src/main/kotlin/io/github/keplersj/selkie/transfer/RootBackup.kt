package io.github.keplersj.selkie.transfer

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlin.concurrent.thread

/**
 * A root-mode container's backup. Its files belong to the container's own users, so Selkie can't read
 * or write them: root runs the container's own `tar` inside the container instead, and Selkie only
 * carries the bytes. The file is the same kind [ContainerBackup] makes (its note first, then `home/`
 * and `var/`), with the files' owners kept, which the note says ([ContainerBackup.Note.owners]).
 *
 * A backup file comes from outside. Restoring one here trusts it no more than the container itself:
 * `tar` runs inside the container, so whatever the file names, it can only reach that container.
 */
object RootBackup {
    /** Shown when the container has no `tar`: the shell's "not found". */
    const val NO_TAR = 127
    private const val BLOCK = 512

    /**
     * The command, run in the container, that writes `/home` (and `/var` with [system]) as a tar to
     * its output. [root] is `/` except in tests.
     */
    fun saveCommand(system: Boolean, root: String = "/"): List<String> = listOf("/bin/sh", "-c", """
        cd "${'$'}1" || exit 3
        shift
        m=
        for d in "${'$'}@"; do [ -d "${'$'}d" ] && [ ! -L "${'$'}d" ] && m="${'$'}m ${'$'}d"; done
        [ -n "${'$'}m" ] || exit 3
        exec tar -cf - ${'$'}m
    """.trimIndent(), "sh", root, "home") + if (system) listOf("var") else emptyList()

    /**
     * The command, run in the container, that unpacks a backup from its input: `home`, and `var` with
     * [system]. A backup with [owners] keeps them. One without was made outside root mode, where every
     * file is Selkie's: each folder already in `/home` gets its files handed to that folder's owner.
     */
    fun restoreCommand(owners: Boolean, system: Boolean, root: String = "/"): List<String> = listOf("/bin/sh", "-c",
        if (owners) """
            cd "${'$'}1" || exit 3
            shift
            exec tar -xpf - "${'$'}@"
        """.trimIndent() else """
            cd "${'$'}1" || exit 3
            set --
            for d in home/*; do
              [ -d "${'$'}d" ] && [ ! -L "${'$'}d" ] && set -- "${'$'}@" "${'$'}(stat -c %u:%g "${'$'}d")" "${'$'}d"
            done
            tar -xpof - home; r=${'$'}?
            while [ ${'$'}# -ge 2 ]; do chown -R -h "${'$'}1" "${'$'}2"; shift 2; done
            exit ${'$'}r
        """.trimIndent(), "sh", root, "home") + if (owners && system) listOf("var") else emptyList()

    /**
     * Writes [note] and then what [process] (a [saveCommand]) sends to [out]. Root can read every file,
     * so nothing is counted as skipped; how many files there were isn't known.
     */
    fun save(note: ContainerBackup.Note, process: Process, out: OutputStream): ContainerBackup.Saved {
        val said = drain(process.errorStream)
        runCatching { process.outputStream.close() }
        val first = ByteArray(BLOCK)
        var n = 0
        val input = process.inputStream
        while (n < BLOCK) { val r = input.read(first, n, BLOCK - n); if (r < 0) break; n += r }
        // Anything but a tar here is a message from su or the engine, not the container's files.
        if (n < BLOCK || String(first, 257, 5, Charsets.ISO_8859_1) != "ustar") {
            // Read before the process is ended: ending it closes what it said, reason included.
            val reason = said()
            process.destroy()
            throw IOException(failure(process.waitFor(), reason))
        }
        ContainerBackup.putNote(Tar.Writer(out), note.copy(owners = true))
        out.write(first)
        input.copyTo(out)
        out.flush()
        // GNU tar ends with 1 when a file changed while it was read: the backup is still whole.
        val code = process.waitFor()
        if (code !in 0..1) throw IOException(failure(code, said()))
        return ContainerBackup.Saved(files = UNCOUNTED, skipped = 0)
    }

    /** Sends the backup in [input] to [process] (a [restoreCommand]). [leftOut] is passed on. */
    fun restore(input: InputStream, process: Process, leftOut: Int = 0): ContainerBackup.Restored {
        val said = drain(process.errorStream)
        drain(process.inputStream)
        // tar may stop reading early (a file it won't take): its own message says why.
        runCatching { process.outputStream.use { input.copyTo(it) } }
        val code = process.waitFor()
        if (code != 0) throw IOException(failure(code, said()))
        return ContainerBackup.Restored(files = UNCOUNTED, refused = 0, leftOut = leftOut)
    }

    /** [ContainerBackup.Saved.files] and [ContainerBackup.Restored.files] where root did the work. */
    const val UNCOUNTED = -1

    internal fun failure(code: Int, said: String): String = when {
        code == NO_TAR -> "This container has no tar program. Install tar in it and try again."
        said.isBlank() -> "root's tar ended with $code"
        else -> said.trim().lines().takeLast(3).joinToString(" ").take(300)
    }

    /** Reads [s] to its end on another thread, so the program never waits on it; the last of what it said. */
    private fun drain(s: InputStream): () -> String {
        val kept = StringBuilder()
        val t = thread(isDaemon = true) {
            runCatching {
                val buf = ByteArray(4096)
                while (true) {
                    val r = s.read(buf)
                    if (r < 0) break
                    synchronized(kept) { kept.append(String(buf, 0, r)); if (kept.length > 4000) kept.delete(0, kept.length - 2000) }
                }
            }
        }
        return { t.join(2000); synchronized(kept) { kept.toString() } }
    }
}
