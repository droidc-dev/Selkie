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
}
