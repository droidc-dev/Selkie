package io.github.keplersj.selkie.link

import android.app.Notification
import android.app.NotificationManager
import android.os.Looper
import androidx.core.app.NotificationCompat
import io.github.keplersj.selkie.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32])
class GuestNotifierVisibilityTest {
    @Test fun unscopedNotificationsAreNotPosted() {
        val context = RuntimeEnvironment.getApplication()
        val notifier = GuestNotifier(context)
        notifier.show(GuestNotification("guest-controlled-key", "private"))
        assertEquals(0, context.getSystemService(NotificationManager::class.java).activeNotifications.size)
    }

    @Test fun summaryDismissalIntentsDoNotCollideOnHash() {
        val context = RuntimeEnvironment.getApplication()
        val manager = context.getSystemService(NotificationManager::class.java)
        val notifier = GuestNotifier(context)
        for (app in listOf("Aa", "BB")) {
            repeat(11) {
                notifier.show(GuestNotification(
                    GuestNotification.scopedKey("bluefin", "$app:$it"), "private", appId = app,
                ))
            }
        }
        shadowOf(Looper.getMainLooper()).idleFor(5, TimeUnit.SECONDS)
        val summaries = manager.activeNotifications.filter {
            it.notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString().startsWith("1 more from")
        }
        assertEquals(2, summaries.size)
        assertNotEquals(summaries[0].notification.deleteIntent, summaries[1].notification.deleteIntent)
        assertNotEquals(
            shadowOf(summaries[0].notification.deleteIntent).savedIntent.getStringExtra(GuestNotifier.EXTRA_KEY),
            shadowOf(summaries[1].notification.deleteIntent).savedIntent.getStringExtra(GuestNotifier.EXTRA_KEY),
        )
    }

    @Test fun burstSummaryIsPostedAndRemovedWithItsContainer() {
        val context = RuntimeEnvironment.getApplication()
        val manager = context.getSystemService(NotificationManager::class.java)
        val notifier = GuestNotifier(context)
        repeat(12) {
            notifier.show(GuestNotification(
                GuestNotification.scopedKey("bluefin", "fdo:$it"), "private $it", appName = "Mail",
            ))
        }
        shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS)
        assertEquals(11, manager.activeNotifications.size)
        val summary = manager.activeNotifications.single {
            it.notification.extras.getCharSequence(Notification.EXTRA_TITLE) == "2 more from Mail"
        }.notification
        assertEquals(NotificationCompat.VISIBILITY_PRIVATE, summary.visibility)
        assertEquals(R.drawable.ic_guest_notification, summary.smallIcon.resId)
        assertEquals("bluefin", summary.extras.getCharSequence(Notification.EXTRA_SUB_TEXT))
        assertEquals("bluefin", summary.publicVersion.extras.getCharSequence(Notification.EXTRA_SUB_TEXT))
        notifier.cancelContainer("bluefin")
        assertEquals(0, manager.activeNotifications.size)
    }

    @Test fun delayedUpdateUsesCurrentVisibilityAndKeepsPrivacy() {
        val context = RuntimeEnvironment.getApplication()
        val manager = context.getSystemService(NotificationManager::class.java)
        var visible = false
        val notifier = GuestNotifier(context) { visible }
        val n = GuestNotification(GuestNotification.scopedKey("bluefin", "fdo:1"), "private")
        repeat(4) { notifier.show(n.copy(title = "private $it")) }
        notifier.show(n.copy(title = "latest", lockScreen = "hide"))
        visible = true
        shadowOf(Looper.getMainLooper()).idleFor(250, TimeUnit.MILLISECONDS)
        val posted = manager.activeNotifications.single().notification
        assertEquals("latest", posted.extras.getCharSequence(Notification.EXTRA_TITLE))
        assertEquals(NotificationCompat.VISIBILITY_SECRET, posted.visibility)
        assertEquals(NotificationCompat.GROUP_ALERT_SUMMARY, posted.groupAlertBehavior)
    }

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
        assertEquals("guest/bluefin/~other/urgent", silent.channelId)
        assertEquals(R.drawable.ic_guest_notification, silent.smallIcon.resId)
        assertEquals("bluefin", silent.extras.getCharSequence(Notification.EXTRA_SUB_TEXT))
        assertEquals(R.drawable.ic_guest_notification, silent.publicVersion.smallIcon.resId)
        assertEquals("bluefin", silent.publicVersion.extras.getCharSequence(Notification.EXTRA_SUB_TEXT))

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
