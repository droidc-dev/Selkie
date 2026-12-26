package io.github.keplersj.selkie

import io.github.keplersj.selkie.engine.ShellSpec
import io.github.keplersj.selkie.proot.GuestFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PortalOverlayTest {
    @get:Rule val temp = TemporaryFolder()

    /** xdg-desktop-portal 1.20's user unit, as Fedora and Debian ship it. */
    private val unit = """
        [Unit]
        Description=Portal service
        PartOf=graphical-session.target
        Requisite=graphical-session.target
        After=graphical-session.target

        [Service]
        Type=dbus
        BusName=org.freedesktop.portal.Desktop
        ExecStart=/usr/libexec/xdg-desktop-portal
        Slice=session.slice
    """.trimIndent() + "\n"

    @Test
    fun the_copy_starts_without_a_desktop_and_still_stops_with_one() {
        val out = GuestFiles.portalUnitWithoutDesktop(unit)!!
        assertEquals(unit.replace("Requisite=graphical-session.target\nAfter=graphical-session.target\n", ""), out)
        assertTrue("PartOf=graphical-session.target" in out)
    }

    @Test
    fun other_things_it_waits_for_are_kept() {
        assertEquals("[Unit]\nAfter=dbus.socket basic.target\n",
            GuestFiles.portalUnitWithoutDesktop("[Unit]\nAfter=dbus.socket graphical-session.target basic.target\n"))
    }

    @Test
    fun a_unit_that_needs_no_desktop_gets_no_copy() {
        assertNull(GuestFiles.portalUnitWithoutDesktop("[Unit]\nPartOf=graphical-session.target\n[Service]\nExecStart=/bin/true\n"))
    }

    @Test
    fun the_overlay_is_bound_over_the_image_unit_and_leaves_the_image_alone() {
        val rootfs = temp.newFolder("rootfs")
        val image = rootfs.resolve("usr/lib/systemd/user").apply { mkdirs() }.resolve("xdg-desktop-portal.service")
        image.writeText(unit)
        val env = TestEnv.env().copy(filesDir = temp.newFolder("files"))

        val overlays = GuestFiles.preparePortalWithoutDesktop(env, ShellSpec(rootfs.path))

        assertEquals(setOf("/usr/lib/systemd/user/xdg-desktop-portal.service"), overlays.keys)
        assertTrue("Requisite" !in overlays.values.single().readText())
        assertEquals(unit, image.readText())
    }

    @Test
    fun an_image_without_the_portal_or_with_a_link_out_of_it_gets_nothing() {
        val rootfs = temp.newFolder("rootfs")
        val env = TestEnv.env().copy(filesDir = temp.newFolder("files"))
        assertTrue(GuestFiles.preparePortalWithoutDesktop(env, ShellSpec(rootfs.path)).isEmpty())

        val outside = temp.newFile("host.service").apply { writeText(unit) }
        val dir = rootfs.resolve("usr/lib/systemd/user").apply { mkdirs() }
        java.nio.file.Files.createSymbolicLink(dir.resolve("xdg-desktop-portal.service").toPath(), outside.toPath())
        assertTrue(GuestFiles.preparePortalWithoutDesktop(env, ShellSpec(rootfs.path)).isEmpty())
    }
}
