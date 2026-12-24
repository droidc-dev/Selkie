package io.github.keplersj.selkie.service

import java.io.File
import java.nio.file.Files

/**
 * Linux processes an earlier Selkie process started and didn't take with it when Android ended it.
 * They run Selkie's own programs (proot and its loader, which every guest program runs through, and
 * the engine), so they are told by what they execute: Selkie's own processes run Android's
 * `app_process`. Only the app's own processes are visible in `/proc`. Root-mode ones aren't among
 * them: they are root's, and a stopped container's keeper is found by its pid file.
 *
 * Only what started before this process counts, so nothing this one started can be among them.
 */
class Leftovers(private val proc: File = File("/proc"), private val self: Int, private val programs: List<File>) {

    fun find(): List<Int> {
        val own = started(self) ?: return emptyList()
        return proc.list()?.mapNotNull { it.toIntOrNull() }
            ?.filter { it != self && ours(it) && (started(it) ?: return@filter false) < own }?.sorted().orEmpty()
    }

    /** When [pid] started, in ticks since boot: field 22 of its `stat`, whose second field can hold spaces. */
    private fun started(pid: Int): Long? =
        runCatching { File(proc, "$pid/stat").readText().substringAfterLast(')').trim().split(' ')[19].toLong() }.getOrNull()

    private fun ours(pid: Int): Boolean {
        val exe = runCatching { Files.readSymbolicLink(File(proc, "$pid/exe").toPath()).toString() }.getOrNull() ?: return false
        return programs.any { exe.startsWith(it.path + "/") }
    }

    /** Stops them, and says how many there were. */
    fun stop(kill: (Int) -> Unit): Int = find().onEach { pid -> runCatching { kill(pid) } }.size
}
