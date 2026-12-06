package io.github.keplersj.selkie.media

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.media.MediaMetadata
import android.os.Looper
import io.github.keplersj.selkie.R
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32])
class MediaBridgeBrandingTest {
    @Test fun notificationAndSessionMetadataKeepContainerIdentity() {
        val context = RuntimeEnvironment.getApplication()
        val bridge = MediaBridge(context, "bluefin", hostPath = { null }, send = {}, contentIntent = null,
            actionIntent = { PendingIntent.getActivity(context, 0, Intent(), PendingIntent.FLAG_IMMUTABLE) })
        val player = GuestPlayer(name = "player", identity = "fedora", title = "Song", artist = "Artist")
        bridge.update(GuestMediaSnapshot(active = player.name, players = listOf(player)))
        shadowOf(Looper.getMainLooper()).idle()

        val notification = context.getSystemService(NotificationManager::class.java).activeNotifications.single().notification
        assertEquals(R.drawable.ic_guest_notification, notification.smallIcon.resId)
        assertEquals("bluefin", notification.extras.getCharSequence(Notification.EXTRA_SUB_TEXT))
        assertEquals("bluefin · Artist", notification.extras.getCharSequence(Notification.EXTRA_TEXT))
        // Robolectric's MediaController never sees what a MediaSession was given, so read what the bridge builds.
        val metadata = bridge.metadata(player, cover = null)
        assertEquals("bluefin · Artist", metadata.getString(MediaMetadata.METADATA_KEY_ARTIST))
        assertEquals("bluefin · Artist", metadata.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE))
        bridge.release()
        shadowOf(Looper.getMainLooper()).idle()
    }
}
