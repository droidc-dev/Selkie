package io.github.keplersj.selkie.link

import android.app.Notification
import android.app.NotificationManager
import androidx.core.app.NotificationCompat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32])
class GuestNotifierVisibilityTest {
    @Test fun sameNotificationIsSilentOnlyWhileItsContainerIsVisible() {
        val context = RuntimeEnvironment.getApplication()
        val manager = context.getSystemService(NotificationManager::class.java)
        var screenOn = true
        val visibility = GuestVisibility { screenOn }
        val notifier = GuestNotifier(context, visibility::isVisible)
        val n = GuestNotification(
            key = GuestNotification.scopedKey("bluefin", "fdo:1"),
            title = "Hello", body = "From the guest", priority = "high",
        )
        val desktop = Any()
        visibility.show(desktop, "bluefin")
        notifier.show(n)
        val silent = manager.activeNotifications.single().notification
        assertEquals(NotificationCompat.GROUP_ALERT_SUMMARY, silent.groupAlertBehavior)
        assertEquals("Hello", silent.extras.getCharSequence(Notification.EXTRA_TITLE))
        assertEquals(n.key, NotificationCompat.WearableExtender(silent).dismissalId)
        assertEquals(GuestNotification.CHANNEL_URGENT, silent.channelId)

        screenOn = false
        notifier.cancel(n.key)
        notifier.show(n)
        val alerting = manager.activeNotifications.single().notification
        assertNotEquals(NotificationCompat.GROUP_ALERT_SUMMARY, alerting.groupAlertBehavior)
        assertEquals(silent.channelId, alerting.channelId)
        assertEquals(n.key, NotificationCompat.WearableExtender(alerting).dismissalId)

        screenOn = true
        visibility.hide(desktop)
        notifier.cancel(n.key)
        notifier.show(n)
        assertNotEquals(NotificationCompat.GROUP_ALERT_SUMMARY, manager.activeNotifications.single().notification.groupAlertBehavior)

        visibility.show(desktop, "aurora")
        notifier.cancel(n.key)
        notifier.show(n)
        assertNotEquals(NotificationCompat.GROUP_ALERT_SUMMARY, manager.activeNotifications.single().notification.groupAlertBehavior)
    }
}
