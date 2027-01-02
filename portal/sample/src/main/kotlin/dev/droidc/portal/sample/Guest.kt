package dev.droidc.portal.sample

import android.content.Context
import dev.droidc.portal.Portals
import java.io.File
import kotlin.concurrent.thread

/**
 * The container's side: a process that prints host-link's lines and reads the answers. Here it is a shell
 * script, standing in for an app's Open dialog; an APK with a Linux app runs `droidc host-link` in its place.
 * [onText] gets what it prints for itself, not on the main thread.
 */
class Guest(context: Context, private val onText: (String) -> Unit) : Portals.Host {
    /** The container's `/run`, as droidc binds it. */
    private val run = File(context.filesDir, "guest/run").apply { deleteRecursively(); mkdirs() }
    override val log = File(context.filesDir, "guest.log")
    private val portals = Portals(context, run, host = this)
    private val process = ProcessBuilder("sh", "-c", OPEN_A_FILE, "guest", run.path)
        .redirectError(ProcessBuilder.Redirect.appendTo(log)).start()

    fun start() {
        portals.start()
        thread(name = "guest", isDaemon = true) {
            runCatching {
                process.inputStream.bufferedReader().forEachLine { if (!portals.onLine(it)) onText(it) }
            }
        }
    }

    override fun send(line: String) {
        thread { runCatching { process.outputStream.apply { write("$line\n".toByteArray()); flush() } } }
    }

    fun stop() {
        portals.stop()
        process.destroy()
    }

    private companion object {
        val OPEN_A_FILE = """
            dir=droidc-files/1-1
            mkdir -p "${'$'}1/${'$'}dir"
            echo '{"kind":"file-chooser","id":"1-1","mode":"open","title":"Open","dir":"/run/droidc-files/1-1"}'
            read -r answer
            echo "Android answered ${'$'}answer"
            for file in "${'$'}1/${'$'}dir"/*; do
                [ -f "${'$'}file" ] && echo "Linux reads ${'$'}{file##*/}: ${'$'}(wc -c < "${'$'}file" | tr -d ' ') bytes"
            done
            echo done
        """.trimIndent()
    }
}
