package io.github.keplersj.selkie.trust

import io.github.keplersj.selkie.trust.Trust.Choices
import io.github.keplersj.selkie.trust.Trust.Member
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrustTest {
    private val signed = listOf(Member("default", true), Member("scratch", true))

    @Test fun trusted_images_get_the_quiet_bridges_until_connected() {
        assertEquals(TrustLevel.Trusted, Trust.level("default", signed, Choices()))
        assertEquals(TrustLevel.Connected, Trust.level("default", signed, Choices(group = true)))
        assertEquals(TrustLevel.Connected, Trust.level("scratch", signed, Choices(group = true)))
    }

    @Test fun one_unsigned_image_lowers_every_container_in_the_group() {
        val mixed = signed + Member("dev", false)
        for (name in listOf("default", "scratch", "dev"))
            assertEquals(name, TrustLevel.Unsigned, Trust.level(name, mixed, Choices(group = true)))
        assertEquals(listOf("dev"), Trust.lowering(mixed).map { it.name })
    }

    @Test fun an_image_selkie_could_not_read_counts_as_unsigned() {
        assertEquals(TrustLevel.Unsigned, Trust.level("default", listOf(Member("default", null)), Choices(group = true)))
    }

    @Test fun a_container_selkie_does_not_know_gets_nothing() {
        assertEquals(TrustLevel.Unsigned, Trust.level("ghost", signed, Choices(group = true)))
        assertEquals(TrustLevel.Unsigned, Trust.level("default", emptyList(), Choices(group = true)))
    }

    @Test fun a_root_mode_container_stands_alone() {
        val members = signed + Member("sealed", false, root = true) + Member("lab", true, root = true)
        // An unsigned root-mode container doesn't lower the group, and the group's switch isn't its own.
        assertEquals(TrustLevel.Connected, Trust.level("default", members, Choices(group = true)))
        assertEquals(TrustLevel.Unsigned, Trust.level("sealed", members, Choices(group = true, root = setOf("sealed"))))
        assertEquals(TrustLevel.Trusted, Trust.level("lab", members, Choices(group = true)))
        assertEquals(TrustLevel.Connected, Trust.level("lab", members, Choices(root = setOf("lab"))))
        // And the other way: an unsigned image in the group leaves a root-mode container as it was.
        val lowered = members + Member("dev", false)
        assertEquals(TrustLevel.Unsigned, Trust.level("default", lowered, Choices(group = true, root = setOf("lab"))))
        assertEquals(TrustLevel.Connected, Trust.level("lab", lowered, Choices(group = true, root = setOf("lab"))))
    }

    @Test fun each_bridge_opens_at_its_level() {
        for (b in Bridge.entries) assertFalse(b.name, Trust.allows(TrustLevel.Unsigned, b))
        for (b in Bridge.entries) assertTrue(b.name, Trust.allows(TrustLevel.Connected, b))
        val quiet = Bridge.entries.filter { Trust.allows(TrustLevel.Trusted, it) }.toSet()
        assertEquals(setOf(Bridge.Look, Bridge.Power, Bridge.Network, Bridge.DeviceState, Bridge.Sensors, Bridge.StateFiles,
            Bridge.Sound, Bridge.Camera, Bridge.KeepAwake, Bridge.SharedFolders, Bridge.Devices), quiet)
        // Whatever acts on Android, or shows on it outside Selkie, waits for the person's Connect.
        for (b in listOf(Bridge.Notifications, Bridge.MediaControls, Bridge.Clipboard, Bridge.Links, Bridge.Files, Bridge.HomeScreen))
            assertFalse(b.name, Trust.allows(TrustLevel.Trusted, b))
    }

    @Test fun adding_an_unsigned_image_says_who_it_lowers() {
        assertEquals(listOf("default", "scratch"), Trust.lowers(signed, Choices(group = true), trusted = false))
        assertEquals(listOf("default", "scratch"), Trust.lowers(signed, Choices(), trusted = false))
        assertNull(Trust.lowers(signed, Choices(group = true), trusted = true))
        // Already lowered: nothing more to lose.
        assertNull(Trust.lowers(signed + Member("dev", false), Choices(group = true), trusted = false))
        // In root mode it would be on its own.
        assertNull(Trust.lowers(signed, Choices(group = true), trusted = false, root = true))
        // The first container of all lowers nobody else.
        assertEquals(emptyList<String>(), Trust.lowers(emptyList(), Choices(), trusted = false))
    }

    @Test fun choices_follow_the_kind_of_container() {
        val group = Member("default", true)
        val root = Member("lab", true, root = true)
        val c = Choices().with(group, true).with(root, true)
        assertEquals(Choices(group = true, root = setOf("lab")), c)
        assertTrue(c.of(group)); assertTrue(c.of(root))
        assertEquals(Choices(group = true), c.with(root, false))
        // A root-mode choice doesn't outlive its container, or its root mode.
        assertEquals(Choices(group = true), Trust.prune(c, listOf(group, Member("lab", true, root = false))))
        assertEquals(c, Trust.prune(c, listOf(group, root)))
    }
}
