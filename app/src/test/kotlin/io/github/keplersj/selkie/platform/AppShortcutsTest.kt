package io.github.keplersj.selkie.platform

import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import io.github.keplersj.selkie.R
import org.robolectric.RuntimeEnvironment
import io.github.keplersj.selkie.AppActivity
import io.github.keplersj.selkie.engine.AppEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.hypot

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

    @Test fun anActionsIconOpensThatAction() {
        val withAction = editor.copy(argv = listOf("gnome-text-editor"), actions = listOf(
            io.github.keplersj.selkie.engine.AppAction(id = "new-window", name = "New Window", argv = listOf("gnome-text-editor", "-n"))))
        val opened = AppShortcuts.resolve(listOf(withAction), "org.gnome.TextEditor.desktop#new-window")
        assertEquals(listOf("gnome-text-editor", "-n"), opened?.argv)
        assertEquals("Text Editor: New Window", opened?.name)
        // An action the app no longer has, and an app that is gone, open nothing.
        assertNull(AppShortcuts.resolve(listOf(withAction), "org.gnome.TextEditor.desktop#gone"))
        assertNull(AppShortcuts.resolve(emptyList(), "org.gnome.TextEditor.desktop"))
    }

    @Test fun iconsAreKeptInStepUnlessTurnedOff() {
        assertTrue(AppShortcuts.inStep(ctx))
        AppShortcuts.setInStep(ctx, false)
        assertFalse(AppShortcuts.inStep(ctx))
        AppShortcuts.setInStep(ctx, true)
    }

    @Test fun insideTheDesktopIsChosenPerAppAndContainer() {
        InsideDesktop.set(ctx, "fedora", editor.id, true)
        assertTrue(InsideDesktop.chosen(ctx, "fedora", editor.id))
        assertTrue(InsideDesktop.chosen(ctx, "fedora", editor.id + "#new-window"))
        assertFalse(InsideDesktop.chosen(ctx, "bluefin", editor.id))
        InsideDesktop.set(ctx, "fedora", editor.id, false)
        assertFalse(InsideDesktop.chosen(ctx, "fedora", editor.id))
    }

    @Test fun otherIntentsAreNotShortcuts() {
        assertNull(AppShortcuts.target(null))
        assertNull(AppShortcuts.target(Intent(Intent.ACTION_MAIN)))
        assertNull(AppShortcuts.target(Intent(AppShortcuts.ACTION).putExtra(AppShortcuts.EXTRA_CONTAINER, "fedora")))
    }

    @Test fun idsNameTheContainerAndTheApp() {
        assertEquals("app:fedora/org.gnome.TextEditor.desktop", AppShortcuts.id("fedora", "org.gnome.TextEditor.desktop"))
    }

    @Test fun shortcutLabelsAndIconCarryHostIdentity() {
        val info = AppShortcuts.info(ctx, "fedora", editor.copy(name = "bluefin"))
        assertEquals("fedora · bluefin", info.shortLabel.toString())
        assertEquals("fedora · bluefin", info.longLabel.toString())
        assertEquals("fedora · bluefin", AppActivity.taskDescription(AppShortcuts.Target("fedora", editor.id, "bluefin")).label)
    }

    @Test fun shortcutBadgeAndItsRingFitInsideCircularAdaptiveIconSafeZone() {
        for (size in listOf(108, 162, 216, 324, 432)) {
            val bounds = AppShortcuts.badgeBounds(size)
            val offsetX = bounds.centerX() - size / 2f
            val offsetY = bounds.centerY() - size / 2f
            val outerEdge = hypot(offsetX.toDouble(), offsetY.toDouble()) + bounds.width() / 2
            val safeRadius = size * 33.0 / 108.0
            assertTrue("badge extends outside safe zone at $size px: $outerEdge > $safeRadius",
                outerEdge <= safeRadius)
        }
    }

    @Test fun upgradeRefreshesExistingShortcutsWithoutChangingTheirTargets() {
        ctx.getSharedPreferences("shortcut_branding", 0).edit().clear().commit()
        val old = ShortcutInfoCompat.Builder(ctx, AppShortcuts.id("fedora", editor.id))
            .setShortLabel(editor.name)
            .setIcon(IconCompat.createWithResource(ctx, R.drawable.ic_launcher_fg))
            .setIntent(AppShortcuts.intent(ctx, "fedora", editor))
            .build()
        ShortcutManagerCompat.setDynamicShortcuts(ctx, listOf(old))
        AppShortcuts.migrateBranding(ctx)
        val updated = ShortcutManagerCompat.getDynamicShortcuts(ctx).single { it.id == old.id }
        assertEquals("fedora · Text Editor", updated.shortLabel.toString())
        assertEquals(AppShortcuts.Target("fedora", editor.id, editor.name), AppShortcuts.target(updated.intent))
        ShortcutManagerCompat.removeAllDynamicShortcuts(ctx)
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
