package io.github.keplersj.selkie.service

import android.app.Notification
import io.github.keplersj.selkie.engine.DroidcError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OperationNotificationsTest {
    @Test
    fun doneAndFailedArePlainAutoCancellingNotifications() {
        val notifications = OperationNotifications(RuntimeEnvironment.getApplication())
        val done = notifications.finished(Operation.Done(OpKind.UPGRADE, "finished"))
        val failed = notifications.finished(Operation.Failed(
            OpKind.ROLLBACK, null, false, DroidcError(message = "error"), ""))
        assertEquals("finished", done.extras.getCharSequence(Notification.EXTRA_TEXT))
        assertEquals("error", failed.extras.getCharSequence(Notification.EXTRA_TEXT))
        for (n in listOf(done, failed)) {
            assertTrue(n.flags and Notification.FLAG_AUTO_CANCEL != 0)
            assertFalse(n.flags and Notification.FLAG_ONGOING_EVENT != 0)
            assertEquals(600_000L, n.timeoutAfter)
        }
    }
}
