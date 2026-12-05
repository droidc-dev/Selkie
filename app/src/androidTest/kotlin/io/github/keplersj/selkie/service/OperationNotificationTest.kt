package io.github.keplersj.selkie.service

import android.app.Notification
import android.app.NotificationManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import io.github.keplersj.selkie.engine.DroidcError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.FileInputStream

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 36)
class OperationNotificationTest {
    @Test
    fun operationIsPromotableAndCompletionIsPlain() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val manager = context.getSystemService(NotificationManager::class.java)
        instrumentation.uiAutomation.executeShellCommand(
            "pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS").use {
            FileInputStream(it.fileDescriptor).bufferedReader().readText()
        }
        val notifications = OperationNotifications(context)
        val running = Operation.Running(OpKind.UPGRADE, null, "unpack", 1, 2)
        val notification = notifications.running(running, "test", true)
        assertTrue(notification.hasPromotableCharacteristics())
        assertEquals("50%", notification.shortCriticalText)
        assertTrue(notification.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertTrue(notification.extras.getBoolean("android.requestPromotedOngoing"))
        val demoted = notifications.running(running, "test", false)
        assertFalse(demoted.extras.getBoolean("android.requestPromotedOngoing"))
        assertFalse(demoted.hasPromotableCharacteristics())
        try {
            if (manager.canPostPromotedNotifications()) {
                manager.notify(NotificationIds.OPERATION, notification)
                val deadline = System.currentTimeMillis() + 5000
                var posted = manager.activeNotifications.firstOrNull { it.id == NotificationIds.OPERATION }
                while (posted == null && System.currentTimeMillis() < deadline) {
                    Thread.sleep(100)
                    posted = manager.activeNotifications.firstOrNull { it.id == NotificationIds.OPERATION }
                }
                assertTrue("Notification not posted", posted != null)
                assertTrue("Notification not promoted", posted!!.notification.flags and Notification.FLAG_PROMOTED_ONGOING != 0)
            }
            notifications.start("test")
            notifications.update(Operation.Done(OpKind.UPGRADE, "finished"))
            var finished = waitForText(manager, "finished")
            assertTrue(finished.flags and Notification.FLAG_AUTO_CANCEL != 0)
            assertFalse(finished.hasPromotableCharacteristics())
            notifications.start("test2")
            notifications.update(Operation.Failed(OpKind.UPGRADE, null, false, DroidcError(message = "error"), ""))
            finished = waitForText(manager, "error")
            assertEquals("error", finished.extras.getCharSequence(Notification.EXTRA_TEXT))
            assertTrue(finished.flags and Notification.FLAG_AUTO_CANCEL != 0)
            assertFalse(finished.hasPromotableCharacteristics())
        } finally {
            manager.cancel(NotificationIds.OPERATION)
        }
    }

    private fun waitForText(manager: NotificationManager, text: String): Notification {
        val deadline = System.currentTimeMillis() + 5000
        do {
            val n = manager.activeNotifications.firstOrNull { it.id == NotificationIds.OPERATION }?.notification
            if (n?.extras?.getCharSequence(Notification.EXTRA_TEXT) == text) return n
            Thread.sleep(100)
        } while (System.currentTimeMillis() < deadline)
        throw AssertionError("Notification with text $text not posted")
    }
}
