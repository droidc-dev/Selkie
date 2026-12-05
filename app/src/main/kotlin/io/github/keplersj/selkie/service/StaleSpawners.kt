package io.github.keplersj.selkie.service

import java.io.File
import java.nio.file.Files

/**
 * What still holds a container's spawn-server socket once its spawner has gone (#236), found in `/proc`.
 *
 * `droidc spawn-server` binds its abstract socket without close-on-exec, so every root command and `bwrap`
 * sandbox it starts inherits the listener. When that spawner stops, those processes keep the name bound with
 * nothing accepting on it: the next spawner can't bind, and the guest's sudo and bwrap connect and wait for
 * an answer that never comes. A spawner left from an old app process does the same. So Selkie notes the
 * listener's inode once a spawner listens ([note]) and, before the next one binds, stops whatever of the
 * app's own processes still runs a spawner for that socket or holds a noted listener ([clear]).
 *
 * [self] (the app's own process) is never counted. Only the app's own processes are visible in `/proc`.
 */
class StaleSpawners(private val proc: File = File("/proc"), private val self: Int) {

    /** Processes other than [self] running `spawn-server --socket [socket]`, zombies excluded. */
    fun spawners(socket: String): List<Int> = pids().filter { pid ->
        val argv = argv(pid)
        val at = argv.indexOf("--socket")
        "spawn-server" in argv && at >= 0 && argv.getOrNull(at + 1) == socket
    }

    /** The inodes of the sockets [pid] has open (its `fd` links read `socket:[N]`). */
    fun sockets(pid: Int): Set<Long> {
        val fds = File(proc, "$pid/fd").listFiles() ?: return emptySet()
        return fds.mapNotNullTo(HashSet()) { fd ->
            runCatching { Files.readSymbolicLink(fd.toPath()).toString() }.getOrNull()
                ?.let { SOCKET.matchEntire(it)?.groupValues?.get(1)?.toLongOrNull() }
        }
    }

    /** Processes other than [self] with any of [inodes] open. */
    fun holders(inodes: Set<Long>): List<Int> =
        if (inodes.isEmpty()) emptyList() else pids().filter { pid -> sockets(pid).any { it in inodes } }

    /** What to stop before a spawner binds [socket]: spawners for it and holders of its [noted] listeners. */
    fun stale(socket: String, noted: Set<Long>): List<Int> = (spawners(socket) + holders(noted)).distinct().sorted()

    /** Whether [pid] has gone (or is a zombie, which holds no descriptors any more). */
    fun gone(pid: Int): Boolean {
        val stat = runCatching { File(proc, "$pid/stat").readText() }.getOrNull() ?: return true
        // `pid (comm) S ...`: comm may hold spaces and parentheses, the state follows the last ')'.
        return stat.substringAfterLast(')').trim().firstOrNull()?.let { it == 'Z' || it == 'X' } ?: true
    }

    /**
     * Frees [socket] for a new spawner: stops ([kill]) every process [stale] finds, using the listeners
     * noted in [record] in this boot ([boot], `Settings.Global.BOOT_COUNT`), and waits up to
     * [waitMillis] for them to go. While [sessionRunning] (the container has a terminal or desktop open),
     * only spawners are stopped: the other holders can be a user's open Flatpak app or root shell, and
     * stopping them would lose their work, so they are only named. Returns what happened, for the
     * spawner's log: nothing if there was nothing to stop and [bound] says the name is free.
     */
    fun clear(
        socket: String,
        record: File,
        boot: Int?,
        kill: (Int) -> Unit,
        bound: () -> Boolean,
        sessionRunning: Boolean = false,
        waitMillis: Long = 2000,
    ): List<String> {
        val out = ArrayList<String>()
        val found = stale(socket, noted(record, boot))
        val spawners = spawners(socket).toSet()
        val stale = if (sessionRunning) found.filter { it in spawners } else found
        found.filterNot { it in stale }.takeIf { it.isNotEmpty() }?.let {
            out += "selkie: leaving ${it.size} process(es) holding @$socket alone while a session runs: " +
                it.joinToString(" ")
        }
        if (stale.isNotEmpty()) {
            out += "selkie: stopping ${stale.size} process(es) left holding @$socket: ${stale.joinToString(" ")}"
            stale.forEach { runCatching { kill(it) } }
            val until = System.nanoTime() + waitMillis * 1_000_000
            while (stale.any { !gone(it) } && System.nanoTime() < until) Thread.sleep(20)
            stale.filterNot { gone(it) }.takeIf { it.isNotEmpty() }
                ?.let { out += "selkie: still running after being stopped: ${it.joinToString(" ")}" }
        }
        if (runCatching(bound).getOrDefault(false)) {
            out += "selkie: @$socket is still held by a process Selkie can't identify, so this spawner can't " +
                "bind it and sudo, su, pkexec and bwrap won't reach it; restarting Selkie should free it"
        }
        return out
    }

    /**
     * Notes the listener of the spawner just started for [socket] in [record]: the sockets of the one
     * process running it, once it has any, polling up to [waitMillis]. False if it never listened, or
     * without a [boot] to tell the next one whether they are still these sockets.
     */
    fun note(socket: String, record: File, boot: Int?, waitMillis: Long = 5000): Boolean {
        if (boot == null) return false
        val until = System.nanoTime() + waitMillis * 1_000_000
        while (true) {
            val inodes = spawners(socket).singleOrNull()?.let { sockets(it) }.orEmpty()
            if (inodes.isNotEmpty()) {
                runCatching { record.writeText("boot=$boot\ninodes=${inodes.sorted().joinToString(",")}\n") }
                return true
            }
            if (System.nanoTime() >= until) return false
            Thread.sleep(50)
        }
    }

    private fun pids(): List<Int> =
        proc.list()?.mapNotNull { it.toIntOrNull() }?.filter { it != self && !gone(it) }?.sorted().orEmpty()

    private fun argv(pid: Int): List<String> =
        runCatching { File(proc, "$pid/cmdline").readText() }.getOrDefault("").split('\u0000').filter { it.isNotEmpty() }

    companion object {
        private val SOCKET = Regex("socket:\\[(\\d+)]")

        /**
         * The listener inodes [record] notes for this boot ([boot]); none from another boot, where the same
         * numbers can name unrelated sockets.
         */
        fun noted(record: File, boot: Int?): Set<Long> {
            if (boot == null) return emptySet()
            val fields = runCatching { record.readLines() }.getOrDefault(emptyList())
                .mapNotNull { line -> line.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim() } }
                .toMap()
            if (fields["boot"]?.toIntOrNull() != boot) return emptySet()
            return fields["inodes"].orEmpty().split(',').mapNotNullTo(HashSet()) { it.trim().toLongOrNull() }
        }
    }
}
