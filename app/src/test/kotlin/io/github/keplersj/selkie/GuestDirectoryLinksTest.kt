package io.github.keplersj.selkie

import io.github.keplersj.selkie.engine.Bind
import io.github.keplersj.selkie.engine.EngineEnv
import io.github.keplersj.selkie.engine.ShellSpec
import io.github.keplersj.selkie.proot.GuestFiles
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.PosixFilePermissions

class GuestDirectoryLinksTest {
    // Everything, the stand-ins for host directories included, stays under this folder.
    @get:Rule val temporary = TemporaryFolder()

    private val env by lazy {
        TestEnv.env().copy(filesDir = temporary.newFolder("files"), cacheDir = temporary.newFolder("cache"))
    }

    private fun prepare(env: EngineEnv) {
        val rootfs = File(temporary.root, "rootfs").apply { mkdirs() }
        GuestFiles.prepare(env, ShellSpec(rootfs.path, emptyList(), emptyMap(), "/root"),
            readable = { true }, uptimeSeconds = 1.0, cpus = 1,
            chmod = { file, mode -> Files.setAttribute(file.toPath(), "unix:mode", mode) },
            kernel = { GuestFiles.Kernel("6.6", "#1") }, host = { GuestFiles.Host() },
            extraBinds = listOf(Bind("/storage", "/run/media/selkie/Internal")))
    }

    /** The folders the guest can write beside or in, with the mode each should end up with. */
    private fun guestReachable(): List<Pair<File, String>> = listOf(
        env.guestTmp to "rwxrwxrwx",
        env.guestShm to "rwxrwxrwx",
        env.guestRun to "rwxr-xr-x",
        File(env.guestRun, "droidc") to "rwxr-xr-x",
        File(env.guestRun, "media") to "rwxr-xr-x",
        File(env.guestRun, "media/selkie/Internal") to "rwxr-xr-x",
        env.guestRuntimeDir.parentFile!! to "rwxr-xr-x",
        env.guestRuntimeDir to "rwx------",
        env.guestDev to "rwxr-xr-x",
        File(env.guestDev, "bus") to "rwxr-xr-x",
        File(env.guestDev, "bus/usb") to "rwxr-xr-x",
        env.usbDevDir to "rwxr-xr-x",
        env.usbSysDir to "rwxr-xr-x",
        File(env.guestDev, "input") to "rwxr-xr-x",
        env.gamepadDir to "rwxr-xr-x",
    )

    private fun replaceEachThenPrepare(replace: (File) -> Unit, check: () -> Unit) {
        prepare(env)
        for ((dir, mode) in guestReachable()) {
            dir.deleteTree()
            replace(dir)
            prepare(env)
            check()
            assertTrue(dir.path, Files.isDirectory(dir.toPath(), NOFOLLOW_LINKS))
            assertEquals(dir.path, mode, permissions(dir))
        }
    }

    private fun permissions(file: File) =
        PosixFilePermissions.toString(Files.getPosixFilePermissions(file.toPath()))

    @Test fun aLinkInPlaceOfAFolderIsReplacedAndItsTargetIsLeftAlone() {
        val host = temporary.newFolder("host")
        File(host, "keep").writeText("keep")
        Files.setPosixFilePermissions(host.toPath(), PosixFilePermissions.fromString("rwx------"))
        replaceEachThenPrepare({ Files.createSymbolicLink(it.toPath(), host.toPath()) }) {
            assertEquals("rwx------", permissions(host))
            assertEquals(listOf("keep"), host.list()!!.toList())
            assertEquals("keep", File(host, "keep").readText())
        }
    }

    @Test fun aLinkToNowhereIsReplacedAndNothingIsMadeThere() {
        val nowhere = File(temporary.root, "nowhere")
        replaceEachThenPrepare({ Files.createSymbolicLink(it.toPath(), nowhere.toPath()) }) {
            assertFalse(nowhere.exists())
        }
    }

    @Test fun aFileInPlaceOfAFolderIsReplaced() {
        replaceEachThenPrepare({ it.writeText("") }) {}
    }
}
