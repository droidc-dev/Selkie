package io.github.keplersj.selkie.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.nio.file.Paths

class LeftoversTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun process(pid: Int, exe: String?, started: Long = 100) {
        val dir = tmp.newFolder(pid.toString())
        File(dir, "stat").writeText("$pid (a (b) c) S 1 ${"0 ".repeat(17)}$started 0 0\n")
        if (exe != null) Files.createSymbolicLink(File(dir, "exe").toPath(), Paths.get(exe))
    }

    @Test fun onlySelkiesLinuxProcessesAreStopped() {
        process(10, "/system/bin/app_process64")
        process(11, "/data/app/x/lib/arm64/libproot-loader.so")
        process(12, "/data/user/0/x/files/engine/droidc")
        process(13, null)
        process(14, "/data/app/x/lib/arm64-other/thing")
        process(15, "/system/bin/app_process64", started = 200)
        // Started by this Selkie, so not left by another.
        process(16, "/data/app/x/lib/arm64/libproot.so", started = 201)
        val killed = mutableListOf<Int>()
        val left = Leftovers(tmp.root, self = 15, programs = listOf(File("/data/app/x/lib/arm64"), File("/data/user/0/x/files")))
        assertEquals(2, left.stop { killed += it })
        assertEquals(listOf(11, 12), killed)
    }

    @Test fun theNoticeSaysWhyAndWhatWasStopped() {
        val c = closedAfterRestart(listOf(RunRecord("dev", true)), ExitKind.MemoryLimit, 5, null, leftovers = 3).single()
        assertEquals(ClosedCause.MemoryLimit, c.cause)
        val line = closedLine(c, "14:02")
        assertTrue(line, line.contains("more memory than Android gives one app"))
        assertTrue(line, line.endsWith("3 Linux processes were still running, and Selkie stopped them."))
    }
}
