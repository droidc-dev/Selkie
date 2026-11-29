package io.github.keplersj.selkie.display

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.Looper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GuestClipboardTest {
    private val ctx get() = RuntimeEnvironment.getApplication()
    private val cm get() = ctx.getSystemService(ClipboardManager::class.java)

    @Test fun aGuestCopyBecomesAndroidsClip() {
        GuestClipboard.writer(ctx).copied("hello from GNOME")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("hello from GNOME", GuestClipboard.read(ctx))
        assertEquals(GuestClipboard.LABEL, cm.primaryClipDescription?.label)
    }

    @Test fun readsTheClipsText() {
        cm.setPrimaryClip(ClipData.newPlainText("notes", "from Android"))
        assertEquals("from Android", GuestClipboard.read(ctx))
        cm.setPrimaryClip(ClipData.newPlainText("notes", ""))
        assertNull("empty text is no text", GuestClipboard.read(ctx))
        cm.clearPrimaryClip()
        assertNull(GuestClipboard.read(ctx))
    }

    @Test fun eachClipIsOfferedOncePerCompositor() {
        val offers = GuestClipboard.Offers()
        val clip = ClipDescription("notes", arrayOf(ClipDescription.MIMETYPE_TEXT_PLAIN))
        val first = Any()
        assertTrue(offers.wants(first, clip))
        assertFalse("the same clip again", offers.wants(first, clip))
        val second = Any()
        assertTrue("a new compositor gets it too", offers.wants(second, clip))
    }

    @Test fun selkiesOwnClipIsNotReadBack() {
        val offers = GuestClipboard.Offers()
        val own = ClipDescription(GuestClipboard.LABEL, arrayOf(ClipDescription.MIMETYPE_TEXT_PLAIN))
        assertFalse(offers.wants(Any(), own))
    }

    @Test fun noClipIsOfferedAsNoText() {
        val offers = GuestClipboard.Offers()
        val c = Any()
        assertTrue(offers.wants(c, null))
        assertFalse(offers.wants(c, null))
    }
}
