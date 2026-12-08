package io.github.keplersj.selkie.service

import io.github.keplersj.selkie.deleteTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.nio.file.Paths

class StaleSpawnersTest {
    @get:Rule val tmp = TemporaryFolder()

    private val socket = "selkie-10234-spawner-default"

    /** A fake `/proc` entry: its argv, state and `socket:[N]` descriptors. */
    private fun proc(root: File, pid: Int, argv: List<String>, sockets: List<Long> = emptyList(), state: Char = 'S') {
        val dir = File(root, "$pid").apply { mkdirs() }
        File(dir, "cmdline").writeText(argv.joinToString("\u0000", postfix = "\u0000"))
        File(dir, "stat").writeText("$pid (${argv.firstOrNull()?.substringAfterLast('/') ?: ""} x) $state 1 $pid")
        val fds = File(dir, "fd").apply { mkdirs() }
        Files.createSymbolicLink(File(fds, "0").toPath(), Paths.get("pipe:[1]"))
        Files.createSymbolicLink(File(fds, "2").toPath(), Paths.get("/data/user/0/io.github.keplersj.selkie/files/x.log"))
        sockets.forEachIndexed { i, s -> Files.createSymbolicLink(File(fds, "${3 + i}").toPath(), Paths.get("socket:[$s]")) }
    }

    private fun spawnerArgv(socket: String) =
        listOf("/system/bin/linker64", "/lib/libdroidc.so", "spawn-server", "--socket", socket, "--uid", "10234", "--", "proot", "-0")

    private fun table(): File = tmp.newFolder("proc").also { root ->
        proc(root, 100, listOf("io.github.keplersj.selkie"), sockets = listOf(500))
        proc(root, 200, spawnerArgv(socket), sockets = listOf(900))
        proc(root, 201, spawnerArgv("selkie-10234-spawner-work"), sockets = listOf(901))
        // A sandbox the old spawner started: it inherited the listener.
        proc(root, 300, listOf("proot", "-0", "-r", "/rootfs", "bazaar-daemon"), sockets = listOf(900, 950))
        proc(root, 301, listOf("bazaar-daemon"), sockets = listOf(900))
        proc(root, 400, listOf("proot", "-r", "/rootfs", "/bin/bash"), sockets = listOf(950))
        proc(root, 500, spawnerArgv(socket), state = 'Z')
        File(root, "self").mkdirs()
    }

    @Test fun findsTheSpawnersForItsSocketOnly() {
        val s = StaleSpawners(table(), self = 100)
        assertEquals(listOf(200), s.spawners(socket))
        assertEquals(listOf(201), s.spawners("selkie-10234-spawner-work"))
        assertEquals(emptyList<Int>(), s.spawners("selkie-10234-spawner-none"))
    }

    @Test fun readsSocketInodes() {
        val s = StaleSpawners(table(), self = 100)
        assertEquals(setOf(900L, 950L), s.sockets(300))
        assertEquals(emptySet<Long>(), s.sockets(999))
    }

    @Test fun holdersOfTheListenerButNotTheAppItself() {
        val s = StaleSpawners(table(), self = 100)
        assertEquals(listOf(200, 300, 301), s.holders(setOf(900L)))
        assertEquals(emptyList<Int>(), s.holders(setOf(500L)))
        assertEquals(emptyList<Int>(), s.holders(emptySet()))
        assertEquals(listOf(200, 300, 301), s.stale(socket, setOf(900L)))
        assertEquals(listOf(200), s.stale(socket, emptySet()))
    }

    @Test fun zombiesHoldNothing() {
        val s = StaleSpawners(table(), self = 100)
        assertTrue(s.gone(500))
        assertTrue(s.gone(999))
        assertFalse(s.gone(200))
    }

    @Test fun notedOnlyForTheSameBoot() {
        val record = tmp.newFile("spawner.listener")
        record.writeText("boot=7\ninodes=900,901\n")
        assertEquals(setOf(900L, 901L), StaleSpawners.noted(record, 7))
        assertEquals(emptySet<Long>(), StaleSpawners.noted(record, 8))
        assertEquals(emptySet<Long>(), StaleSpawners.noted(record, null))
        assertEquals(emptySet<Long>(), StaleSpawners.noted(File(tmp.root, "missing"), 7))
        record.writeText("garbage")
        assertEquals(emptySet<Long>(), StaleSpawners.noted(record, 7))
    }

    @Test fun notesTheNewSpawnersListener() {
        val root = tmp.newFolder("proc")
        proc(root, 100, listOf("io.github.keplersj.selkie"))
        proc(root, 200, spawnerArgv(socket), sockets = listOf(900))
        val record = File(tmp.root, "spawner.listener")
        assertTrue(StaleSpawners(root, self = 100).note(socket, record, 7, waitMillis = 0))
        assertEquals(setOf(900L), StaleSpawners.noted(record, 7))
        assertFalse(StaleSpawners(root, self = 100).note(socket, File(tmp.root, "other"), null, waitMillis = 0))
        assertFalse(StaleSpawners(root, self = 100).note("selkie-10234-spawner-none", File(tmp.root, "none"), 7, waitMillis = 0))
        assertFalse(File(tmp.root, "none").exists())
    }

    @Test fun clearStopsWhatHoldsTheSocketAndSaysSo() {
        val root = table()
        val record = tmp.newFile("spawner.listener").apply { writeText("boot=7\ninodes=900\n") }
        val killed = ArrayList<Int>()
        val log = StaleSpawners(root, self = 100).clear(socket, record, 7, waitMillis = 0,
            kill = { pid -> killed += pid; File(root, "$pid").deleteTree() }, bound = { false })
        assertEquals(listOf(200, 300, 301), killed)
        assertEquals(1, log.size)
        assertTrue(log[0], log[0].contains("@$socket") && log[0].contains("200 300 301"))
        // The other container's spawner and the terminal are left alone.
        assertTrue(File(root, "201").exists() && File(root, "400").exists())
    }

    @Test fun clearWhileASessionRunsStopsOnlySpawners() {
        val root = table()
        val record = tmp.newFile("spawner.listener").apply { writeText("boot=7\ninodes=900\n") }
        val killed = ArrayList<Int>()
        val log = StaleSpawners(root, self = 100).clear(socket, record, 7, waitMillis = 0, sessionRunning = true,
            kill = { pid -> killed += pid; File(root, "$pid").deleteTree() }, bound = { true })
        // The root shell and sandbox that only inherited the listener may hold the user's work.
        assertEquals(listOf(200), killed)
        assertTrue(File(root, "300").exists() && File(root, "301").exists())
        assertTrue(log[0], log[0].contains("leaving 2") && log[0].contains("300 301"))
        assertTrue(log.last(), log.last().contains("still held"))
    }

    @Test fun clearFromAnotherBootStopsOnlySpawners() {
        val root = table()
        val record = tmp.newFile("spawner.listener").apply { writeText("boot=6\ninodes=900\n") }
        val killed = ArrayList<Int>()
        StaleSpawners(root, self = 100).clear(socket, record, 7, waitMillis = 0,
            kill = { pid -> killed += pid; File(root, "$pid").deleteTree() }, bound = { false })
        assertEquals(listOf(200), killed)
    }

    @Test fun clearSaysNothingWhenTheSocketIsFree() {
        val root = tmp.newFolder("proc")
        proc(root, 100, listOf("io.github.keplersj.selkie"))
        val log = StaleSpawners(root, self = 100).clear(socket, File(tmp.root, "missing"), 7,
            kill = { error("nothing to stop") }, bound = { false })
        assertEquals(emptyList<String>(), log)
    }

    @Test fun clearSaysWhenTheSocketIsStillHeld() {
        val root = tmp.newFolder("proc")
        proc(root, 100, listOf("io.github.keplersj.selkie"))
        proc(root, 200, spawnerArgv(socket))
        val log = StaleSpawners(root, self = 100).clear(socket, File(tmp.root, "missing"), 7, waitMillis = 0,
            kill = { }, bound = { true })
        assertEquals(3, log.size)
        assertTrue(log[1], log[1].contains("still running") && log[1].contains("200"))
        assertTrue(log[2], log[2].contains("still held"))
    }
}
