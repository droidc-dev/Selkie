package io.github.keplersj.selkie.service

import java.io.File

/**
 * The Linux processes of each container, told by the `DROIDC_CONTAINER` every one of them is started with.
 * Only the app's own processes are readable in `/proc`, so root-mode ones aren't among them.
 *
 * Ending a container's keeper is meant to take everything in it along, and a session's units run in the
 * keeper's user manager. What outlives that (seen on a tablet: a desktop still drawing minutes after Stop)
 * is found here and ended, so that "Stopped" is true.
 */
class ContainerProcesses(private val proc: File = File("/proc"), private val self: Int) {
    /** A process and when it started, in ticks since boot, which tells it from a later one with the same id. */
    data class Entry(val pid: Int, val started: Long)

    fun find(): Map<String, List<Entry>> {
        val found = HashMap<String, MutableList<Entry>>()
        for (pid in proc.list()?.mapNotNull { it.toIntOrNull() }.orEmpty()) {
            if (pid == self) continue
            val container = container(pid) ?: continue
            found.getOrPut(container) { ArrayList() } += Entry(pid, started(pid) ?: continue)
        }
        return found
    }

    /** Those of [seen] that are the same processes still, for [container]. */
    fun remaining(container: String, seen: List<Entry>): List<Entry> =
        seen.filter { started(it.pid) == it.started && container(it.pid) == container }

    private fun container(pid: Int): String? = runCatching {
        File(proc, "$pid/environ").readText().split('\u0000').firstOrNull { it.startsWith(KEY) }?.removePrefix(KEY)
    }.getOrNull()?.takeIf { it.isNotEmpty() }

    /** Field 22 of `stat`, whose second field can hold spaces. */
    private fun started(pid: Int): Long? =
        runCatching { File(proc, "$pid/stat").readText().substringAfterLast(')').trim().split(' ')[19].toLong() }.getOrNull()

    private companion object { const val KEY = "DROIDC_CONTAINER=" }
}
