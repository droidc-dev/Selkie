package io.github.keplersj.selkie.trust

import io.github.keplersj.selkie.engine.SelkieJson
import io.github.keplersj.selkie.engine.parseEngineVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class SealingTest {
    @Test fun theEngineIsAskedOnlyWhereItCouldSeal() {
        val has = setOf(Sealing.FEATURE)
        assertTrue(Sealing.mayAsk(rootMode = true, su = true, features = has))
        assertFalse(Sealing.mayAsk(rootMode = false, su = true, features = has))
        assertFalse(Sealing.mayAsk(rootMode = true, su = false, features = has))
        assertFalse(Sealing.mayAsk(rootMode = true, su = true, features = emptySet()))
    }

    @Test fun onlyAPlainYesCounts() {
        fun answer(json: String) = Sealing.answer(SelkieJson.parseToJsonElement(json))
        assertTrue(answer("""{"sealed":true,"base":1073741824}"""))
        assertFalse(answer("""{"sealed":false,"reason":"this kernel or filesystem has no id-mapped mounts"}"""))
        for (bad in listOf("""{"sealed":"true"}""", """{"sealed":1}""", "{}", "[true]", "true", "null")) {
            assertFalse(bad, answer(bad))
        }
        assertFalse(Sealing.answer(null))
    }

    @Test fun theEnginesFeaturesAreRead() {
        assertEquals(setOf("enter-seal"),
            parseEngineVersion("""{"version":"0.9.0","host_link_protocol":1,"features":["enter-seal",7,null]}""")?.features)
        assertEquals(emptySet<String>(), parseEngineVersion("""{"version":"0.8.0","host_link_protocol":1}""")?.features)
        assertEquals(emptySet<String>(), parseEngineVersion("""{"version":"0.8.0","features":"enter-seal"}""")?.features)
    }

    @Test fun aSealedContainerHasALevelOfItsOwn() {
        // The design's case: dev is unsigned. In the group it lowers everybody; sealed, only itself.
        val grouped = listOf(Trust.Member("default", true), Trust.Member("dev", false))
        assertEquals(TrustLevel.Unsigned, Trust.level("default", grouped, Trust.Choices(group = true)))
        val sealed = listOf(Trust.Member("default", true), Trust.Member("dev", false, root = true))
        assertEquals(TrustLevel.Connected, Trust.level("default", sealed, Trust.Choices(group = true)))
        assertEquals(TrustLevel.Unsigned, Trust.level("dev", sealed, Trust.Choices(group = true, root = setOf("dev"))))
    }

    @Test fun aSealedContainerIsAskedOnItsOwn() {
        val prefs = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
            .getSharedPreferences("sealing-test", android.content.Context.MODE_PRIVATE).also { it.edit().clear().commit() }
        val loc = io.github.keplersj.selkie.link.AndroidState.Access.Location
        val cal = io.github.keplersj.selkie.link.AndroidState.Access.Calendar
        val access = io.github.keplersj.selkie.link.StateAccess
        access.choose(prefs, loc, true, sealed = null)
        access.choose(prefs, cal, true, sealed = "dev")
        assertEquals(setOf(loc), access.chosen(prefs, null))
        assertEquals(setOf(cal), access.chosen(prefs, "dev"))
        assertEquals(emptySet<Any>(), access.chosen(prefs, "scratch"))
        // Selkie reads both from Android, and each container's files leave out the other's.
        assertEquals(setOf(loc, cal), access.union(prefs, listOf("dev", "scratch")))
        assertEquals(cal.files.toSet(), access.withheld(setOf(loc, cal), access.chosen(prefs, null)))
        assertEquals(loc.files.toSet(), access.withheld(setOf(loc, cal), access.chosen(prefs, "dev")))
        access.choose(prefs, cal, false, sealed = "dev")
        assertEquals(emptySet<Any>(), access.chosen(prefs, "dev"))
        assertEquals(setOf(loc), access.chosen(prefs, null))
    }

    @Test fun theScreensSayWhoIsAsked() {
        val text = io.github.keplersj.selkie.ui.StateAccessText
        for (a in io.github.keplersj.selkie.link.AndroidState.Access.entries) {
            val ask = text.askSealed(a, "default")
            assertTrue(ask, ask.startsWith("Let the container \"default\" "))
            val detail = text.detailSealed(a, "default")
            assertFalse(detail, "every container" in detail)
            assertTrue(detail, detail.endsWith(" Other containers will not get it."))
        }
        val trust = io.github.keplersj.selkie.ui.TrustText
        val sealed = listOf(Trust.Member("default", true, root = true))
        assertEquals("Connect a container once, then no more setup", trust.heroTitle(emptyList(), sealed))
        assertEquals("One switch for every container", trust.heroTitle(listOf(Trust.Member("a", true)), sealed))
        assertEquals("Isolated · trusted image · connected: apps, files, notifications and clipboard", trust.sealedMember(sealed[0], true))
        assertEquals("Isolated · unsigned image · kept apart from Android", trust.sealedMember(Trust.Member("dev", false, root = true), false))
    }

    @Test fun androidNotificationsGoToOneSealedConnectedContainer() {
        val n = io.github.keplersj.selkie.link.AndroidNotifications
        val members = listOf(Trust.Member("a", true), Trust.Member("sealed", true, root = true),
            Trust.Member("apart", true, root = true), Trust.Member("dev", false, root = true))
        val choices = Trust.Choices(group = true, root = setOf("sealed", "dev"))
        // Not the group's, not one that isn't connected, not an unsigned one.
        assertEquals(listOf("sealed"), n.eligible(members, choices))
        val prefs = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
            .getSharedPreferences("sealing-test", android.content.Context.MODE_PRIVATE).also { it.edit().clear().commit() }
        assertEquals(null, n.chosen(prefs, members, choices))
        n.choose(prefs, "sealed")
        assertEquals("sealed", n.chosen(prefs, members, choices))
        // Disconnected, it loses them without being asked.
        assertEquals(null, n.chosen(prefs, members, Trust.Choices(group = true)))
        n.choose(prefs, "a")
        assertEquals(null, n.chosen(prefs, members, choices))

        val files = n.files(listOf(io.github.keplersj.selkie.link.AndroidNotifications.Note("Messages", "Ada", "see you\tat 5\nok", 2_000), io.github.keplersj.selkie.link.AndroidNotifications.Note("Mail", null, "newer", 9_000)))
        assertEquals("2", files[n.COUNT])
        assertEquals("9\tMail\t\tnewer\n2\tMessages\tAda\tsee you at 5 ok", files[n.LIST])
        assertEquals(n.MOST, n.files(List(80) { io.github.keplersj.selkie.link.AndroidNotifications.Note("x", "t", "b", it.toLong()) })[n.LIST]!!.lines().size)

        val relay = io.github.keplersj.selkie.platform.NotificationRelay
        assertTrue(relay.shown("org.example", "selkie", ongoing = false, flags = 0))
        assertFalse(relay.shown("selkie", "selkie", ongoing = false, flags = 0))
        assertFalse(relay.shown("org.example", "selkie", ongoing = true, flags = 0))
        assertFalse(relay.shown("org.example", "selkie", ongoing = false, flags = android.app.Notification.FLAG_GROUP_SUMMARY))
    }
}
