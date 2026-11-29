package io.github.keplersj.selkie

import io.github.keplersj.selkie.engine.ShellSpec
import io.github.keplersj.selkie.proot.GuestFiles
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GuestIdentityTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun addsAndroidSupplementaryGroupsAndNamesUnknownGids() {
        val rootfs = temp.newFolder("rootfs")
        val imageGroup = rootfs.resolve("etc").apply { mkdir() }.resolve("group")
        val base = "root:x:0:\n"
        imageGroup.writeText(base)
        val env = TestEnv.env().copy(filesDir = temp.newFolder("files"), uid = 10280, gid = 10280)

        val groups =
            GuestFiles.prepareIdentity(
                env,
                ShellSpec(rootfs.path),
                intArrayOf(3003, 9997, 20280, 50280, 12345),
            )

        assertEquals(
            """
            root:x:0:
            selkie:x:10280:
            aid_inet:x:3003:selkie
            aid_everybody:x:9997:selkie
            aid_cache_10280:x:20280:selkie
            aid_shared_10280:x:50280:selkie
            aid_12345:x:12345:selkie
            """
                .trimIndent() + "\n",
            groups.getValue("/etc/group").readText(),
        )
        assertEquals(base, imageGroup.readText())
    }

    @Test
    fun keepsImageEntriesAndAvoidsDuplicateNamesAndGids() {
        val base =
            "wheel:x:10:admin\nnetwork:x:3003:daemon\napp:x:10280:\naid_everybody:x:42:\naid_9997:x:43:"
        val gids = intArrayOf(10280, 3003, 9997, 9997)

        val groups = GuestFiles.groupWithGid(base, 10280, gids)

        assertEquals("$base\naid_9997_1:x:9997:selkie\n", groups)
        assertEquals(groups, GuestFiles.groupWithGid(groups, 10280, gids))
    }

    @Test
    fun namesSecondaryAndroidUserCacheGroups() {
        assertEquals(
            "selkie:x:110280:\naid_cache_10280:x:120280:selkie\n",
            GuestFiles.groupWithGid("", 110280, intArrayOf(120280)),
        )
    }
}
