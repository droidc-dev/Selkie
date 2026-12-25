package io.github.keplersj.selkie.service

import io.github.keplersj.selkie.deleteTree
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Test

class ContainerProcessesTest {
    private fun process(proc: File, pid: Int, started: Long, vararg env: String) {
        val d = File(proc, "$pid").apply { mkdirs() }
        File(d, "environ").writeText(env.joinToString("\u0000") + "\u0000")
        File(d, "stat").writeText("$pid (a b) c) S 1 " + (5..21).joinToString(" ") + " $started 0 0")
    }

    @Test fun processesAreToldByTheirContainerAndTheirStart() {
        val proc = Files.createTempDirectory("proc").toFile()
        try {
            process(proc, 10, 100, "PATH=/bin", "DROIDC_CONTAINER=hooded")
            process(proc, 11, 101, "DROIDC_CONTAINER=hooded", "X=1")
            process(proc, 12, 102, "DROIDC_CONTAINER=harbor")
            process(proc, 13, 103, "NOT_DROIDC_CONTAINER=hooded")
            process(proc, 14, 104, "DROIDC_CONTAINER=")
            process(proc, 1, 1, "DROIDC_CONTAINER=hooded")
            File(proc, "self").mkdirs()
            val p = ContainerProcesses(proc, self = 1)
            val found = p.find()
            assertEquals(setOf("hooded", "harbor"), found.keys)
            assertEquals(listOf(10, 11), found.getValue("hooded").map { it.pid }.sorted())

            // One ended, and its id went to a process of another container; one ended and came back later.
            val seen = found.getValue("hooded")
            process(proc, 10, 100, "DROIDC_CONTAINER=harbor")
            process(proc, 11, 999, "DROIDC_CONTAINER=hooded")
            assertEquals(emptyList<ContainerProcesses.Entry>(), p.remaining("hooded", seen))
            process(proc, 11, 101, "DROIDC_CONTAINER=hooded")
            assertEquals(listOf(11), p.remaining("hooded", seen).map { it.pid })
        } finally { proc.deleteTree() }
    }
}
