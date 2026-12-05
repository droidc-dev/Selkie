package io.github.keplersj.selkie

import io.github.keplersj.selkie.engine.Bind
import io.github.keplersj.selkie.engine.EngineEnv
import io.github.keplersj.selkie.engine.ShellSpec
import io.github.keplersj.selkie.proot.GuestFiles
import io.github.keplersj.selkie.proot.GuestRuntime
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

class GuestRuntimeTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun env(): EngineEnv = TestEnv.env().copy(filesDir = temporary.newFolder("files"),
        cacheDir = temporary.newFolder("cache"),
        uid = Files.getAttribute(temporary.root.toPath(), "unix:uid") as Int)

    private fun stale(env: EngineEnv): List<File> = listOf(
        File(env.guestRuntimeDir, "pipewire-0.lock"), File(env.guestRun, "systemd/stale"),
        File(env.guestTmp, "node-compile-cache/stale"), File(env.guestShm, "stale"), File(env.guestDev, "stale"),
    ).onEach { it.parentFile.mkdirs(); it.writeText("stale") }

    @Test fun coldStartsClearAllVolatileFilesAndRecreatePrivateRuntime() {
        val env = env()
        val proc = temporary.newFolder("proc")
        val rootfs = temporary.newFolder("rootfs")
        val persistent = File(rootfs, "var/tmp/keep").apply { parentFile.mkdirs(); writeText("keep") }
        val generated = File(env.guestGenerated, "keep").apply { parentFile.mkdirs(); writeText("keep") }
        val spec = ShellSpec(rootfs.path, listOf(Bind("/state", "/run/droidc/root")), emptyMap(), "/")
        // Every cold start is a boot, including a fresh service after force-stop or device reboot.
        val stdout = File(env.guestDev, "stdout").toPath()
        repeat(2) {
            val files = stale(env)
            Files.deleteIfExists(stdout)
            Files.createFile(stdout)
            val socket = File(env.guestRuntimeDir, "dead.sock")
            val process = ProcessBuilder("python3", "-c",
                "import socket; s = socket.socket(socket.AF_UNIX); s.bind('dead.sock'); s.close()")
                .directory(env.guestRuntimeDir).redirectErrorStream(true).start()
            try {
                assertTrue(process.waitFor(10, TimeUnit.SECONDS))
                assertEquals(process.inputStream.bufferedReader().readText(), 0, process.exitValue())
            } finally {
                process.destroyForcibly()
            }
            assertTrue(Files.exists(socket.toPath()))
            assertTrue(GuestRuntime.clearForBoot(env, servicesRunning = false, proc = proc))
            assertTrue(files.none { it.exists() })
            assertFalse(Files.exists(socket.toPath()))
            GuestFiles.prepare(env, spec, readable = { true }, uptimeSeconds = 1.0, cpus = 1,
                chmod = { file, mode -> Files.setAttribute(file.toPath(), "unix:mode", mode) })
            assertTrue(File(env.guestRun, "droidc/root").isDirectory)
            assertEquals("700".toInt(8), mode(env.guestRuntimeDir))
            assertEquals("1777".toInt(8), mode(env.guestTmp))
            assertEquals("1777".toInt(8), mode(env.guestShm))
            assertEquals("755".toInt(8), mode(env.guestDev))
            assertEquals("/proc/self/fd/1", Files.readSymbolicLink(stdout).toString())
            assertEquals("keep", persistent.readText())
            assertEquals("keep", generated.readText())
        }
    }

    @Test fun trackedServicesPreventCleanupEvenIfProcIsUnavailable() {
        val env = env()
        val files = stale(env)
        assertFalse(GuestRuntime.clearForBoot(env, servicesRunning = true, proc = File(temporary.root, "missing")))
        assertTrue(files.all { it.readText() == "stale" })
    }

    @Test fun cleanupRepairsReadOnlyAndUnreadableStaleDirectories() {
        val env = env()
        val files = stale(env)
        for ((index, file) in files.withIndex()) {
            Files.setAttribute(file.parentFile.toPath(), "unix:mode", if (index % 2 == 0) "500".toInt(8) else 0)
        }
        assertTrue(GuestRuntime.clearForBoot(env, servicesRunning = false, proc = temporary.newFolder("proc")))
        assertTrue(files.none { it.exists() })
    }

    @Test fun survivingOrExitingProotPreventsCleanupWithoutTrackedServices() {
        val env = env()
        val files = stale(env)
        val proc = temporary.newFolder("proc")
        File(proc, "123/cmdline").apply {
            parentFile.mkdirs()
            writeText("libproot.so\u0000-b\u0000${env.guestRun.path}:/run\u0000")
        }
        assertFalse(GuestRuntime.clearForBoot(env, servicesRunning = false, proc = proc))
        assertTrue(files.all { it.exists() })
        File(proc, "123").deleteRecursively()
        assertTrue(GuestRuntime.clearForBoot(env, servicesRunning = false, proc = proc))
        assertTrue(files.none { it.exists() })
    }

    @Test fun cleanupIsPerContainerAndIgnoresAnotherContainersProcesses() {
        val env = env()
        val other = env.forContainer("work")
        val ours = stale(env)
        val theirs = stale(other)
        val proc = temporary.newFolder("proc")
        File(proc, "123/cmdline").apply {
            parentFile.mkdirs()
            writeText("libproot.so\u0000-b\u0000${other.guestRun.path}:/run\u0000")
        }
        assertTrue(GuestRuntime.clearForBoot(env, servicesRunning = false, proc = proc))
        assertTrue(ours.none { it.exists() })
        assertTrue(theirs.all { it.exists() })
    }

    @Test fun cleanupNeverFollowsNestedOrTopLevelSymlinks() {
        val env = env()
        val outside = temporary.newFolder("persistent")
        val keep = File(outside, "keep").apply { writeText("keep") }
        env.guestRun.mkdirs()
        Files.createSymbolicLink(File(env.guestRun, "linked").toPath(), outside.toPath())
        Files.createSymbolicLink(File(env.guestRun, "dangling").toPath(), File(outside, "missing").toPath())
        Files.createSymbolicLink(env.guestTmp.toPath(), outside.toPath())
        assertTrue(GuestRuntime.clearForBoot(env, servicesRunning = false, proc = temporary.newFolder("proc")))
        assertEquals("keep", keep.readText())
        assertFalse(Files.exists(env.guestTmp.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
    }

    @Test fun unreadableProcessOrProcListingFailsClosed() {
        val env = env()
        val files = stale(env)
        val proc = temporary.newFolder("proc")
        File(proc, "123").mkdir()
        assertFalse(GuestRuntime.clearForBoot(env, servicesRunning = false, proc = proc))
        assertFalse(GuestRuntime.clearForBoot(env, servicesRunning = false, proc = File(proc, "missing")))
        assertTrue(files.all { it.exists() })
    }

    private fun mode(file: File) = (Files.getAttribute(file.toPath(), "unix:mode") as Int) and 0xfff
}
