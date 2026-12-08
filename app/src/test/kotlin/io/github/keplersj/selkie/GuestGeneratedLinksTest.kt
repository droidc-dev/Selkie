package io.github.keplersj.selkie

import io.github.keplersj.selkie.engine.ShellSpec
import io.github.keplersj.selkie.proot.GuestFiles
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermissions

/** In proot mode the guest can remove a bound file in `generated/` and leave something else at its path. */
class GuestGeneratedLinksTest {
    // Everything, the stand-ins for host files included, stays under this folder.
    @get:Rule val temporary = TemporaryFolder()

    private val env by lazy {
        TestEnv.env().copy(nativeLibDir = File(temporary.root, "lib"), filesDir = File(temporary.root, "files"),
            cacheDir = File(temporary.root, "cache"), timeZone = "UTC")
    }
    private val rootfs by lazy { File(temporary.root, "rootfs") }
    private val spec by lazy { ShellSpec(rootfs.path, emptyList(), mapOf("HOME" to "/root"), "/root") }

    @Before fun image() {
        File(env.nativeLibDir, "libifshim.so").apply { parentFile!!.mkdirs(); writeText("") }
        File(rootfs, "etc").mkdirs()
        File(rootfs, "usr/share/zoneinfo/UTC").apply { parentFile!!.mkdirs(); writeText("TZif") }
        // A glibc /bin/sh, so the preload file is generated too (see GuestPreloadTest).
        val interp = "/lib64/ld-linux-x86-64.so.2\u0000".toByteArray()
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
        File(rootfs, "bin/sh").apply { parentFile!!.mkdirs(); writeBytes(bytes) }
    }

    /** Everything a launch generates. */
    private fun launch(uptime: Double = 1.0) {
        GuestFiles.prepare(env, spec, readable = { false }, uptimeSeconds = uptime, cpus = 1,
            chmod = { file, mode -> Files.setAttribute(file.toPath(), "unix:mode", mode) },
            kernel = { GuestFiles.Kernel("6.6", "#1") }, host = { GuestFiles.Host() })
        GuestFiles.prepareIdentity(env, spec, intArrayOf())
        GuestFiles.prepareSelinuxHiding(env, read = { "nodev\tproc\n" })
    }

    private fun generated(): List<File> {
        launch()
        val files = env.guestGenerated.listFiles()!!.filter { it.isFile }.sortedBy { it.name }
        val names = files.map { it.name }
        val expected = listOf("resolv.conf", "passwd", "group", "hostname", "hosts", "timezone", "localtime",
            "proc_filesystems", "proc_uptime", "proc_stat")
        assertTrue(names.toString(), names.containsAll(expected))
        assertTrue(names.toString(), names.any { it.startsWith("ld.so.preload-") })
        return files
    }

    private fun permissions(file: File) =
        PosixFilePermissions.toString(Files.getPosixFilePermissions(file.toPath(), NOFOLLOW_LINKS))

    private fun fileKey(file: File) =
        Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS).fileKey()

    /**
     * Puts [replace]'s work at each generated path in turn and launches again. Collects the paths where the
     * launch failed, [damage] found something changed outside, or no readable regular file came back.
     */
    private fun replaceEachThenLaunch(replace: (File) -> Unit, damage: () -> String?) {
        val broken = mutableListOf<String>()
        for (file in generated()) {
            val before = file.readText()
            file.delete()
            replace(file)
            val error = runCatching { launch() }.exceptionOrNull()
            val problem = damage() ?: error?.toString() ?: when {
                !Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) -> "not a regular file"
                permissions(file) != "rw-r--r--" -> permissions(file)
                // btime in /proc/stat follows the clock.
                file.name != "proc_stat" && file.readText() != before -> "content: ${file.readText()}"
                else -> null
            }
            if (problem != null) broken += "${file.name}: $problem"
            file.deleteTree()
            launch()
        }
        assertEquals(emptyList<String>(), broken)
    }

    private fun hostFile() = temporary.newFile("private").apply {
        writeText("private")
        Files.setPosixFilePermissions(toPath(), PosixFilePermissions.fromString("rw-------"))
    }

    /** What happened to [host], which is put back for the next path. */
    private fun damageTo(host: File): String? {
        val text = host.readText()
        val mode = permissions(host)
        host.writeText("private")
        Files.setPosixFilePermissions(host.toPath(), PosixFilePermissions.fromString("rw-------"))
        return if (text == "private" && mode == "rw-------") null else "host file now $mode: $text"
    }

    @Test fun aLinkToAHostFileIsReplacedAndTheTargetIsLeftAlone() {
        val host = hostFile()
        replaceEachThenLaunch({ Files.createSymbolicLink(it.toPath(), host.toPath()) }) { damageTo(host) }
    }

    @Test fun aLinkToNowhereIsReplacedAndNothingIsMadeThere() {
        val nowhere = File(temporary.root, "nowhere")
        replaceEachThenLaunch({ Files.createSymbolicLink(it.toPath(), nowhere.toPath()) }) {
            if (nowhere.delete()) "wrote through the link" else null
        }
    }

    @Test fun aDirectoryInPlaceOfAFileIsReplacedWithoutFollowingItsLinks() {
        val host = temporary.newFolder("host")
        File(host, "keep").writeText("keep")
        replaceEachThenLaunch({
            it.mkdir()
            Files.createSymbolicLink(File(it, "link").toPath(), host.toPath())
        }) {
            if (File(host, "keep").takeIf { it.isFile }?.readText() == "keep") null else "removed a linked folder's file"
        }
    }

    @Test fun aLinkInPlaceOfTheEmptyFolderIsReplacedAndTheTargetIsLeftAlone() {
        launch()
        val host = temporary.newFolder("host")
        Files.setPosixFilePermissions(host.toPath(), PosixFilePermissions.fromString("rwx------"))
        val empty = File(env.guestGenerated, "empty")
        empty.delete()
        Files.createSymbolicLink(empty.toPath(), host.toPath())
        launch()
        assertEquals("rwx------", permissions(host))
        assertTrue(Files.isDirectory(empty.toPath(), NOFOLLOW_LINKS))
    }

    /** procps keeps these open and seeks back to 0, so a second launch must not give them a new file. */
    @Test fun refreshedFakesKeepTheirFileAcrossLaunchesAndRefreshes() {
        launch()
        for (guest in GuestFiles.REFRESHED_ENTRIES) {
            val file = GuestFiles.fakeProcFile(env, guest)
            val key = fileKey(file)
            launch(2.0)
            GuestFiles.refresh(env, 3.0, 1, GuestFiles.Host(mapOf("MemTotal" to 8L)))
            assertEquals(guest, key, fileKey(file))
        }
        RandomAccessFile(GuestFiles.fakeProcFile(env, "/proc/uptime"), "r").use { open ->
            launch(123456.0)
            open.seek(0)
            assertEquals("123456.00 111110.40", open.readLine())
            GuestFiles.refreshUptime(env, 7.0, 1)
            open.seek(0)
            assertEquals("7.00 6.30", open.readLine())
        }
    }

    @Test fun refreshNeverWritesThroughALink() {
        launch()
        val host = hostFile()
        for (guest in GuestFiles.REFRESHED_ENTRIES) {
            val file = GuestFiles.fakeProcFile(env, guest)
            file.delete()
            Files.createSymbolicLink(file.toPath(), host.toPath())
        }
        GuestFiles.refresh(env, 99.0, 1, GuestFiles.Host(mapOf("MemTotal" to 8L)))
        assertNull(damageTo(host))
        GuestFiles.refreshUptime(env, 99.0, 1)
        assertNull(damageTo(host))
    }
}
