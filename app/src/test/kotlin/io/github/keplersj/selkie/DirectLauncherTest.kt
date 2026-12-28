package io.github.keplersj.selkie

import io.github.keplersj.selkie.engine.Bind
import io.github.keplersj.selkie.engine.DroidcEvent
import io.github.keplersj.selkie.engine.DroidcOutcome
import io.github.keplersj.selkie.engine.LauncherSpec
import io.github.keplersj.selkie.engine.NdjsonParser
import io.github.keplersj.selkie.engine.ShellSpec
import io.github.keplersj.selkie.engine.shellSpec
import io.github.keplersj.selkie.proot.DirectLauncher
import io.github.keplersj.selkie.proot.Invocation
import io.github.keplersj.selkie.proot.ProotCommandBuilder
import io.github.keplersj.selkie.proot.RootLauncher
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class DirectLauncherTest {
    private val binds = listOf(Bind("/files/droidc/var", "/var"), Bind("/files/droidc", "/run/droidc/root"))
    private val env = mapOf("DROIDC_ROOT" to "/run/droidc/root", "HOME" to "/root", "TERM" to "xterm-256color")
    private val spec = ShellSpec("/files/droidc/current/rootfs", binds, env, "/root", shims = listOf("/usr/bin/sudo"))
    private val patched = listOf(
        Bind("/files/droidc/direct/abc/ld-linux-aarch64.so.1.200.5", "/usr/lib/ld-linux-aarch64.so.1"),
        Bind("/files/droidc/direct/abc/libc.so.6.900.5", "/usr/lib64/libc.so.6"))
    private val direct = spec.copy(binds = binds + patched,
        launcher = LauncherSpec("direct", "/usr/lib/droidc/guesthook.so", patched.map { it.guest }))

    @Test fun theSpecSaysWhichLauncherItIsFor() {
        val line = """{"event":"result","ok":true,"data":{"rootfs":"/r/current/rootfs","binds":[{"host":"/r/direct/1/libc.so.6.9.5","guest":"/usr/lib64/libc.so.6"}],""" +
            """"launcher":{"kind":"direct","requires_root":false,"link2symlink":true,"hook":"/usr/lib/droidc/guesthook.so","patched":["/usr/lib64/libc.so.6"],"warnings":[]}}}"""
        val s = DroidcOutcome.Success((NdjsonParser.parseLine(line) as DroidcEvent.Result).data).shellSpec()
        assertEquals(LauncherSpec("direct", "/usr/lib/droidc/guesthook.so", listOf("/usr/lib64/libc.so.6")), s.launcher)
        assertTrue(DirectLauncher.usable(s))
        // proot's spec, an engine that names no launcher, and a direct one without the hook's place.
        assertFalse(DirectLauncher.usable(s.copy(launcher = LauncherSpec("proot"))))
        assertFalse(DirectLauncher.usable(s.copy(launcher = null)))
        assertFalse(DirectLauncher.usable(s.copy(launcher = LauncherSpec("direct"))))
        assertFalse(DirectLauncher.usable(null))
    }

    @Test fun terminalsAndRootCommandsRunUnderTheLauncher() {
        val b = ProotCommandBuilder(TestEnv.env(), spec, direct = direct)
        assertTrue(b.usesDirect)
        val shell = b.interactiveShell()
        val proot = ProotCommandBuilder(TestEnv.env(), spec).interactiveShell()
        // proot's command line with the launcher in proot's place...
        assertEquals("/lib/libdroidc-launch.so", shell.argv[4])
        assertEquals(listOf("--kill-on-exit", "--link2symlink", "--l2s-dir", "/files/proot-l2s", "--sysvipc", "-i", "10234:10234",
            "-r", "/files/droidc/current/rootfs", "-w", "/root"), shell.argv.subList(5, 16))
        // ...the patched loader and libc after the image's own binds, and the hook where the launcher preloads it from.
        val expected = proot.argv.toMutableList().apply {
            set(4, "/lib/libdroidc-launch.so")
            // Where new hard links' files go: proot reads the same from PROOT_L2S_DIR.
            addAll(indexOf("--link2symlink") + 1, listOf("--l2s-dir", "/files/proot-l2s"))
            addAll(indexOf("/files/droidc:/run/droidc/root") + 1, listOf(
                "-b", "/files/droidc/direct/abc/ld-linux-aarch64.so.1.200.5:/usr/lib/ld-linux-aarch64.so.1",
                "-b", "/files/droidc/direct/abc/libc.so.6.900.5:/usr/lib64/libc.so.6"))
            addAll(indexOf("/usr/bin/droidc"), listOf(
                "-b", "/lib/libguesthook.so:/usr/lib/droidc/guesthook.so", "--hook", "/usr/lib/droidc/guesthook.so"))
        }
        assertEquals(expected, shell.argv)
        // Nothing of proot's in the environment; the guest's own is as under proot.
        assertTrue(shell.env.keys.none { it.startsWith("PROOT_") })
        assertEquals(proot.env.filterKeys { !it.startsWith("PROOT_") }, shell.env)

        val root = b.spawnServer()
        assertEquals("/lib/libdroidc-launch.so", root.argv[root.argv.indexOf("--") + 1])
        assertTrue(root.argv.containsAll(listOf("-0", "--hook", "/usr/lib/droidc/guesthook.so")))
        assertTrue(root.argv.windowed(2).contains(listOf("-b", "/files/droidc/direct/abc/libc.so.6.900.5:/usr/lib64/libc.so.6")))
        assertTrue(root.env.keys.none { it.startsWith("PROOT_") })
        assertEquals("1", root.env[ProotCommandBuilder.SPAWNER_ASK_ENV])
    }

    @Test fun everythingElseStaysOnProot() {
        val b = ProotCommandBuilder(TestEnv.env(), spec, direct = direct)
        for (inv in listOf(b.userServices(), b.graphicalSession(800, 600), b.hostLink(), b.command(listOf("/bin/true")))) {
            assertEquals("/lib/libproot.so", inv.argv[4])
            assertFalse("--hook" in inv.argv)
            assertFalse(inv.argv.any { it.contains("/direct/") })
            assertEquals("/lib/libproot-loader.so", inv.env["PROOT_LOADER"])
        }
    }

    @Test fun withoutAUsableSpecItIsAllProot() {
        val plain = ProotCommandBuilder(TestEnv.env(), spec)
        for (b in listOf(plain, plain.withDirect(null), plain.withDirect(spec), plain.withDirect(direct.copy(launcher = LauncherSpec("direct"))),
            ProotCommandBuilder(TestEnv.env(), spec, direct = direct).withDirect(null))) {
            assertFalse(b.usesDirect)
            assertEquals(plain.interactiveShell(), b.interactiveShell())
            assertEquals(plain.spawnServer(), b.spawnServer())
        }
        assertEquals(ProotCommandBuilder(TestEnv.env(), spec, direct = direct).interactiveShell(), plain.withDirect(direct).interactiveShell())
        // What a builder was made with stays when the launcher is added.
        val storage = listOf(Bind("/storage/emulated/0", "/run/media/selkie/Internal"))
        val full = ProotCommandBuilder(TestEnv.env(), spec, mapOf("/proc/stat" to File("/files/guest/generated/proc_stat")),
            guestEnv = mapOf("TZ" to "Europe/Oslo"), storage = storage, gpu = false).withDirect(direct).interactiveShell()
        assertTrue(full.argv.containsAll(listOf("/files/guest/generated/proc_stat:/proc/stat", "/storage/emulated/0:/run/media/selkie/Internal")))
        assertEquals("Europe/Oslo", full.env["TZ"])

        // Root mode has its own way in: droidc enter, never either launcher.
        val rooted = ProotCommandBuilder(TestEnv.env().copy(rootMode = true, su = "/sbin/su"), spec,
            root = RootLauncher("/sbin/su", File("/cache/keeper.pid"), seal = false), direct = direct)
        assertFalse(rooted.usesDirect)
        assertFalse(rooted.interactiveShell().argv.any { it.contains("libdroidc-launch.so") })
    }

    @Test fun theSelfTestRunsTheGuestsShellUnderTheLauncher() {
        val test = ProotCommandBuilder(TestEnv.env(), spec).directSelfTest(direct)
        assertEquals("/lib/libdroidc-launch.so", test.argv[4])
        assertEquals(DirectLauncher.selfTest, test.argv.takeLast(3))
        assertTrue(test.argv.containsAll(listOf("--hook", "/usr/lib/droidc/guesthook.so", "/files/droidc/direct/abc/libc.so.6.900.5:/usr/lib64/libc.so.6")))
        assertTrue(test.env.keys.none { it.startsWith("PROOT_") })
        // The command itself is a shell script any /bin/sh runs: what it prints last is the answer.
        val sh = DirectLauncher.selfTest
        assertEquals(listOf("/bin/sh", "-c"), sh.take(2))
        val out = ProcessBuilder(sh).redirectErrorStream(true).start().let { p -> p.inputStream.bufferedReader().readText().also { p.waitFor() } }
        assertEquals(DirectLauncher.OK, out.trim())
    }

    @Test fun passingTakesTheMarkAndACleanExit() {
        assertTrue(DirectLauncher.passed(0, "selkie-direct-ok\n"))
        assertTrue(DirectLauncher.passed(0, "a warning\n selkie-direct-ok \n\n"))
        assertFalse(DirectLauncher.passed(1, "selkie-direct-ok\n"))
        assertFalse(DirectLauncher.passed(null, "selkie-direct-ok\n"))
        assertFalse(DirectLauncher.passed(0, ""))
        assertFalse(DirectLauncher.passed(0, "selkie-direct-ok\nBad system call"))
        assertFalse(DirectLauncher.passed(159, "Bad system call"))
    }

    @Test fun checkingRunsTheCommandAndGivesUpOnOneThatHangs() {
        fun sh(script: String) = Invocation(listOf("/bin/sh", "-c", script), mapOf("PATH" to "/usr/bin:/bin", "MARK" to DirectLauncher.OK))
        assertEquals(true to DirectLauncher.OK, DirectLauncher.check(sh("echo \$MARK")))
        // Its environment is the invocation's and nothing else.
        assertEquals(true to "[]\n${DirectLauncher.OK}", DirectLauncher.check(sh("echo \"[\$HOME]\"; echo \$MARK")))
        assertEquals(false to "died", DirectLauncher.check(sh("echo died >&2; kill -SEGV \$\$")))
        assertEquals(false to DirectLauncher.OK, DirectLauncher.check(sh("echo \$MARK; exit 3")))
        val started = System.nanoTime()
        val (ok, text) = DirectLauncher.check(sh("echo \$MARK; exec sleep 30"), timeoutMs = 300)
        assertFalse(ok)
        assertTrue(text, text.startsWith(DirectLauncher.OK) && text.endsWith("(no answer in 0 s)"))
        assertTrue("gave up at once", System.nanoTime() - started < 10_000_000_000L)
        val (missing, why) = DirectLauncher.check(Invocation(listOf("/nonexistent/launcher"), emptyMap()))
        assertFalse(missing)
        assertTrue(why, why.startsWith("could not start: "))
    }

    @Test fun whereItCannotBeUsed() {
        val dir = Files.createTempDirectory("direct").toFile()
        try {
            val env = TestEnv.env().copy(nativeLibDir = dir, directLauncher = true)
            val features = setOf("gc-plan", DirectLauncher.FEATURE)
            assertFalse(env.hasDirectLauncher)
            assertEquals("This build of Selkie doesn't include the direct launcher", DirectLauncher.unavailable(env, features))
            env.launchBin.writeText("")
            assertFalse("the hook goes with the launcher", env.hasDirectLauncher)
            env.guesthookLib.writeText("")
            assertTrue(env.hasDirectLauncher)
            assertNull(DirectLauncher.unavailable(env, features))
            assertEquals("This container's engine is older than the direct launcher", DirectLauncher.unavailable(env, setOf("gc-plan")))
            assertEquals("This container's engine is older than the direct launcher", DirectLauncher.unavailable(env, null))
            assertEquals("Not used in root mode", DirectLauncher.unavailable(env.copy(rootMode = true, su = "/sbin/su"), features))
            // Root mode that has no su is not root mode.
            assertNull(DirectLauncher.unavailable(env.copy(rootMode = true), features))
            // The launcher is the app's own even with a downloaded engine: it cannot be started through the linker.
            val downloaded = env.copy(engineDir = File("/files/engines/1"))
            assertEquals(File(dir, "libdroidc-launch.so"), downloaded.launchBin)
            assertEquals(File(dir, "libguesthook.so"), downloaded.guesthookLib)
            // The setting is each container's own.
            assertFalse(env.forContainer("work").directLauncher)
        } finally {
            dir.deleteTree()
        }
    }
}
