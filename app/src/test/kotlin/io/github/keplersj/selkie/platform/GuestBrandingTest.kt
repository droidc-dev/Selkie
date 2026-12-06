package io.github.keplersj.selkie.platform

import android.app.Notification
import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.app.NotificationCompat
import io.github.keplersj.selkie.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GuestBrandingTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Test fun hostIdentityPrecedesUntrustedDetails() {
        val branding = GuestBranding("bluefin")
        assertEquals("bluefin", branding.label(""))
        assertEquals("bluefin · Other container", branding.label("Other container"))
        assertEquals("bluefin · fedora", branding.label("\u202efedora\n"))
        val notification = branding.notification(NotificationCompat.Builder(context, "guest"), "Other container").build()
        assertEquals(R.drawable.ic_guest_notification, notification.smallIcon.resId)
        assertEquals("bluefin · Other container", notification.extras.getCharSequence(Notification.EXTRA_SUB_TEXT))
        assertEquals("bluefin · Other container", branding.taskDescription("Other container").label)
    }

    @Test @Config(sdk = [32]) fun taskDescriptionKeepsContainerIdentityBeforeTheBuilderExisted() {
        assertEquals("bluefin · fedora", GuestBranding("bluefin").taskDescription("fedora").label)
    }

    @Test fun badgeIsDrawnOverGuestArtworkWithoutChangingTheOriginal() {
        val original = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        original.eraseColor(Color.RED)
        val badged = GuestBranding("bluefin").artwork(context, original)
        assertEquals(Color.RED, original.getPixel(85, 85))
        assertNotEquals(Color.RED, badged.getPixel(85, 85))
        assertEquals(Color.RED, badged.getPixel(10, 10))
    }
}
