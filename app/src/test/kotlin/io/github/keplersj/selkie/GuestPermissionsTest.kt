package io.github.keplersj.selkie

import io.github.keplersj.selkie.engine.Bind
import io.github.keplersj.selkie.engine.ShellSpec
import io.github.keplersj.selkie.proot.EnterCommandBuilder
import io.github.keplersj.selkie.proot.GuestFiles
import io.github.keplersj.selkie.proot.ProotCommandBuilder
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

class GuestPermissionsTest {
    private val spec = ShellSpec("/rootfs", listOf(Bind("/state", "/run/droidc/root")),
        mapOf("HOME" to "/root"), "/root")
    private val wrapper = listOf("/system/bin/sh", "-c", "umask 022; exec \"\$@\"", "sh")

    @Test fun everyGuestLaunchSetsTheMaskBeforeItsCommand() {
        val b = ProotCommandBuilder(TestEnv.env(), spec)
        val commands = listOf(
            b.command(listOf("/bin/true")), b.command(listOf("/bin/true"), rootMode = true),
            b.interactiveShell(), b.graphicalSession(800, 600), b.app(listOf("/bin/true")),
            b.userServices(), b.audioOut(), b.hostLink(), b.media(),
        )
        for (inv in commands) {
            val prefix = b.prootArgs(rootMode = "-0" in inv.argv)
            assertEquals(wrapper, inv.argv.take(wrapper.size))
            assertEquals(prefix, inv.argv.drop(wrapper.size).take(prefix.size))
        }
        val enter = EnterCommandBuilder(TestEnv.env().copy(su = "/system/bin/su"), spec)
            .command(listOf("/bin/true"), File("/cache/pid"))
        assertTrue(enter.argv[2], enter.argv[2].contains("; umask 022; exec "))
        // The server creates staging files before launching proot; both must inherit 022.
        val server = b.spawnServer().argv
        assertEquals(wrapper, server.take(wrapper.size))
        val launcher = server.dropWhile { it != "--" }.drop(1)
        assertEquals(b.prootArgs(rootMode = true), launcher)
    }

    @Test fun wrapperOverridesInheritedMaskAndPreservesLiteralArguments() {
        val arguments = listOf("a b", "it's", "\$(touch unwanted)", "; exit 1", "")
        val built = ProotCommandBuilder(TestEnv.env(), spec).command(
            listOf("/bin/sh", "-c", "umask; printf '%s\\0' \"\$@\"", "sh") + arguments,
        ).argv
        // Use the host JVM's POSIX shell in place of Android's /system/bin/sh and proot.
        val command = listOf("/bin/sh") + built.drop(1).take(3) +
            built.drop(wrapper.size + ProotCommandBuilder(TestEnv.env(), spec).prootArgs().size)
        val process = ProcessBuilder(
            listOf("/bin/sh", "-c", "umask 077; exec \"\$@\"", "sh") + command,
        ).start()
        val output = process.inputStream.readBytes().toString(Charsets.UTF_8)
        assertTrue(process.waitFor(10, TimeUnit.SECONDS))
        assertEquals(0, process.exitValue())
        assertEquals(18, output.substringBefore('\n').trim().toInt(8))
        assertEquals(arguments, output.substringAfter('\n').split('\u0000').dropLast(1))
    }

    @Test fun generatedModesAreExplicitAndRepairOldRestrictiveFiles() {
        val dir = Files.createTempDirectory("selkie-permissions").toFile()
        try {
            val env = TestEnv.env().copy(filesDir = File(dir, "files"), cacheDir = File(dir, "cache"))
            val rootfs = File(dir, "rootfs")
            File(rootfs, "etc").mkdirs()
            File(rootfs, "usr/share/zoneinfo/UTC").apply { parentFile.mkdirs(); writeText("TZif") }
            File(rootfs, "usr/lib/locale/en_US.utf8").mkdirs()
            val s = spec.copy(rootfs = rootfs.path)
            val directories = listOf(env.guestTmp, env.guestRun, env.guestShm, env.guestCgroup,
                env.guestGenerated, env.prootTmp, env.prootL2s, env.usbDevDir, env.usbSysDir, env.gamepadDir,
                File(env.guestRun, "droidc"), File(env.guestRun, "droidc/root"),
                File(env.guestRun, "media"), File(env.guestRun, "media/selkie"),
                File(env.guestRun, "media/selkie/Internal"), env.guestRuntimeDir.parentFile,
                env.guestRuntimeDir, File(env.guestGenerated, "empty"))
            repeat(2) {
                val fake = GuestFiles.prepare(env, s, readable = { false }, uptimeSeconds = 1.0, cpus = 1,
                    chmod = { file, mode -> Files.setAttribute(file.toPath(), "unix:mode", mode) },
                    kernel = { GuestFiles.Kernel("6.6", "#1") }, host = { GuestFiles.Host() },
                    extraBinds = listOf(Bind("/storage", "/run/media/selkie/Internal")))
                val identity = GuestFiles.prepareIdentity(env.copy(timeZone = "UTC", locale = "en_US"), s, intArrayOf())
                assertFalse("/etc/localtime" in identity)
                assertEquals("../usr/share/zoneinfo/UTC",
                    Files.readSymbolicLink(File(rootfs, "etc/localtime").toPath()).toString())
                val selinux = GuestFiles.prepareSelinuxHiding(env, read = { "nodev\tproc\n" })
                val files = fake.values + identity.values + selinux.getValue("/proc/filesystems") +
                    File(env.guestGenerated, "resolv.conf") + File(rootfs, "etc/locale.conf") +
                    File(env.guestGenerated, "localtime")
                for (file in files) assertMode(file, "644")
                for (file in directories) {
                    val mode = when (file) {
                        env.guestTmp, env.guestShm -> "1777"
                        env.guestRuntimeDir -> "700"
                        else -> "755"
                    }
                    assertMode(file, mode)
                }
                // Simulate files and directories made by an older build under Android's 077 mask.
                for (file in files.filter { it != File(rootfs, "etc/locale.conf") }) {
                    Files.setAttribute(file.toPath(), "unix:mode", "600".toInt(8))
                }
                for (file in directories) Files.setAttribute(file.toPath(), "unix:mode", "700".toInt(8))
            }
        } finally {
            dir.deleteTree()
        }
    }

    @Test fun localtimeBindFallbackIsReadableAndRepairsOldModes() {
        val dir = Files.createTempDirectory("selkie-localtime-permissions").toFile()
        try {
            val env = TestEnv.env().copy(filesDir = File(dir, "files"), timeZone = "UTC")
            val rootfs = File(dir, "rootfs")
            // A nonempty directory prevents replacement with a symlink.
            File(rootfs, "etc/localtime/keep").apply { parentFile.mkdirs(); writeText("keep") }
            File(rootfs, "usr/share/zoneinfo/UTC").apply { parentFile.mkdirs(); writeText("TZif") }
            repeat(2) {
                val identity = GuestFiles.prepareIdentity(env, spec.copy(rootfs = rootfs.path), intArrayOf())
                val fallback = identity.getValue("/etc/localtime")
                assertFalse(Files.isSymbolicLink(fallback.toPath()))
                assertEquals("TZif", fallback.readText())
                assertMode(fallback, "644")
                Files.setAttribute(fallback.toPath(), "unix:mode", "600".toInt(8))
            }
        } finally {
            dir.deleteTree()
        }
    }

    private fun assertMode(file: File, mode: String) {
        assertEquals(file.path, mode.toInt(8), (Files.getAttribute(file.toPath(), "unix:mode") as Int) and 0xfff)
    }
}
