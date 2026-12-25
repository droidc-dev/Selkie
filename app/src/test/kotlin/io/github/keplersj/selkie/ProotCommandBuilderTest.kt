package io.github.keplersj.selkie

import io.github.keplersj.selkie.engine.Bind
import io.github.keplersj.selkie.engine.ShellSpec
import io.github.keplersj.selkie.gpu.VenusServer
import io.github.keplersj.selkie.platform.PhantomProcessCheck
import io.github.keplersj.selkie.platform.PhantomProcessCheck.State
import io.github.keplersj.selkie.proot.GuestFiles
import io.github.keplersj.selkie.proot.ProotCommandBuilder
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ProotCommandBuilderTest {
    private val spec = ShellSpec("/files/droidc/current/rootfs",
        listOf(Bind("/files/droidc/var", "/var"), Bind("/files/droidc", "/run/droidc/root")),
        mapOf("DROIDC_ROOT" to "/run/droidc/root", "HOME" to "/root", "TERM" to "xterm-256color"), "/root")

    @Test fun normalSessionArgv() {
        val b = ProotCommandBuilder(TestEnv.env(), spec, mapOf("/proc/stat" to File("/files/guest/generated/proc_stat")))
        val inv = b.interactiveShell()
        assertEquals(listOf(
            "/system/bin/sh", "-c", "umask 022; exec \"\$@\"", "sh",
            "/lib/libproot.so", "--kill-on-exit", "--link2symlink", "--sysvipc", "-i", "10234:10234",
            "-r", "/files/droidc/current/rootfs", "-w", "/root",
            "-b", "/files/guest/dev:/dev",
            "-b", "/dev/null:/dev/null", "-b", "/dev/zero:/dev/zero",
            "-b", "/dev/random:/dev/random", "-b", "/dev/urandom:/dev/urandom",
            "-b", "/dev/tty:/dev/tty", "-b", "/dev/ptmx:/dev/ptmx", "-b", "/dev/pts:/dev/pts",
            "-b", "/proc:/proc", "-b", "/sys:/sys",
            "-b", "/lib/libdroidc-guest.so:/usr/bin/droidc",
            "-b", "/lib/libcgshim.so:/usr/lib/droidc/cgshim.so",
            "-b", "/lib/libifshim.so:/usr/lib/droidc/ifshim.so",
            "-b", "/lib/libusbshim.so:/usr/lib/droidc/usbshim.so",
            "-b", "/files/guest/cgroup:/sys/fs/cgroup",
            "-b", "/files/guest/tmp:/tmp", "-b", "/files/guest/run:/run", "-b", "/files/guest/shm:/dev/shm",
            "-b", "/files/proot-l2s:/files/proot-l2s",
            "-b", "/files/guest/generated/resolv.conf:/etc/resolv.conf",
            "-b", "/files/usb/dev:/dev/bus/usb", "-b", "/files/usb/sys:/sys/bus/usb/devices",
            "-b", "/files/gamepad:/dev/input",
            "-b", "/files/pci-sys:/sys/bus/pci/devices",
            "-b", "/files/guest/generated/proc_stat:/proc/stat",
            "-b", "/files/droidc/var:/var", "-b", "/files/droidc:/run/droidc/root",
            "/usr/bin/droidc", "supervise", "--", "/bin/bash", "-l"), inv.argv)
        assertEquals("/lib/libproot-loader.so", inv.env["PROOT_LOADER"])
        assertEquals("/cache/proot-tmp", inv.env["PROOT_TMP_DIR"])
        assertEquals("/files/proot-l2s", inv.env["PROOT_L2S_DIR"])
        assertEquals("/run/droidc/root", inv.env["DROIDC_ROOT"])
        assertEquals("selkie-10234-usb", inv.env["DROIDC_USB_SOCKET"])
        assertEquals("/files/gamepad", inv.env["PROOT_EVDEV"])
    }

    @Test fun anAppInTheDesktopWaitsForItsDisplayAndJoinsIt() {
        val inv = ProotCommandBuilder(TestEnv.env(), spec).inDesktop(listOf("gnome-text-editor", "a b"))
        assertEquals(listOf("/bin/sh", "-c", ProotCommandBuilder.WAIT_FOR_DESKTOP, "selkie", "gnome-text-editor", "a b"), inv.argv.takeLast(6))
        // The desktop's own display, not Selkie's compositor.
        assertNull(inv.env["WAYLAND_DISPLAY"])

        val run = Files.createTempDirectory("desktop").toFile()
        val record = File(run, ProotCommandBuilder.DESKTOP_RECORD)
        try {
            val p = ProcessBuilder("/bin/sh", "-c", ProotCommandBuilder.WAIT_FOR_DESKTOP.replace("/usr/bin/droidc supervise --", "printf '%s|'"),
                "selkie", "gnome-text-editor", "a b").apply { environment()["XDG_RUNTIME_DIR"] = run.path }.start()
            assertFalse(p.waitFor(300, java.util.concurrent.TimeUnit.MILLISECONDS))
            record.parentFile!!.mkdirs(); record.writeText("")
            assertEquals("gnome-text-editor|a b|", p.inputStream.readBytes().decodeToString())
        } finally { record.delete(); record.parentFile?.delete(); run.delete() }
    }

    @Test fun theGpuIsOfferedOnlyByABuildThatHasTheRenderServer() {
        val without = ProotCommandBuilder(TestEnv.env(), spec).interactiveShell()
        assertFalse(without.argv.any { it.endsWith(":/run/selkie-gpu") })
        assertNull(without.env["SELKIE_VENUS_SOCKET"])

        val dir = Files.createTempDirectory("venus").toFile()
        try {
            val lib = File(dir, "lib").apply { mkdirs() }
            File(lib, "libvirgl_test_server.so").writeText("")
            val env = TestEnv.env().copy(nativeLibDir = lib, filesDir = File(dir, "files"), cacheDir = File(dir, "cache"))
            // Half a render server is none.
            assertFalse(env.hasVenus)
            File(lib, "libvirgl_render_server.so").writeText("")
            assertTrue(env.hasVenus)
            val inv = ProotCommandBuilder(env, spec).interactiveShell()
            assertTrue(inv.argv.windowed(2).contains(listOf("-b", "${env.gpuDir.path}:/run/selkie-gpu")))
            assertEquals("/run/selkie-gpu/vtest.sock", inv.env["SELKIE_VENUS_SOCKET"])
            // Not to a container whose image nobody vouched for, nor to its fake-root commands.
            val untrusted = ProotCommandBuilder(env, spec, gpu = false)
            for (i in listOf(untrusted.interactiveShell(), untrusted.spawnServer())) {
                assertFalse(i.argv.any { it.endsWith(":/run/selkie-gpu") })
                assertNull(i.env["SELKIE_VENUS_SOCKET"])
            }
            // A session opts in; nothing makes Venus every program's Vulkan.
            assertNull(inv.env["VN_DEBUG"]); assertNull(inv.env["VK_DRIVER_FILES"]); assertNull(inv.env["VTEST_SOCKET_NAME"])

            assertEquals(listOf(File(lib, "libvirgl_test_server.so").path, "--venus", "--no-virgl", "--no-fork",
                "--multi-clients", "--socket-path", File(dir, "files/gpu/vtest.sock").path), VenusServer.command(env))
            assertEquals(File(lib, "libvirgl_render_server.so").path, VenusServer.environment(env)["RENDER_SERVER_EXEC_PATH"])
            // A socket left by a server that died would refuse the next one's bind.
            env.gpuDir.mkdirs(); env.venusSocket.writeText("")
            VenusServer.prepare(env)
            assertFalse(env.venusSocket.exists())
            assertTrue(env.gpuDir.isDirectory)
        } finally {
            dir.deleteTree()
        }
    }

    @Test fun gameModeExampleIsAJsonCommandThatKeepsGamescopeOnSoftwareAndItsGameOnTheGpu() {
        val exec = kotlinx.serialization.json.Json.decodeFromString<List<String>>(io.github.keplersj.selkie.ui.GAME_MODE_EXEC)
        assertEquals(listOf("sh", "-c"), exec.take(2))
        val (gamescope, game) = exec[2].split(" --steam -- ").also { assertEquals(2, it.size) }
        assertTrue(gamescope.contains("VK_DRIVER_FILES=\$d/lvp_icd.\$m.json exec gamescope") && !gamescope.contains("VN_DEBUG"))
        assertTrue(game.contains("VN_DEBUG=vtest") && game.contains("VTEST_SOCKET_NAME=\$SELKIE_VENUS_SOCKET") &&
            game.contains("VK_DRIVER_FILES=\$v") && game.contains("MESA_VK_WSI_DEBUG=sw") && game.contains("DISABLE_GAMESCOPE_WSI=1"))
        // Steam's own bubblewrap needs user namespaces, so it gets droidc's stand-in.
        assertTrue(game.contains(" PRESSURE_VESSEL_BWRAP=/usr/bin/bwrap BWRAP=/usr/bin/bwrap "))
        // Steam is an x86 program: on arm64 it starts under FEX with the x86 Venus driver files.
        assertTrue(gamescope.contains("set -- FEXBash -c 'steam -gamepadui -steamos3'") &&
            gamescope.contains("v=\$d/virtio_icd.x86_64.json:\$d/virtio_icd.i686.json") &&
            gamescope.contains("v=\$d/virtio_icd.\$m.json"))
    }

    @Test fun the32BitLoaderIsNamedOnlyWhereItIsBuilt() {
        val dir = java.nio.file.Files.createTempDirectory("loader32").toFile()
        try {
            val env = TestEnv.env().copy(nativeLibDir = dir)
            val b = ProotCommandBuilder(env, spec)
            fun envs() = listOf(b.command(listOf("/bin/true")).env, b.spawnServer().env)
            for (e in envs()) assertFalse("PROOT_LOADER_32" in e)
            env.prootLoader32.writeText("")
            for (e in envs()) assertEquals(env.prootLoader32.path, e["PROOT_LOADER_32"])
        } finally {
            dir.deleteTree()
        }
    }

    @Test fun hardLinkStoreIsReachableAtItsRecordedPathInEveryLauncher() {
        val env = TestEnv.env().copy(filesDir = File("/data/user/0/io.github.keplersj.selkie/files"))
        for (container in listOf(env, env.forContainer("work"))) {
            val b = ProotCommandBuilder(container, spec)
            for (inv in listOf(b.command(listOf("/bin/true")), b.command(listOf("/bin/true"), rootMode = true), b.spawnServer())) {
                val path = inv.env.getValue("PROOT_L2S_DIR")
                assertEquals(env.prootL2s.path, path)
                assertTrue("hard-link targets must resolve inside the guest",
                    inv.argv.windowed(2).contains(listOf("-b", "$path:$path")))
            }
        }
    }

    @Test fun sharedStorageIsBoundAfterTheImagesBinds() {
        val storage = listOf(Bind("/storage/emulated/0", "/run/media/selkie/Internal"))
        val args = ProotCommandBuilder(TestEnv.env(), spec, storage = storage).prootArgs()
        val i = args.indexOf("/storage/emulated/0:/run/media/selkie/Internal")
        assertTrue(i > args.indexOf("/files/droidc:/run/droidc/root"))
        assertEquals("-b", args[i - 1])
    }

    @Test fun sharedStorageMountPointsAreMadeInTheWritableRun() {
        val dir = Files.createTempDirectory("selkie-storage").toFile()
        try {
            val env = TestEnv.env().copy(filesDir = File(dir, "files"), cacheDir = File(dir, "cache"))
            GuestFiles.prepare(env, spec, readable = { true }, uptimeSeconds = 1.0, cpus = 1, chmod = { _, _ -> },
                extraBinds = listOf(Bind("/storage/emulated/0", "/run/media/selkie/Internal"), Bind("/storage/emulated/0/a", "/mnt/a")))
            assertTrue(File(env.guestRun, "media/selkie/Internal").isDirectory)
        } finally { dir.deleteTree() }
    }

    @Test fun rootModeOpensTheRealUsbNodes() {
        val usb = Files.createTempDirectory("selkie-host-usb").toFile()
        try {
            val args = ProotCommandBuilder(TestEnv.env(), spec, hostUsbDir = usb).prootArgs(rootMode = true)
            assertTrue("${usb.path}:/dev/bus/usb" in args)
            assertFalse(args.any { it.startsWith("/files/usb/") })
            assertTrue("/files/guest/dev:/dev" in args)
            assertFalse("/dev:/dev" in args)
            assertTrue("/lib/libusbshim.so:/usr/lib/droidc/usbshim.so" in args)
            val withoutUsb = ProotCommandBuilder(TestEnv.env(), spec, hostUsbDir = File(usb, "absent"))
            assertFalse(withoutUsb.prootArgs(rootMode = true).any { it.endsWith(":/dev/bus/usb") })
        } finally { usb.deleteTree() }
    }

    @Test fun guestDeviceTreeContainsOnlyBindTargetsAndStandardFdLinks() {
        val dir = Files.createTempDirectory("selkie-dev").toFile()
        try {
            val env = TestEnv.env().copy(filesDir = File(dir, "files"), cacheDir = File(dir, "cache"))
                .forContainer("work")
            val dev = File(env.filesDir, "c/work/dev")
            repeat(2) {
                GuestFiles.prepare(env, spec, readable = { true }, uptimeSeconds = 1.0, cpus = 1, chmod = { _, _ -> })
            }
            val nodes = setOf("null", "zero", "random", "urandom", "tty", "ptmx")
            val dirs = setOf("pts", "shm", "bus", "input")
            val links = mapOf("fd" to "/proc/self/fd", "stdin" to "/proc/self/fd/0",
                "stdout" to "/proc/self/fd/1", "stderr" to "/proc/self/fd/2")
            assertEquals(nodes + dirs + links.keys, dev.list()!!.toSet())
            assertTrue(nodes.all { File(dev, it).isFile })
            assertTrue(dirs.all { File(dev, it).isDirectory })
            assertTrue(File(dev, "bus/usb").isDirectory)
            for ((name, target) in links) {
                assertEquals(target, Files.readSymbolicLink(File(dev, name).toPath()).toString())
            }
            assertTrue("${dev.path}:/dev" in ProotCommandBuilder(env, spec).prootArgs())
        } finally { dir.deleteTree() }
    }

    @Test fun anAppRunsOnItsOwnInTheCompositor() {
        val inv = ProotCommandBuilder(TestEnv.env(), spec).app(listOf("gnome-text-editor", "--new-window"))
        assertEquals(listOf("/usr/bin/droidc", "supervise", "--systemd", "auto", "--", "gnome-text-editor", "--new-window"),
            inv.argv.takeLast(7))
        assertEquals("wayland-0", inv.env["WAYLAND_DISPLAY"])
        assertEquals("wayland", inv.env["GDK_BACKEND"])
        assertEquals("10", inv.env["DROIDC_USER_SERVICES_WAIT"])
        assertEquals("1", inv.env["LIBGL_ALWAYS_SOFTWARE"])
    }

    @Test fun sessionsJoinTheContainersUserServices() {
        val b = ProotCommandBuilder(TestEnv.env(), spec)
        assertEquals("10", b.interactiveShell().env["DROIDC_USER_SERVICES_WAIT"])
        assertEquals("10", b.graphicalSession(800, 600).env["DROIDC_USER_SERVICES_WAIT"])
        val keeper = b.userServices()
        assertEquals(listOf("/usr/bin/droidc", "user-services", "--systemd", "auto", "--stay"), keeper.argv.takeLast(5))
        assertTrue("--kill-on-exit" in keeper.argv)
        assertNull(keeper.env["DROIDC_USER_SERVICES_WAIT"])
        // The user manager starts the desktop's services, so it gets the session's settings.
        assertEquals("1", keeper.env["LIBGL_ALWAYS_SOFTWARE"])
        assertEquals("pipewire-0-manager", keeper.env["PIPEWIRE_REMOTE"])
    }

    @Test fun shimsAreTheGuestDroidcAndAskTheSpawner() {
        val env = TestEnv.env()
        val shims = listOf("/usr/bin/sudo", "/usr/bin/su", "/usr/bin/pkexec")
        val b = ProotCommandBuilder(env, spec.copy(shims = shims))
        val inv = b.interactiveShell()
        for (s in shims) assertTrue("$s not bound", inv.argv.windowed(2).contains(listOf("-b", "/lib/libdroidc-guest.so:$s")))
        assertEquals(env.spawnerSocket, inv.env["DROIDC_SPAWNER"])
        assertTrue(b.hasShims)

        val server = b.spawnServer()
        val launcher = server.argv.dropWhile { it != "--" }.drop(1)
        assertEquals(listOf("/lib/libdroidc.so", "spawn-server", "--socket", env.spawnerSocket, "--uid", "10234", "--"),
            server.argv.drop(4).take(7))
        assertEquals(b.prootArgs(rootMode = true), launcher)
        assertEquals("/lib/libproot-loader.so", server.env["PROOT_LOADER"])
        assertEquals("the sandboxes it starts keep their hard links in the same place", "/files/proot-l2s", server.env["PROOT_L2S_DIR"])
        assertNull("the server's own environment is the host's, not the guest's", server.env["DROIDC_ROOT"])
        // Selkie asks the person before each root command; only tests run it without asking.
        assertEquals("1", server.env["DROIDC_SPAWNER_ASK"])
        assertNull(b.spawnServer(ask = false).env["DROIDC_SPAWNER_ASK"])
    }

    @Test fun downloadedSpawnServerUsesLinkerAndLauncherEnvironment() {
        val env = TestEnv.env().copy(engineDir = File("/files/engines/sha256-example"))
        val inv = ProotCommandBuilder(env, spec).spawnServer()
        assertEquals(listOf("/system/bin/linker64", "/files/engines/sha256-example/libdroidc.so", "spawn-server"),
            inv.argv.drop(4).take(3))
        assertEquals("/files/engines/sha256-example/libdroidc.so", inv.env["DROIDC_SELF"])
        assertEquals("/system/bin/linker64", inv.env["DROIDC_LAUNCHER"])
    }

    @Test fun noShimsNoSpawner() {
        val b = ProotCommandBuilder(TestEnv.env(), spec)
        assertFalse(b.hasShims)
        assertNull(b.interactiveShell().env["DROIDC_SPAWNER"])
        assertFalse(b.interactiveShell().argv.any { it.endsWith(":/usr/bin/sudo") })
    }

    @Test fun spawnerSocketsDifferByContainer() {
        assertNotEquals(TestEnv.env().spawnerSocket, TestEnv.env().forContainer("work").spawnerSocket)
    }

    @Test fun allProotLaunchersUseTheContainerHostname() {
        val env = TestEnv.env()
        for ((container, hostname) in listOf(env to "selkie", env.forContainer("work") to "work")) {
            val b = ProotCommandBuilder(container, spec.copy(env = spec.env + ("PROOT_HOSTNAME" to "image")))
            assertEquals(hostname, b.interactiveShell().env["PROOT_HOSTNAME"])
            assertEquals(hostname, b.command(listOf("/bin/true"), rootMode = true).env["PROOT_HOSTNAME"])
            assertEquals(hostname, b.spawnServer().env["PROOT_HOSTNAME"])
        }
    }

    @Test fun rootModeUsesDashZero() {
        val a = ProotCommandBuilder(TestEnv.env(), spec).prootArgs(rootMode = true)
        assertTrue("-0" in a); assertFalse("-i" in a); assertTrue("--link2symlink" in a)
    }

    @Test fun commandAppended() {
        val inv = ProotCommandBuilder(TestEnv.env(), spec).command(listOf("/bin/sh", "-c", "id"))
        assertEquals(listOf("/bin/sh", "-c", "id"), inv.argv.takeLast(3))
    }

    @Test fun guestFilesFakeUnreadableEntriesAndAlwaysOverrideProcHostname() {
        val dir = Files.createTempDirectory("selkie").toFile()
        val env = TestEnv.env().copy(filesDir = File(dir, "files"), cacheDir = File(dir, "cache"), dns = listOf("8.8.4.4"))
        val fake = GuestFiles.prepare(env, spec, readable = { it != "/proc/stat" && it != "/proc/loadavg" }, uptimeSeconds = 100.0, cpus = 2)
        assertEquals(setOf("/proc/stat", "/proc/loadavg", "/proc/sys/kernel/hostname"), fake.keys)
        assertEquals("selkie\n", fake.getValue("/proc/sys/kernel/hostname").readText())
        assertTrue(fake.getValue("/proc/stat").readText().startsWith("cpu "))
        assertEquals("nameserver 8.8.4.4\n", File(env.guestGenerated, "resolv.conf").readText())
        assertTrue(File(env.guestRun, "droidc/root").isDirectory)
        dir.deleteTree()
    }

    @Test fun identityAddsAppUserOnce() {
        val base = "root:x:0:0:Super User:/root:/bin/bash\n"
        val out = GuestFiles.passwdWithUser(base, 10234, 10234, "/root")
        assertEquals(base + "selkie:x:10234:10234:Selkie:/root:/bin/bash\n", out)
        assertEquals(out, GuestFiles.passwdWithUser(out, 10234, 10234, "/root"))
        assertEquals("root:x:0:\nselkie:x:10234:\n", GuestFiles.groupWithGid("root:x:0:\n", 10234))
        assertEquals("selkie:x:10234:\n", GuestFiles.groupWithGid("", 10234))
    }

    @Test fun selinuxfsIsHiddenFromProcFilesystems() {
        val host = "nodev\tsysfs\nnodev\tselinuxfs\nnodev\tproc\n\text4\n"
        assertEquals("nodev\tsysfs\nnodev\tproc\n\text4\n", GuestFiles.withoutSelinuxfs(host))
    }

    @Test fun selinuxHidingFallsBackWhenHostProcFilesystemsUnreadable() {
        val dir = Files.createTempDirectory("selkie").toFile()
        val env = TestEnv.env().copy(filesDir = File(dir, "files"), cacheDir = File(dir, "cache"))
        val m = GuestFiles.prepareSelinuxHiding(env, read = { throw java.io.IOException("EACCES") })
        val text = m.getValue("/proc/filesystems").readText()
        assertTrue(text.contains("proc")); assertFalse(text.contains("selinuxfs"))
        assertTrue(m.getValue("/sys/fs/selinux").isDirectory)
        dir.deleteTree()
    }

    @Test fun identityFilesAreBound() {
        val id = mapOf("/etc/passwd" to File("/files/guest/generated/passwd"), "/etc/group" to File("/files/guest/generated/group"))
        val a = ProotCommandBuilder(TestEnv.env(), spec, overlays = id).prootArgs()
        assertTrue("/files/guest/generated/passwd:/etc/passwd" in a)
        assertTrue("/files/guest/generated/group:/etc/group" in a)
    }

    @Test fun deviceEnvFillsGapsButImageWins() {
        val image = spec.copy(env = spec.env + ("LANG" to "de_DE.UTF-8"))
        val e = ProotCommandBuilder(TestEnv.env(), image,
            guestEnv = mapOf("TZ" to "America/Denver", "LANG" to "en_US.UTF-8")).environment()
        assertEquals("America/Denver", e["TZ"])
        assertEquals("de_DE.UTF-8", e["LANG"])
    }

    @Test fun guestLangNeedsTheLocaleInTheImage() {
        val root = Files.createTempDirectory("rootfs").toFile()
        assertEquals("C.UTF-8", GuestFiles.guestLang(root, "en_US"))
        File(root, "usr/lib/locale/en_US.utf8").mkdirs()
        assertEquals("en_US.UTF-8", GuestFiles.guestLang(root, "en_US"))
        assertEquals("C.UTF-8", GuestFiles.guestLang(root, "fr_FR"))
        File(root, "usr/lib/locale/locale-archive").writeText("")
        assertEquals("fr_FR.UTF-8", GuestFiles.guestLang(root, "fr_FR"))
        assertEquals("C.UTF-8", GuestFiles.guestLang(root, ""))
        assertEquals("C.UTF-8", GuestFiles.guestLang(root, "en_US.UTF-8;rm"))
        root.deleteTree()
    }

    @Test fun zoneIdsStayInsideZoneinfo() {
        assertTrue(GuestFiles.isZoneId("America/Denver"))
        assertTrue(GuestFiles.isZoneId("Etc/GMT+7"))
        assertTrue(GuestFiles.isZoneId("UTC"))
        assertFalse(GuestFiles.isZoneId("../../etc/shadow"))
        assertFalse(GuestFiles.isZoneId("/etc/passwd"))
        assertFalse(GuestFiles.isZoneId(""))
    }

    @Test fun identityAddsHostnameAndLocaltime() {
        val dir = Files.createTempDirectory("selkie").toFile()
        val rootfs = File(dir, "rootfs").apply { File(this, "etc").mkdirs() }
        File(rootfs, "usr/share/zoneinfo/America").mkdirs()
        File(rootfs, "usr/share/zoneinfo/America/Denver").writeText("TZif-denver")
        val s = spec.copy(rootfs = rootfs.path)
        val env = TestEnv.env().copy(filesDir = File(dir, "files"), cacheDir = File(dir, "cache"),
            timeZone = "America/Denver")
        val m = GuestFiles.prepareIdentity(env, s)
        assertEquals("selkie\n", m.getValue("/etc/hostname").readText())
        val localtime = File(rootfs, "etc/localtime")
        assertEquals("../usr/share/zoneinfo/America/Denver",
            Files.readSymbolicLink(localtime.toPath()).toString())
        assertEquals("TZif-denver", localtime.readText())
        assertFalse("a bind would dereference the symlink", "/etc/localtime" in m)
        assertEquals("America/Denver\n", m.getValue("/etc/timezone").readText())
        val work = GuestFiles.prepareIdentity(env.forContainer("work").copy(timeZone = "Mars/Olympus"), s)
        assertEquals("work\n", work.getValue("/etc/hostname").readText())
        assertFalse("no tzdata for it" , "/etc/localtime" in work)
        assertEquals("Mars/Olympus\n", work.getValue("/etc/timezone").readText())
        assertEquals(mapOf("TZ" to "Mars/Olympus", "LANG" to "C.UTF-8"),
            GuestFiles.guestEnv(env.forContainer("work").copy(timeZone = "Mars/Olympus"), s))
        val tab = env.copy(device = io.github.keplersj.selkie.engine.DeviceInfo("tablet", "Samsung", "SM-X930"))
        assertEquals(
            mapOf("TZ" to "America/Denver", "LANG" to "C.UTF-8", "DROIDC_CHASSIS" to "tablet",
                "DROIDC_HARDWARE_VENDOR" to "Samsung", "DROIDC_HARDWARE_MODEL" to "SM-X930"),
            GuestFiles.guestEnv(tab, s))
        dir.deleteTree()
    }

    @Test fun generatedHostsPreservesImageEntriesAndAddsBothLoopbacks() {
        val dir = Files.createTempDirectory("selkie-hosts").toFile()
        try {
            val rootfs = File(dir, "rootfs")
            val imageHosts = File(rootfs, "etc/hosts").apply { parentFile.mkdirs() }
            val base = "127.0.0.1 localhost\n::1 localhost\n192.0.2.1 image-alias # keep me"
            imageHosts.writeText(base)
            val s = spec.copy(rootfs = rootfs.path)
            val default = TestEnv.env().copy(filesDir = File(dir, "files"), cacheDir = File(dir, "cache"))
            for ((env, name) in listOf(default to "selkie", default.forContainer("work") to "work")) {
                val identity = GuestFiles.prepareIdentity(env, s, intArrayOf())
                val hosts = identity.getValue("/etc/hosts")
                assertEquals("127.0.0.1\t$name\n::1\t$name\n$base", hosts.readText())
                assertTrue(ProotCommandBuilder(env, s, overlays = identity).prootArgs()
                    .contains("${hosts.path}:/etc/hosts!"))
            }
            assertEquals(base, imageHosts.readText())
            imageHosts.delete()
            val outside = File(dir, "outside").apply { writeText("not an image file") }
            Files.createSymbolicLink(imageHosts.toPath(), outside.toPath())
            val fallback = GuestFiles.prepareIdentity(default, s, intArrayOf()).getValue("/etc/hosts")
            assertEquals("127.0.0.1\tselkie\n::1\tselkie\n", fallback.readText())
        } finally {
            dir.deleteTree()
        }
    }

    @Test fun localtimeUpdatesTheZoneWithoutFollowingTheOldLink() {
        val dir = Files.createTempDirectory("selkie-timezone").toFile()
        val rootfs = File(dir, "rootfs").apply { File(this, "etc").mkdirs() }
        val zones = File(rootfs, "usr/share/zoneinfo/America").apply { mkdirs() }
        val denver = File(zones, "Denver").apply { writeText("TZif-denver") }
        File(zones, "New_York").writeText("TZif-new-york")
        val env = TestEnv.env().copy(filesDir = File(dir, "files"), timeZone = "America/Denver")
        val s = spec.copy(rootfs = rootfs.path)
        val localtime = File(rootfs, "etc/localtime").apply { writeText("old-localtime") }

        GuestFiles.prepareIdentity(env, s, intArrayOf())
        val updated = GuestFiles.prepareIdentity(env.copy(timeZone = "America/New_York"), s, intArrayOf())

        assertEquals("../usr/share/zoneinfo/America/New_York",
            Files.readSymbolicLink(localtime.toPath()).toString())
        assertEquals("TZif-new-york", localtime.readText())
        assertEquals("TZif-denver", denver.readText())
        assertEquals("America/New_York\n", updated.getValue("/etc/timezone").readText())
        assertFalse("/etc/localtime" in updated)
        dir.deleteTree()
    }

    @Test fun missingZoneinfoKeepsRegularLocaltimeAndTerminalTZ() {
        val dir = Files.createTempDirectory("selkie-timezone-fallback").toFile()
        val rootfs = File(dir, "rootfs").apply { File(this, "etc").mkdirs() }
        val localtime = File(rootfs, "etc/localtime").apply { writeText("TZif-fallback") }
        val env = TestEnv.env().copy(filesDir = File(dir, "files"), timeZone = "America/Denver")
        val s = spec.copy(rootfs = rootfs.path)

        val overlays = GuestFiles.prepareIdentity(env, s, intArrayOf())

        assertFalse(Files.isSymbolicLink(localtime.toPath()))
        assertEquals("TZif-fallback", localtime.readText())
        assertFalse("/etc/localtime" in overlays)
        assertEquals("America/Denver\n", overlays.getValue("/etc/timezone").readText())
        assertEquals("America/Denver", ProotCommandBuilder(env, s, overlays = overlays,
            guestEnv = GuestFiles.guestEnv(env, s)).interactiveShell().env["TZ"])
        dir.deleteTree()
    }

    @Test fun localtimeFallsBackToRegularBindWhenSymlinkCannotBeWritten() {
        val dir = Files.createTempDirectory("selkie-timezone-bind").toFile()
        val rootfs = File(dir, "rootfs")
        File(rootfs, "etc/localtime/keep").apply { parentFile.mkdirs(); writeText("keep") }
        File(rootfs, "usr/share/zoneinfo/UTC").apply { parentFile.mkdirs(); writeText("TZif-utc") }
        val env = TestEnv.env().copy(filesDir = File(dir, "files"), timeZone = "UTC")

        val overlays = GuestFiles.prepareIdentity(env, spec.copy(rootfs = rootfs.path), intArrayOf())
        val fallback = overlays.getValue("/etc/localtime")

        assertFalse(Files.isSymbolicLink(fallback.toPath()))
        assertEquals("TZif-utc", fallback.readText())
        dir.deleteTree()
    }

    @Test fun invalidTimezoneDoesNotWriteTimezoneFiles() {
        val dir = Files.createTempDirectory("selkie-invalid-timezone").toFile()
        val rootfs = File(dir, "rootfs").apply { File(this, "etc").mkdirs() }
        val localtime = File(rootfs, "etc/localtime").apply { writeText("keep") }
        for (id in listOf("../UTC", "/UTC", "America/../UTC", "UTC\nLANG=C")) {
            val env = TestEnv.env().copy(filesDir = File(dir, "files"), timeZone = id)
            val s = spec.copy(rootfs = rootfs.path)
            val overlays = GuestFiles.prepareIdentity(env, s, intArrayOf())

            assertFalse("/etc/localtime" in overlays)
            assertFalse("/etc/timezone" in overlays)
            assertFalse("TZ" in GuestFiles.guestEnv(env, s))
            assertEquals("keep", localtime.readText())
        }
        dir.deleteTree()
    }

    @Test fun localeConfIsSeededOnceFromTheDevice() {
        val dir = Files.createTempDirectory("selkie").toFile()
        val rootfs = File(dir, "rootfs").apply { File(this, "etc").mkdirs() }
        File(rootfs, "usr/lib/locale/de_DE.utf8").mkdirs()
        val s = spec.copy(rootfs = rootfs.path)
        val conf = File(rootfs, "etc/locale.conf")
        assertFalse("no de_AT in the image", GuestFiles.seedLocaleConf(s, "de_AT"))
        assertFalse(conf.exists())
        assertTrue(GuestFiles.seedLocaleConf(s, "de_DE"))
        assertEquals("LANG=de_DE.UTF-8\n", conf.readText())
        conf.writeText("LANG=fr_FR.UTF-8\n")
        assertFalse("the guest's own choice stands", GuestFiles.seedLocaleConf(s, "de_DE"))
        assertEquals("LANG=fr_FR.UTF-8\n", conf.readText())
        dir.deleteTree()
    }

    @Test fun tmpAndShmGetTheStickyBit() {
        val dir = Files.createTempDirectory("selkie").toFile()
        val env = TestEnv.env().copy(filesDir = File(dir, "files"), cacheDir = File(dir, "cache"))
        val modes = mutableMapOf<File, Int>()
        GuestFiles.prepare(env, spec, readable = { true }, uptimeSeconds = 1.0, cpus = 1,
            chmod = { f, m -> modes[f] = m })
        assertEquals(mapOf(env.guestTmp to "1777".toInt(8), env.guestShm to "1777".toInt(8)), modes)
        dir.deleteTree()
    }

    @Test fun procSysDefaultsAndVersionMatchingUname() {
        val dir = Files.createTempDirectory("selkie").toFile()
        val env = TestEnv.env().copy(filesDir = File(dir, "files"), cacheDir = File(dir, "cache")).forContainer("work")
        val k = GuestFiles.Kernel("6.6.102-android15-8", "#1 SMP PREEMPT Tue Oct 7 2026")
        val fake = GuestFiles.prepare(env, spec, readable = { it == "/proc/sys/net/core/somaxconn" },
            uptimeSeconds = 10.0, cpus = 1, chmod = { _, _ -> }, kernel = { k })
        assertFalse("readable entries stay real", "/proc/sys/net/core/somaxconn" in fake)
        assertEquals("65534\n", fake.getValue("/proc/sys/kernel/overflowuid").readText())
        assertEquals("40\n", fake.getValue("/proc/sys/kernel/cap_last_cap").readText())
        assertEquals("0\n", fake.getValue("/proc/sys/user/max_user_namespaces").readText())
        assertEquals("6.6.102-android15-8\n", fake.getValue("/proc/sys/kernel/osrelease").readText())
        assertEquals("work\n", fake.getValue("/proc/sys/kernel/hostname").readText())
        assertEquals("Linux version 6.6.102-android15-8 (selkie@android) #1 SMP PREEMPT Tue Oct 7 2026\n",
            fake.getValue("/proc/version").readText())
        val all = GuestFiles.prepare(env, spec, readable = { false }, uptimeSeconds = 10.0, cpus = 1,
            chmod = { _, _ -> }, kernel = { throw IllegalStateException("no uname") })
        assertTrue(all.getValue("/proc/version").readText().startsWith("Linux version unknown"))
        dir.deleteTree()
    }

    @Test fun uptimeAdvancesInPlace() {
        val dir = Files.createTempDirectory("selkie").toFile()
        val env = TestEnv.env().copy(filesDir = File(dir, "files"), cacheDir = File(dir, "cache"))
        GuestFiles.refreshUptime(env, 5.0, 1)
        assertFalse("only containers that fake it", GuestFiles.fakeProcFile(env, "/proc/uptime").exists())
        val fake = GuestFiles.prepare(env, spec, readable = { it != "/proc/uptime" }, uptimeSeconds = 9.5, cpus = 2,
            chmod = { _, _ -> }, kernel = { GuestFiles.Kernel("", "") })
        val f = fake.getValue("/proc/uptime")
        assertEquals("9.50 17.10\n", f.readText())
        GuestFiles.refreshUptime(env, 123.25, 2)
        assertEquals("123.25 221.85\n", f.readText())
        dir.deleteTree()
    }

    @Test fun localtimeDoesNotReplaceFilesThroughAnEscapingEtcSymlink() {
        val dir = Files.createTempDirectory("selkie-timezone-escape").toFile()
        val rootfs = File(dir, "rootfs").apply { mkdirs() }
        val outside = File(dir, "outside").apply { mkdirs() }
        val localtime = File(outside, "localtime").apply { writeText("keep") }
        Files.createSymbolicLink(File(rootfs, "etc").toPath(), outside.toPath())
        File(rootfs, "usr/share/zoneinfo/UTC").apply { parentFile.mkdirs(); writeText("TZif-utc") }
        val env = TestEnv.env().copy(filesDir = File(dir, "files"), timeZone = "UTC")

        val overlays = GuestFiles.prepareIdentity(env, spec.copy(rootfs = rootfs.path), intArrayOf())

        assertEquals("keep", localtime.readText())
        assertFalse(Files.isSymbolicLink(localtime.toPath()))
        assertEquals("TZif-utc", overlays.getValue("/etc/localtime").readText())
        dir.deleteTree()
    }

    @Test fun phantomEvaluate() {
        val skip = PhantomProcessCheck.PropRead.Skipped
        fun v(x: String) = PhantomProcessCheck.PropRead.Value(x)
        assertEquals(State.OK, PhantomProcessCheck.evaluate("false", skip).state)
        assertEquals(State.RESTRICTED, PhantomProcessCheck.evaluate("true", v("false")).state) // setting wins
        assertEquals(State.OK, PhantomProcessCheck.evaluate(null, v("false")).state)
        assertEquals(State.RESTRICTED, PhantomProcessCheck.evaluate(null, v("")).state)
        assertEquals(State.RESTRICTED, PhantomProcessCheck.evaluate(null, v("true")).state)
        assertEquals(State.UNVERIFIED, PhantomProcessCheck.evaluate(null, PhantomProcessCheck.PropRead.Unreadable).state)
    }
}
