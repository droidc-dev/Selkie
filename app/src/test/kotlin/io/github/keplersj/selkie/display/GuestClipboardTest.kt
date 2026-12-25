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

    @org.junit.Rule @JvmField val tmp = org.junit.rules.TemporaryFolder()

    @Test fun one_copied_image_is_kept_and_only_of_a_carried_type_and_size() {
        val cache = tmp.newFolder("cache")
        val png = GuestClipboard.saveImage(cache, "image/png", byteArrayOf(1, 2, 3))!!
        assertEquals("clip.png", png.name)
        val jpg = GuestClipboard.saveImage(cache, "image/jpeg", byteArrayOf(4))!!
        assertEquals(listOf("clip.jpg"), jpg.parentFile!!.list()!!.toList())
        assertNull(GuestClipboard.saveImage(cache, "image/svg+xml", byteArrayOf(1)))
        assertNull(GuestClipboard.saveImage(cache, "image/png", ByteArray(0)))
        assertNull(GuestClipboard.saveImage(cache, "image/png", ByteArray(GuestClipboard.MAX_IMAGE + 1)))
    }

    @Test fun reading_stops_at_the_limit() {
        assertEquals(3, GuestClipboard.limited(byteArrayOf(1, 2, 3).inputStream(), 3)!!.size)
        assertNull(GuestClipboard.limited(byteArrayOf(1, 2, 3, 4).inputStream(), 3))
        assertNull(GuestClipboard.limited(ByteArray(0).inputStream(), 3))
    }

    @Test fun a_clip_with_an_image_names_the_type_selkie_carries() {
        assertEquals("image/png", GuestClipboard.imageType(ClipDescription("x", arrayOf("image/png"))))
        assertNull(GuestClipboard.imageType(ClipDescription("x", arrayOf("image/webp"))))
        assertNull(GuestClipboard.imageType(null))
    }

    @Test fun a_drop_is_text_or_a_carried_image_or_nothing() {
        assertEquals("text/plain", GuestClipboard.dropType(ClipDescription("x", arrayOf("text/plain"))))
        assertEquals("text/plain", GuestClipboard.dropType(ClipDescription("x", arrayOf("text/html", "image/png"))))
        assertEquals("image/jpeg", GuestClipboard.dropType(ClipDescription("x", arrayOf("image/jpeg"))))
        assertNull(GuestClipboard.dropType(ClipDescription("x", arrayOf("application/pdf"))))
        assertNull(GuestClipboard.dropType(null))
    }
}
