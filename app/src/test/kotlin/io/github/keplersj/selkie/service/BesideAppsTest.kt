package io.github.keplersj.selkie.service

import io.github.keplersj.selkie.engine.AppEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BesideAppsTest {
    private val files = AppEntry(id = "org.gnome.Nautilus", name = "Files", argv = listOf("nautilus"))
    private val editor = AppEntry(id = "org.gnome.TextEditor", name = "Text Editor", argv = listOf("gnome-text-editor"))
    private val showing = ServiceState(container = "default", desktop = DesktopState.Running(100, 100),
        desktopContainer = "default", desktopApp = files)

    @Test fun an_app_opens_beside_another_app_of_the_same_container_only() {
        assertNull(BesideApps.problem(showing, editor))
        assertTrue(BesideApps.problem(ServiceState(container = "default"), editor)!!.startsWith("Nothing is open"))
        assertTrue(BesideApps.problem(showing.copy(desktopApp = null), editor)!!.startsWith("Close the desktop"))
        assertTrue(BesideApps.problem(showing.copy(container = "work"), editor)!!.contains("only within one container"))
        assertTrue(BesideApps.problem(showing.copy(rootMode = true), editor)!!.contains("root mode"))
    }

    @Test fun there_is_a_limit_and_closed_apps_do_not_count() {
        val open = (1..BesideApps.MAX).map { BesideApp("default/$it", "default", editor, DesktopState.Running(1, 1)) }
        assertEquals("Close an app first. Selkie shows up to 4 at a time.", BesideApps.problem(showing.copy(besideApps = open), editor))
        val oneFailed = open.dropLast(1) + BesideApp("default/x", "default", editor, DesktopState.Failed("no", ""))
        assertNull(BesideApps.problem(showing.copy(besideApps = oneFailed), editor))
    }

    @Test fun each_gets_the_first_free_socket_after_the_main_one() {
        assertEquals("wayland-1", BesideApps.socketName(emptyList()))
        assertEquals("wayland-2", BesideApps.socketName(listOf("wayland-1", "wayland-3")))
        assertEquals("default/a.b", BesideApps.key("default", "a.b"))
    }

    @Test fun a_root_request_is_confirmed_only_when_allowing_and_only_if_asked_for() {
        assertTrue(RootConfirm.needed(RootChoice.Once, enabled = true, secure = true))
        assertTrue(RootConfirm.needed(RootChoice.WhileRunning, enabled = true, secure = true))
        assertEquals(false, RootConfirm.needed(RootChoice.Deny, enabled = true, secure = true))
        assertEquals(false, RootConfirm.needed(RootChoice.Once, enabled = false, secure = true))
        assertEquals(false, RootConfirm.needed(RootChoice.Once, enabled = true, secure = false))
        assertEquals("One command in work", RootConfirm.subtitle("work", RootChoice.Once))
    }

    @Test fun only_containers_switched_on_start_with_the_phone() {
        val all = mapOf("boot.work" to true, "boot.default" to true, "boot.old" to false, "boot." to true,
            "root.confirm" to true, "boot.n" to "yes")
        assertEquals(listOf("default", "work"), io.github.keplersj.selkie.platform.StartAtBoot.chosen(all))
    }

    @Test fun the_service_declares_capture_only_while_it_is_in_use() {
        assertEquals(0, ForegroundUse.types(33, microphone = true, camera = true))
        assertEquals(android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE, ForegroundUse.types(34, false, false))
        assertEquals(android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or
            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE, ForegroundUse.types(35, true, false))
        assertEquals(android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or
            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA, ForegroundUse.types(35, true, true))
        assertEquals("Camera in use", ForegroundUse.text(false, true))
        assertEquals(null, ForegroundUse.text(false, false))
    }

    @Test fun the_desktop_pauses_only_off_screen_and_never_mid_call() {
        assertEquals(true, DesktopPause.shouldPause(enabled = true, running = true, shown = false, busy = false))
        assertEquals(false, DesktopPause.shouldPause(enabled = false, running = true, shown = false, busy = false))
        assertEquals(false, DesktopPause.shouldPause(enabled = true, running = false, shown = false, busy = false))
        assertEquals(false, DesktopPause.shouldPause(enabled = true, running = true, shown = true, busy = false))
        assertEquals(false, DesktopPause.shouldPause(enabled = true, running = true, shown = false, busy = true))
    }
}
