package io.github.keplersj.selkie.platform

import android.content.Intent
import androidx.core.content.pm.ShortcutManagerCompat
import org.robolectric.RuntimeEnvironment
import io.github.keplersj.selkie.AppActivity
import io.github.keplersj.selkie.engine.AppEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppShortcutsTest {
    private val ctx get() = RuntimeEnvironment.getApplication()
    private val editor = AppEntry(id = "org.gnome.TextEditor.desktop", name = "Text Editor")

    @Test fun aShortcutOpensItsAppInItsContainer() {
        val intent = AppShortcuts.intent(ctx, "fedora", editor)
        assertEquals(AppActivity::class.java.name, intent.component?.className)
        assertEquals(AppShortcuts.Target("fedora", "org.gnome.TextEditor.desktop", "Text Editor"), AppShortcuts.target(intent))
    }

    @Test fun eachAppAndContainerIsItsOwnDocument() {
        // documentLaunchMode="intoExisting" matches tasks by data, so each app gets its own task.
        val a = AppShortcuts.intent(ctx, "fedora", editor).data
        val b = AppShortcuts.intent(ctx, "bluefin", editor).data
        val c = AppShortcuts.intent(ctx, "fedora", editor.copy(id = "org.gnome.Nautilus.desktop")).data
        assertNotEquals(a, b)
        assertNotEquals(a, c)
        assertEquals(a, AppShortcuts.intent(ctx, "fedora", editor).data)
    }

    @Test fun otherIntentsAreNotShortcuts() {
        assertNull(AppShortcuts.target(null))
        assertNull(AppShortcuts.target(Intent(Intent.ACTION_MAIN)))
        assertNull(AppShortcuts.target(Intent(AppShortcuts.ACTION).putExtra(AppShortcuts.EXTRA_CONTAINER, "fedora")))
    }

    @Test fun idsNameTheContainerAndTheApp() {
        assertEquals("app:fedora/org.gnome.TextEditor.desktop", AppShortcuts.id("fedora", "org.gnome.TextEditor.desktop"))
    }

    @Test fun unavailableAppsCannotBePinned() {
        assertFalse(AppShortcuts.pin(ctx, "fedora", editor.copy(available = false)))
    }

    @Test fun refreshRemovesOnlyUnavailableDynamicShortcutsInThatContainer() {
        val missing = editor.copy(id = "missing.desktop", name = "Missing")
        AppShortcuts.opened(ctx, "fedora", editor)
        AppShortcuts.opened(ctx, "fedora", missing)
        AppShortcuts.opened(ctx, "bluefin", missing)

        AppShortcuts.removeUnavailable(ctx, "fedora", listOf(editor, missing.copy(available = false)))
        val ids = ShortcutManagerCompat.getDynamicShortcuts(ctx).map { it.id }
        assertEquals(true, AppShortcuts.id("fedora", editor.id) in ids)
        assertEquals(false, AppShortcuts.id("fedora", missing.id) in ids)
        assertEquals(true, AppShortcuts.id("bluefin", missing.id) in ids)

        AppShortcuts.opened(ctx, "fedora", missing.copy(available = false))
        assertEquals(false, AppShortcuts.id("fedora", missing.id) in ShortcutManagerCompat.getDynamicShortcuts(ctx).map { it.id })
    }
}
