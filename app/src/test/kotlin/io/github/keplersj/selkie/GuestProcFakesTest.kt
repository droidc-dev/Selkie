package io.github.keplersj.selkie

import io.github.keplersj.selkie.engine.ShellSpec
import io.github.keplersj.selkie.proot.GuestFiles
import io.github.keplersj.selkie.proot.GuestFiles.Host
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** The `/proc` files Android hides and Selkie fakes (#15). */
class GuestProcFakesTest {
    private val spec = ShellSpec("/files/droidc/current/rootfs", emptyList(), mapOf("HOME" to "/root"), "/root")

    private val meminfo = """
        MemTotal:       11811160 kB
        MemFree:          409600 kB
        Buffers:            4096 kB
        Cached:          4096000 kB
        SwapTotal:       8388604 kB
        SwapFree:        6291452 kB
        Active(anon):    2048000 kB
        Inactive(anon):  1024000 kB
        Active(file):    1536000 kB
        Inactive(file):  2048000 kB
        KernelStack:       65536 kB
        HugePages_Total:       0
    """.trimIndent()

    private val tablet = Host(GuestFiles.parseMeminfo(meminfo), pageSize = 4096, cpus = 8, pid = 12345)

    @Test fun meminfoIsParsedInKilobytes() {
        val m = GuestFiles.parseMeminfo(meminfo)
        assertEquals(11811160L, m["MemTotal"])
        assertEquals(1024000L, m["Inactive(anon)"])
        assertEquals("unitless rows count too", 0L, m["HugePages_Total"])
        assertTrue(GuestFiles.parseMeminfo("garbage\n\n").isEmpty())
    }

    @Test fun kernelVersionsCompare() {
        assertTrue(GuestFiles.kernelAtLeast("6.6.102-android15-8", 5, 11))
        assertTrue(GuestFiles.kernelAtLeast("5.11.0", 5, 11))
        assertFalse(GuestFiles.kernelAtLeast("5.10.218-android12-9", 5, 11))
        assertFalse(GuestFiles.kernelAtLeast("4.19.157", 5, 4))
        assertTrue("unknown counts as new", GuestFiles.kernelAtLeast("", 5, 9))
    }

    @Test fun capLastCapFollowsTheKernelThatAddedTheCapabilities() {
        fun cap(release: String) = GuestFiles.procSysValues(release, tablet).getValue("/proc/sys/kernel/cap_last_cap")
        assertEquals("40", cap("6.6.102-android15-8"))
        assertEquals("40", cap("5.10.218-android12-9"))
        assertEquals("39", cap("5.8.0"))
        assertEquals("37", cap("5.4.289-android11"))
        assertEquals("37", cap("4.14.336"))
        assertEquals("36", cap("3.10.0"))
        assertEquals("40", cap(""))
    }

    @Test fun limitsFollowTheKernelsOwnRules() {
        val v = GuestFiles.procSysValues("6.6.102-android15-8", tablet)
        val mem = 11811160L * 1024
        assertEquals((mem / 25 / 1080).toString(), v["/proc/sys/fs/inotify/max_user_watches"])
        assertEquals((11811160L / 10).toString(), v["/proc/sys/fs/file-max"])
        assertEquals((mem / (16384 * 8)).toString(), v["/proc/sys/kernel/threads-max"])
        assertEquals("32768", v["/proc/sys/kernel/pid_max"])
        assertEquals("4096", v["/proc/sys/net/core/somaxconn"])
        assertEquals("65534", v["/proc/sys/kernel/overflowuid"])
        assertEquals("0", v["/proc/sys/user/max_user_namespaces"])

        val old = GuestFiles.procSysValues("4.19.157", tablet)
        assertEquals("8192", old["/proc/sys/fs/inotify/max_user_watches"])
        assertEquals("128", old["/proc/sys/net/core/somaxconn"])

        val huge = Host(mapOf("MemTotal" to (1L shl 40)), cpus = 64, pid = 1)
        val big = GuestFiles.procSysValues("6.1.0", huge)
        assertEquals("1048576", big["/proc/sys/fs/inotify/max_user_watches"])
        assertEquals("65536", big["/proc/sys/kernel/pid_max"])
    }

    @Test fun pidMaxIsNeverBelowAPidWeCanSee() {
        val v = GuestFiles.procSysValues("6.6.0", tablet.copy(pid = 40000))
        assertEquals("4194304", v["/proc/sys/kernel/pid_max"])
    }

    @Test fun withoutMeminfoTheStockDefaultsStay() {
        val v = GuestFiles.procSysValues("6.6.0", Host(cpus = 4))
        assertEquals(GuestFiles.PROC_SYS_DEFAULTS["/proc/sys/fs/file-max"], v["/proc/sys/fs/file-max"])
        assertEquals("65536", v["/proc/sys/fs/inotify/max_user_watches"])
        assertEquals(GuestFiles.PROC_SYS_DEFAULTS.keys, v.keys)
    }

    @Test fun swapsListTheSwapMeminfoCounts() {
        val s = GuestFiles.swaps(tablet.meminfo).lines()
        assertTrue(s[0].startsWith("Filename"))
        val row = s[1].split(Regex("\\s+"))
        assertEquals(listOf("/dev/block/zram0", "partition", "8388604", "2097152", "-2"), row)
        assertEquals("no swap, header only", 1, GuestFiles.swaps(mapOf("SwapTotal" to 0L)).lines().count { it.isNotEmpty() })
    }

    @Test fun vmstatCountsPagesAtThePageSize() {
        fun field(text: String, key: String) = text.lines().first { it.startsWith("$key ") }.substringAfter(' ').toLong()
        val v4 = GuestFiles.vmstat(tablet.meminfo, 4096)
        assertEquals(409600L / 4, field(v4, "nr_free_pages"))
        assertEquals((4096000L + 4096) / 4, field(v4, "nr_file_pages"))
        assertEquals(0L, field(v4, "pswpin"))
        val v16 = GuestFiles.vmstat(tablet.meminfo, 16384)
        assertEquals(409600L / 16, field(v16, "nr_free_pages"))
        assertTrue(v4.lines().filter { it.isNotEmpty() }.all { Regex("[a-z_]+ \\d+").matches(it) })
    }

    @Test fun prepareFakesEveryHiddenEntryFromTheHost() {
        val dir = Files.createTempDirectory("selkie").toFile()
        try {
            val env = TestEnv.env().copy(filesDir = File(dir, "files"), cacheDir = File(dir, "cache"))
            val fake = GuestFiles.prepare(env, spec, readable = { false }, uptimeSeconds = 10.0, cpus = 8,
                chmod = { _, _ -> }, kernel = { GuestFiles.Kernel("5.4.289-android11", "#1 SMP") }, host = { tablet })
            assertEquals(GuestFiles.FAKE_PROC_ENTRIES.toSet(), fake.keys)
            assertEquals("37\n", fake.getValue("/proc/sys/kernel/cap_last_cap").readText())
            assertEquals("8192\n", fake.getValue("/proc/sys/fs/inotify/max_user_watches").readText())
            assertEquals("128\n", fake.getValue("/proc/sys/fs/inotify/max_user_instances").readText())
            assertEquals("", fake.getValue("/proc/diskstats").readText())
            assertTrue(fake.getValue("/proc/pressure/memory").readText().startsWith("some avg10=0.00"))
            assertTrue(fake.getValue("/proc/swaps").readText().contains("zram0"))
            assertTrue("each fake has its own host file",
                fake.values.map { it.name }.toSet().size == fake.size)
        } finally { dir.deleteRecursively() }
    }

    @Test fun refreshFollowsMemoryAndUptime() {
        val dir = Files.createTempDirectory("selkie").toFile()
        try {
            val env = TestEnv.env().copy(filesDir = File(dir, "files"), cacheDir = File(dir, "cache"))
            GuestFiles.refresh(env, 5.0, 1, tablet)
            assertFalse("only containers that fake them", GuestFiles.fakeProcFile(env, "/proc/vmstat").exists())
            val fake = GuestFiles.prepare(env, spec, readable = { it !in GuestFiles.REFRESHED_ENTRIES },
                uptimeSeconds = 1.0, cpus = 1, chmod = { _, _ -> }, kernel = { GuestFiles.Kernel("", "") },
                host = { tablet })
            val later = tablet.copy(meminfo = tablet.meminfo + mapOf("MemFree" to 8L, "SwapFree" to 8388604L))
            GuestFiles.refresh(env, 99.5, 1, later)
            assertEquals("99.50 89.55\n", fake.getValue("/proc/uptime").readText())
            assertTrue(fake.getValue("/proc/vmstat").readText().startsWith("nr_free_pages 2\n"))
            assertTrue(fake.getValue("/proc/swaps").readText().contains("8388604\t\t0\t"))
            // Unreadable meminfo leaves the memory fakes as they were rather than emptying them.
            GuestFiles.refresh(env, 100.0, 1, Host(cpus = 1))
            assertTrue(fake.getValue("/proc/vmstat").readText().startsWith("nr_free_pages 2\n"))
        } finally { dir.deleteRecursively() }
    }
}
