package io.github.keplersj.selkie

import io.github.keplersj.selkie.engine.ShellSpec
import io.github.keplersj.selkie.proot.GuestPreload
import io.github.keplersj.selkie.proot.ProotCommandBuilder
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

class GuestPreloadTest {
    private fun shell(root: File, interpreter: String) {
        val interp = (interpreter + "\u0000").toByteArray()
        val bytes = ByteArray(120 + interp.size)
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        b.put(byteArrayOf(0x7f, 0x45, 0x4c, 0x46, 2, 1))
        b.putLong(32, 64)
        b.putShort(54, 56)
        b.putShort(56, 1)
        b.putInt(64, 3)
        b.putLong(72, 120)
        b.putLong(96, interp.size.toLong())
        System.arraycopy(interp, 0, bytes, 120, interp.size)
        File(root, "usr/bin").mkdirs()
        File(root, "usr/bin/sh").writeBytes(bytes)
        // Relative, as distributions ship it: an absolute target would be the test machine's own /usr/bin.
        Files.createSymbolicLink(File(root, "bin").toPath(), java.nio.file.Paths.get("usr/bin"))
    }

    @Test fun newerShimsAreBoundAndPreloadedOnlyWhenTheEngineHasThem() {
        for ((shim, variable) in listOf("bufshim" to "DROIDC_BUFSHIM", "procshim" to "DROIDC_PROCSHIM")) {
            val dir = Files.createTempDirectory("selkie-preload").toFile()
            try {
                val root = File(dir, "root").apply { mkdirs() }
                shell(root, "/lib64/ld-linux-x86-64.so.2")
                val libs = File(dir, "lib").apply { mkdirs() }
                File(libs, "libifshim.so").writeText("")
                val env = TestEnv.env().copy(nativeLibDir = libs, filesDir = File(dir, "files"))
                val spec = ShellSpec(root.path, emptyList(), emptyMap(), "/")
                val bind = "${libs.path}/lib$shim.so:/usr/lib/droidc/$shim.so"
                val without = GuestPreload.prepare(env, spec)
                assertEquals("/usr/lib/droidc/ifshim.so\n", without.getValue("/etc/ld.so.preload").readText())
                assertFalse(bind in ProotCommandBuilder(env, spec, without).interactiveShell().argv)

                File(libs, "lib$shim.so").writeText("")
                val with = GuestPreload.prepare(env, spec)
                assertEquals(
                    "/usr/lib/droidc/ifshim.so\n/usr/lib/droidc/$shim.so\n",
                    with.getValue("/etc/ld.so.preload").readText(),
                )
                assertTrue(ProotCommandBuilder(env, spec, with).interactiveShell().argv.windowed(2).contains(listOf("-b", bind)))
                assertTrue(GuestPreload.prepare(env, spec.copy(env = mapOf(variable to ""))).getValue("/etc/ld.so.preload")
                    .readText().lines().none { it.contains(shim) })
            } finally {
                dir.deleteTree()
            }
        }
    }

    @Test fun thePortalBundleIsBoundOnlyWhenTheEngineHasIt() {
        val dir = Files.createTempDirectory("selkie-portal").toFile()
        try {
            val env = TestEnv.env().copy(nativeLibDir = dir)
            val spec = ShellSpec("/files/rootfs", emptyList(), emptyMap(), "/")
            val bind = "${dir.path}/libportal.so:/usr/lib/droidc/portal.tar.zst"
            assertFalse(bind in ProotCommandBuilder(env, spec).interactiveShell().argv)
            File(dir, "libportal.so").writeText("")
            assertTrue(bind in ProotCommandBuilder(env, spec).interactiveShell().argv)
        } finally {
            dir.deleteTree()
        }
    }

    @Test fun glibcPreloadPreservesImageAndIsBoundOnlyInsideProot() {
        val dir = Files.createTempDirectory("selkie-preload").toFile()
        try {
            val root = File(dir, "root").apply { mkdirs() }
            shell(root, "/lib64/ld-linux-x86-64.so.2")
            File(root, "etc").mkdirs()
            val image = File(root, "etc/ld.so.preload")
            image.writeText("# image\n/image.so # keep")
            val libs = File(dir, "lib").apply { mkdirs() }
            File(libs, "libifshim.so").writeText("")
            File(libs, "libusbshim.so").writeText("")
            val env = TestEnv.env().copy(nativeLibDir = libs, filesDir = File(dir, "files"))
            val spec = ShellSpec(root.path, emptyList(), emptyMap(), "/")
            val overlay = GuestPreload.prepare(env, spec)
            val file = overlay.getValue("/etc/ld.so.preload")
            val content = "# image\n/image.so # keep\n/usr/lib/droidc/ifshim.so\n/usr/lib/droidc/usbshim.so\n"
            assertEquals(content, file.readText())
            assertEquals("# image\n/image.so # keep", image.readText())
            assertEquals(content, GuestPreload.prepare(env, spec).getValue("/etc/ld.so.preload").readText())
            val b = ProotCommandBuilder(env, spec, overlay)
            for (inv in listOf(b.interactiveShell(), b.userServices(), b.command(listOf("/bin/true"), true), b.spawnServer())) {
                assertTrue(inv.argv.windowed(2).contains(listOf("-b", "${file.path}:/etc/ld.so.preload!")))
                assertFalse(inv.env.keys.any { it.startsWith("LD_") })
            }
            assertFalse(file.readText().contains("cgshim"))
            file.appendText("/guest-change.so\n")
            assertEquals(file, GuestPreload.prepare(env, spec).getValue("/etc/ld.so.preload"))
            assertTrue(file.readText().endsWith("/guest-change.so\n"))
            image.writeText("/new-image.so\n")
            val updated = GuestPreload.prepare(env, spec).getValue("/etc/ld.so.preload")
            assertNotEquals(file, updated)
            assertTrue(file.readText().endsWith("/guest-change.so\n"))
            assertTrue(updated.readText().startsWith("/new-image.so\n"))
        } finally { dir.deleteTree() }
    }

    @Test fun stubsLeftByKilledProotAreRemovedAndRealFilesKept() {
        val dir = Files.createTempDirectory("selkie-preload").toFile()
        try {
            val root = File(dir, "root").apply { mkdirs() }
            shell(root, "/lib64/ld-linux-x86-64.so.2")
            File(root, "etc").mkdirs()
            val libs = File(dir, "lib").apply { mkdirs() }
            File(libs, "libifshim.so").writeText("")
            val env = TestEnv.env().copy(nativeLibDir = libs, filesDir = File(dir, "files"))
            val spec = ShellSpec(root.path, emptyList(), emptyMap(), "/")
            val preload = File(root, "etc/ld.so.preload")
            val stubs = listOf(preload, File(root, "etc/hosts"), File(root, "etc/hostname"))
            for (stub in stubs) {
                stub.createNewFile()
                Files.setPosixFilePermissions(stub.toPath(), emptySet())
            }
            GuestPreload.removeStubs(env, spec)
            stubs.forEach { assertFalse(it.path, it.exists()) }
            assertEquals("/usr/lib/droidc/ifshim.so\n",
                GuestPreload.prepare(env, spec).getValue("/etc/ld.so.preload").readText())
            // An image's own files stay, empty or not; so does an unreadable one with content.
            preload.createNewFile()
            val hosts = File(root, "etc/hosts").apply { writeText("127.0.0.1 localhost\n") }
            Files.setPosixFilePermissions(hosts.toPath(), emptySet())
            GuestPreload.removeStubs(env, spec)
            assertTrue(preload.exists())
            assertTrue(hosts.exists())
        } finally { dir.deleteTree() }
    }

    @Test fun muslMissingDisabledAndDuplicateShims() {
        val dir = Files.createTempDirectory("selkie-preload").toFile()
        try {
            val root = File(dir, "root").apply { mkdirs() }
            shell(root, "/lib/ld-musl-x86_64.so.1")
            val libs = File(dir, "lib").apply { mkdirs() }
            File(libs, "libifshim.so").writeText("")
            val env = TestEnv.env().copy(nativeLibDir = libs, filesDir = File(dir, "files"))
            val spec = ShellSpec(root.path, emptyList(), emptyMap(), "/")
            assertTrue(GuestPreload.prepare(env, spec).isEmpty())
            File(root, "bin").delete()
            shell(root, "/lib/ld-linux-x86-64.so.2")
            File(root, "lib").mkdirs()
            Files.createSymbolicLink(File(root, "lib/ld-linux-x86-64.so.2").toPath(),
                java.nio.file.Paths.get("ld-musl-x86_64.so.1"))
            assertTrue(GuestPreload.prepare(env, spec).isEmpty())
            File(root, "lib/ld-linux-x86-64.so.2").delete()
            File(root, "etc").mkdirs()
            File(root, "etc/ld.so.preload").writeText("# /usr/lib/droidc/ifshim.so\n/usr/lib/droidc/ifshim.so: /other.so\n")
            val output = GuestPreload.prepare(env, spec).getValue("/etc/ld.so.preload").readText()
            assertEquals(File(root, "etc/ld.so.preload").readText(), output)
            assertTrue(GuestPreload.prepare(env, spec.copy(env = mapOf("DROIDC_IFSHIM" to ""))).isEmpty())
            Files.createSymbolicLink(File(root, "lib/ld-linux-x86-64.so.2").toPath(),
                java.nio.file.Paths.get("ld-2.31.so"))
            assertTrue(GuestPreload.prepare(env, spec).isNotEmpty())
        } finally { dir.deleteTree() }
    }

    @Test fun imagePreloadSymlinkIsResolvedInsideGuest() {
        val dir = Files.createTempDirectory("selkie-preload").toFile()
        try {
            val root = File(dir, "root").apply { mkdirs() }
            shell(root, "/lib64/ld-linux-x86-64.so.2")
            File(root, "etc").mkdirs()
            File(root, "usr/lib").mkdirs()
            File(root, "usr/lib/image-preload").writeText("/image.so\n")
            Files.createSymbolicLink(File(root, "etc/ld.so.preload").toPath(),
                java.nio.file.Paths.get("/usr/lib/image-preload"))
            val libs = File(dir, "lib").apply { mkdirs() }
            File(libs, "libifshim.so").writeText("")
            val env = TestEnv.env().copy(nativeLibDir = libs, filesDir = File(dir, "files"))
            val spec = ShellSpec(root.path, emptyList(), emptyMap(), "/")
            val file = GuestPreload.prepare(env, spec).getValue("/etc/ld.so.preload")
            assertTrue(file.readText().startsWith("/image.so\n"))
            assertTrue(ProotCommandBuilder(env, spec, mapOf("/etc/ld.so.preload" to file))
                .prootArgs().contains("${file.path}:/etc/ld.so.preload!"))
        } finally { dir.deleteTree() }
    }

    @Test fun link2symlinkShellAndLoaderAreResolvedInTheGuest() {
        val dir = Files.createTempDirectory("selkie-preload").toFile()
        try {
            val root = File(dir, "root").apply { mkdirs() }
            shell(root, "/lib64/ld-linux-x86-64.so.2")
            val shell = File(root, "usr/bin/sh")
            val final = File(root, "usr/bin/.l2s.sh0001.0002")
            val intermediate = File(root, "usr/bin/.l2s.sh0001")
            Files.move(shell.toPath(), final.toPath())
            Files.createSymbolicLink(intermediate.toPath(), final.toPath())
            Files.createSymbolicLink(shell.toPath(), intermediate.toPath())
            val libs = File(dir, "lib").apply { mkdirs() }
            File(libs, "libifshim.so").writeText("")
            val env = TestEnv.env().copy(nativeLibDir = libs, filesDir = File(dir, "files"))
            File(root, "etc").mkdirs()
            val spec = ShellSpec(root.path, emptyList(), emptyMap(), "/")
            assertTrue(GuestPreload.prepare(env, spec).getValue("/etc/ld.so.preload").readText()
                .contains("/usr/lib/droidc/ifshim.so"))
            val current = File(dir, "current")
            Files.createSymbolicLink(current.toPath(), root.toPath())
            assertTrue(GuestPreload.prepare(env, spec.copy(rootfs = current.path)).isNotEmpty())

            val store = env.prootL2s.apply { mkdirs() }
            val stored = File(store, ".l2s.sh0001.0002")
            Files.move(final.toPath(), stored.toPath())
            Files.delete(intermediate.toPath())
            Files.createSymbolicLink(intermediate.toPath(), stored.toPath())
            assertTrue(GuestPreload.prepare(env, spec).isNotEmpty())

            File(root, "lib64").mkdirs()
            val loader = File(root, "lib64/ld-linux-x86-64.so.2")
            val loaderData = File(root, "lib64/.l2s.ld-linux-x86-64.so.20001.0002").apply { writeText("") }
            Files.createSymbolicLink(loader.toPath(), loaderData.toPath())
            assertTrue(GuestPreload.prepare(env, spec).isNotEmpty())
            Files.delete(loader.toPath())
            Files.createSymbolicLink(loader.toPath(), java.nio.file.Paths.get("ld-musl-x86_64.so.1"))
            Files.createSymbolicLink(File(root, "lib64/ld-musl-x86_64.so.1").toPath(), loaderData.toPath())
            assertTrue(GuestPreload.prepare(env, spec).isEmpty())

            val outside = File(dir, ".l2s.outside0001.0002").apply { writeBytes(stored.readBytes()) }
            Files.delete(intermediate.toPath())
            Files.createSymbolicLink(intermediate.toPath(), outside.toPath())
            assertTrue(GuestPreload.prepare(env, spec).isEmpty())
        } finally { dir.deleteTree() }
    }

    @Test fun absoluteBinLinkIsResolvedInsideGuest() {
        val dir = Files.createTempDirectory("selkie-preload").toFile()
        try {
            val root = File(dir, "root").apply { mkdirs() }
            shell(root, "/lib64/ld-linux-x86-64.so.2")
            // A name only the guest has, so resolving the link on the test machine finds nothing.
            Files.move(File(root, "usr/bin").toPath(), File(root, "usr/selkie-guest-bin").toPath())
            Files.delete(File(root, "bin").toPath())
            Files.createSymbolicLink(File(root, "bin").toPath(), java.nio.file.Paths.get("/usr/selkie-guest-bin"))
            File(root, "etc").mkdirs()
            val libs = File(dir, "lib").apply { mkdirs() }
            File(libs, "libifshim.so").writeText("")
            val env = TestEnv.env().copy(nativeLibDir = libs, filesDir = File(dir, "files"))
            assertTrue(GuestPreload.prepare(env, ShellSpec(root.path, emptyList(), emptyMap(), "/")).isNotEmpty())
        } finally { dir.deleteTree() }
    }

    @Test fun guestLdVariablesAreNotPassedToHostProot() {
        val spec = ShellSpec("/rootfs", emptyList(), mapOf("LD_PRELOAD" to "/image.so", "LD_LIBRARY_PATH" to "/lib"), "/")
        val b = ProotCommandBuilder(TestEnv.env(), spec)
        val inv = b.command(listOf("/bin/true"))
        assertNull(inv.env["LD_PRELOAD"])
        assertNull(inv.env["LD_LIBRARY_PATH"])
        assertEquals(listOf("/usr/bin/env", "LD_PRELOAD=/image.so", "LD_LIBRARY_PATH=/lib", "/bin/true"), inv.argv.takeLast(4))
        assertFalse(b.spawnServer().env.keys.any { it.startsWith("LD_") })
    }
}
