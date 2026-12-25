package io.github.keplersj.selkie

import io.github.keplersj.selkie.engine.Bind
import io.github.keplersj.selkie.engine.DroidcArgs
import io.github.keplersj.selkie.engine.RootShell
import io.github.keplersj.selkie.engine.ShellSpec
import io.github.keplersj.selkie.proot.EnterCommandBuilder
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

class RootModeTest {
    private val rootEnv = TestEnv.env().copy(rootMode = true, su = "/system/bin/su")
    private val spec = ShellSpec("/files/droidc/current/rootfs",
        listOf(Bind("/files/droidc/var", "/var")),
        mapOf("HOME" to "/root", "TERM" to "xterm-256color"), "/root")

    private val hostile = listOf(
        "quay.io/x/y:it's", "a;reboot", "\$(reboot)", "`reboot`", "a\nreboot", "x y", "", "'", "\"q\"", "\\",
    )

    @Test fun quoteLeavesSafeWordsAlone() {
        assertEquals("/data/app/x/lib/libdroidc.so", RootShell.quote("/data/app/x/lib/libdroidc.so"))
        assertEquals("--links", RootShell.quote("--links"))
        assertEquals("quay.io/centos-bootc/centos-bootc:stream10", RootShell.quote("quay.io/centos-bootc/centos-bootc:stream10"))
        assertEquals("'it'\\''s'", RootShell.quote("it's"))
        assertEquals("''", RootShell.quote(""))
    }

    /** The decisive check: a real POSIX shell gives back exactly the words we put in. */
    @Test fun quotingRoundTripsThroughSh() {
        val sh = File("/bin/sh")
        assumeTrue("needs /bin/sh", sh.canExecute())
        val script = "for a in " + hostile.joinToString(" ") { RootShell.quote(it) } + "; do printf '%s\\0' \"\$a\"; done"
        val p = ProcessBuilder(sh.path, "-c", script).start()
        val out = p.inputStream.readBytes().toString(Charsets.UTF_8)
        assertTrue(p.waitFor(10, TimeUnit.SECONDS))
        assertEquals(hostile, out.split('\u0000').dropLast(1))
    }

    @Test fun suScriptExecsWithCleanEnvAndQuotedRef() {
        val argv = RootShell.su("/system/bin/su",
            DroidcArgs.global(rootEnv, json = true) + DroidcArgs.switch("quay.io/x/y:it's;reboot", insecure = false, root = true),
            linkedMapOf("HOME" to "/files", "PATH" to "/system/bin"), RootShell.PID_ON_STDOUT)
        assertEquals(listOf("/system/bin/su", "-c"), argv.take(2))
        val script = argv[2]
        assertTrue(script, script.startsWith(RootShell.PID_ON_STDOUT + "; exec /system/bin/env -i HOME=/files PATH=/system/bin /lib/libdroidc.so --root /files/droidc --json switch "))
        assertTrue(script, script.contains(" 'quay.io/x/y:it'\\''s;reboot' "))
        assertTrue(script, script.endsWith(" --links auto --apply-ownership"))
    }

    @Test fun suRejectsBadEnvNames() {
        assertThrows(IllegalArgumentException::class.java) {
            RootShell.su("su", listOf("x"), mapOf("A;B" to "1"))
        }
    }

    @Test fun pidLineIsParsedAndOtherLinesAreNot() {
        assertEquals(4242, RootShell.parsePid("{\"event\":\"selkie-pid\",\"pid\":4242}"))
        assertNull(RootShell.parsePid("{\"event\":\"progress\",\"phase\":\"x\"}"))
        assertNull(RootShell.parsePid("{\"event\":\"selkie-pid\",\"pid\":\"1; reboot\"}"))
    }

    /** What the root shell prints is exactly what parsePid reads. */
    @Test fun pidPreamblePrintsAParsableLine() {
        val sh = File("/bin/sh")
        assumeTrue("needs /bin/sh", sh.canExecute())
        val p = ProcessBuilder(sh.path, "-c", RootShell.PID_ON_STDOUT).start()
        val line = p.inputStream.bufferedReader().readLine()
        p.waitFor()
        assertNotNull(line, RootShell.parsePid(line))
    }

    @Test fun switchArgsByMode() {
        assertEquals(listOf("switch", "r", "--links", "link2symlink"), DroidcArgs.switch("r", insecure = false))
        assertEquals(listOf("switch", "r", "--insecure-allow-unsigned", "--links", "auto", "--apply-ownership"),
            DroidcArgs.switch("r", insecure = true, root = true))
        assertEquals(listOf("fix-ownership", "--undo"), DroidcArgs.fixOwnership(undo = true))
    }

    @Test fun findSuPrefersKnownLocationsInOrder() {
        assertEquals("/debug_ramdisk/su", RootShell.findSu { it == "/debug_ramdisk/su" || it == "/su/bin/su" })
        assertNull(RootShell.findSu { false })
        assertNull(RootShell.findSu { throw SecurityException() })
    }

    @Test fun enterSessionArgv() {
        val b = EnterCommandBuilder(rootEnv, spec,
            overlays = mapOf("/proc/filesystems" to File("/files/guest/generated/proc_filesystems")))
        assertEquals(listOf(
            "/lib/libdroidc.so", "--root", "/files/droidc", "enter",
            "--bind", "/lib/libdroidc-guest.so:/usr/bin/droidc",
            "--bind", "/files/guest/generated/resolv.conf:/etc/resolv.conf",
            "--bind", "/files/guest/generated/proc_filesystems:/proc/filesystems",
            "--hostname", "selkie", "--",
            "/usr/bin/droidc", "supervise", "--", "/bin/bash", "-l"),
            b.enterArgs(listOf("/usr/bin/droidc", "supervise", "--", "/bin/bash", "-l")))
        // Sealed, the same command with the flag, before the guest's own.
        val sealed = EnterCommandBuilder(rootEnv, spec, seal = true).enterArgs(listOf("/bin/true"))
        assertEquals(listOf("--hostname", "selkie", "--seal", "--", "/bin/true"), sealed.takeLast(5))
        assertTrue("--seal" !in b.enterArgs(listOf("/bin/true")))
        val inv = b.interactiveShell(File("/cache/root-sessions/s1.pid"))
        assertEquals(listOf("/system/bin/su", "-c"), inv.argv.take(2))
        assertTrue(inv.argv[2], inv.argv[2].startsWith("echo $$ > /cache/root-sessions/s1.pid; umask 022; exec /system/bin/env -i "))
        assertEquals("xterm-256color", inv.env["TERM"])
        assertEquals("/system/bin:/system/xbin", inv.env["PATH"])
    }

    @Test fun aWholeSessionSharesOneRootContainer() {
        val keeperPid = File("/cache/root-sessions/keeper.pid")
        val b = io.github.keplersj.selkie.proot.ProotCommandBuilder(rootEnv, spec,
            overlays = mapOf("/proc/filesystems" to File("/files/guest/generated/proc_filesystems")),
            guestEnv = mapOf("TZ" to "Europe/Berlin", "LD_PRELOAD" to "/x.so"),
            root = io.github.keplersj.selkie.proot.RootLauncher("/system/bin/su", keeperPid, seal = true))
        // The keeper makes the container: Selkie's /run and /tmp, sealed, and its pid on file.
        val keeper = b.userServices()
        assertEquals(listOf("/system/bin/su", "-c"), keeper.argv.take(2))
        val script = keeper.argv[2]
        assertTrue(script, script.startsWith("echo $$ > /cache/root-sessions/keeper.pid; umask 022; exec /system/bin/env -i "))
        for (part in listOf(" enter --bind /lib/libdroidc-guest.so:/usr/bin/droidc ",
            " --bind /files/guest/run:/run --bind /files/guest/tmp:/tmp --hostname selkie --seal ",
            " --env TZ=Europe/Berlin ", " -- /usr/bin/droidc user-services --systemd auto --stay")) {
            assertTrue("$part in $script", part in script)
        }
        assertTrue(script, "--join" !in script && "LD_PRELOAD" !in script && "proot" !in script)
        // Everything else joins it by that file, with nothing of its own to bind or seal.
        val link = b.hostLink().argv[2]
        assertTrue(link, link.startsWith("umask 022; exec /system/bin/env -i "))
        assertTrue(link, " enter --join /cache/root-sessions/keeper.pid --env " in link)
        assertTrue(link, link.endsWith(" -- /usr/bin/droidc supervise -- /usr/bin/droidc host-link"))
        assertTrue(link, "--bind" !in link && "--seal" !in link && "DROIDC_USER_SERVICES_WAIT=" in link)
        // A terminal records its own root pid, so closing it doesn't take the container along.
        val shell = b.interactiveShell(File("/cache/root-sessions/s1.pid")).argv[2]
        assertTrue(shell, shell.startsWith("echo $$ > /cache/root-sessions/s1.pid; umask 022; exec "))
        assertTrue(shell, " enter --join /cache/root-sessions/keeper.pid " in shell)
        // The desktop and apps join it too, in the runtime directory Selkie's compositor listens in.
        val desktop = b.graphicalSession(1280, 800, pidFile = File("/cache/root-sessions/desktop.pid")).argv[2]
        assertTrue(desktop, desktop.startsWith("echo $$ > /cache/root-sessions/desktop.pid; umask 022; exec "))
        assertTrue(desktop, " --env XDG_RUNTIME_DIR=/run/user/${rootEnv.uid} " in desktop && " --env WAYLAND_DISPLAY=wayland-0 " in desktop)
        assertTrue(desktop, " -- /usr/bin/droidc supervise --session --systemd auto --width 1280 --height 800 " in desktop)
        val beside = b.app(listOf("gnome-text-editor"), display = "wayland-2").argv[2]
        assertTrue(beside, " --env WAYLAND_DISPLAY=wayland-2 " in beside && beside.endsWith(" -- gnome-text-editor"))
        assertTrue(script, " --env XDG_RUNTIME_DIR=/run/user/${rootEnv.uid} " in script)
        // Unsealed where the engine can't: the same container, without the flag.
        val plain = io.github.keplersj.selkie.proot.ProotCommandBuilder(rootEnv, spec,
            root = io.github.keplersj.selkie.proot.RootLauncher("/system/bin/su", keeperPid, seal = false)).userServices().argv[2]
        assertTrue(plain, "--seal" !in plain && " --hostname selkie " in plain)
        assertEquals(listOf("/system/bin/su", "-c", "find /files/guest/run -mindepth 1 -delete; find '/files/a b/tmp' -mindepth 1 -delete"),
            RootShell.clear("/system/bin/su", listOf(File("/files/guest/run"), File("/files/a b/tmp"))))
    }

    @Test fun downloadedEnterPassesLauncherEnvironment() {
        val env = rootEnv.copy(engineDir = File("/files/engines/sha256-example"))
        val script = EnterCommandBuilder(env, spec).interactiveShell(File("/cache/session.pid")).argv[2]
        assertTrue(script, script.contains("DROIDC_SELF=/files/engines/sha256-example/libdroidc.so"))
        assertTrue(script, script.contains("DROIDC_LAUNCHER=/system/bin/linker64"))
        assertTrue(script, script.contains("/system/bin/linker64 /files/engines/sha256-example/libdroidc.so"))
    }

    @Test fun killFromFileQuotesThePath() {
        val argv = RootShell.killFromFile("su", File("/cache/root sessions/a'b.pid"))
        assertEquals("[ -s '/cache/root sessions/a'\\''b.pid' ] && kill -TERM \"\$(cat '/cache/root sessions/a'\\''b.pid')\"; " +
            "rm -f '/cache/root sessions/a'\\''b.pid'", argv[2])
    }

    @Test fun useRootNeedsSu() {
        assertTrue(rootEnv.useRoot)
        assertFalse(rootEnv.copy(su = null).useRoot)
        assertFalse(TestEnv.env().copy(su = "/system/bin/su").useRoot)
    }
}
