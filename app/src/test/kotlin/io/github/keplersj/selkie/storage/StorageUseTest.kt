package io.github.keplersj.selkie.storage

import io.github.keplersj.selkie.ui.containerUseText
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class StorageUseTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun file(path: String, bytes: Int) =
        File(tmp.root, path).apply { parentFile!!.mkdirs(); writeBytes(ByteArray(bytes)) }

    @Test fun measures_each_container_by_droidcs_layout() {
        // The default container lives in the root; a named one under containers/.
        file("droidc/deployments/aaaa/usr/bin/sh", 1000)
        file("droidc/deployments/bbbb/usr/bin/sh", 1200)
        file("droidc/home/user/notes.txt", 300)
        file("droidc/var/lib/thing", 50)
        Files.createSymbolicLink(File(tmp.root, "droidc/current").toPath(), File("deployments/bbbb").toPath())
        file("droidc/containers/work/deployments/cccc/usr/lib/libc.so", 2000)
        file("droidc/containers/work/home/user/big", 700)
        file("droidc/blobs/sha256/1234", 5000)
        file("droidc/blobs/tmp/partial", 40)
        file("l2s/linked", 90)

        val use = StorageUsage.measure(File(tmp.root, "droidc"), File(tmp.root, "l2s"))
        assertEquals(listOf(
            ContainerUse("default", yourFiles = 350, system = 2200, versions = 2),
            ContainerUse("work", yourFiles = 700, system = 2000, versions = 1),
        ), use.containers)
        assertEquals(5040L, use.downloads)
        assertEquals(90L, use.linked)
    }

    @Test fun a_root_with_no_default_container_lists_none() {
        file("droidc/containers/dev/home/x", 10)
        val use = StorageUsage.measure(File(tmp.root, "droidc"), null)
        assertEquals(listOf("dev"), use.containers.map { it.name })
        assertEquals(0L, use.downloads)
        assertEquals(0L, use.linked)
    }

    @Test fun nothing_installed_measures_as_nothing() {
        val use = StorageUsage.measure(File(tmp.root, "missing"), File(tmp.root, "also-missing"))
        assertEquals(emptyList<ContainerUse>(), use.containers)
        assertEquals(0L, use.downloads)
    }

    @Test fun links_are_counted_as_links_not_followed() {
        file("outside/huge", 100_000)
        file("tree/small", 10)
        Files.createSymbolicLink(File(tmp.root, "tree/out").toPath(), File(tmp.root, "outside").toPath())
        Files.createSymbolicLink(File(tmp.root, "tree/file").toPath(), File(tmp.root, "outside/huge").toPath())
        assertEquals(10L, StorageUsage.bytes(File(tmp.root, "tree")))
    }

    @Test fun a_containers_line_names_both_parts() {
        assertEquals("1.0 GB · your files 512.0 MB, system 512.0 MB in 2 versions",
            containerUseText(ContainerUse("default", yourFiles = 512L shl 20, system = 512L shl 20, versions = 2)))
        assertEquals("300 B · your files 100 B, system 200 B",
            containerUseText(ContainerUse("default", yourFiles = 100, system = 200, versions = 1)))
    }

    @Test fun what_a_backup_leaves_behind_is_named_with_its_size() {
        assertEquals("default 1.0 GB, work 2.0 GB. Android's backup holds 25 MB per app.",
            io.github.keplersj.selkie.ui.notCarriedText(listOf(
                ContainerUse("default", yourFiles = 512L shl 20, system = 512L shl 20, versions = 1),
                ContainerUse("work", yourFiles = 1L shl 30, system = 1L shl 30, versions = 1))))
        assertEquals("Measuring… Android's backup holds 25 MB per app.", io.github.keplersj.selkie.ui.notCarriedText(null))
    }
}
