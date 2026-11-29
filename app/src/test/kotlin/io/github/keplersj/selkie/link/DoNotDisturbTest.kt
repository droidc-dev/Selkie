package io.github.keplersj.selkie.link

import android.app.NotificationManager
import android.content.Intent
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
class DoNotDisturbTest {
    private val ctx get() = RuntimeEnvironment.getApplication()
    private val nm get() = ctx.getSystemService(NotificationManager::class.java)

    @Test fun everyFilterButAllIsDoNotDisturb() {
        assertFalse(DoNotDisturb.isOn(NotificationManager.INTERRUPTION_FILTER_ALL))
        assertFalse(DoNotDisturb.isOn(NotificationManager.INTERRUPTION_FILTER_UNKNOWN))
        assertTrue(DoNotDisturb.isOn(NotificationManager.INTERRUPTION_FILTER_PRIORITY))
        assertTrue(DoNotDisturb.isOn(NotificationManager.INTERRUPTION_FILTER_ALARMS))
        assertTrue(DoNotDisturb.isOn(NotificationManager.INTERRUPTION_FILTER_NONE))
        assertEquals("""{"kind":"do-not-disturb","on":true}""", DoNotDisturb.line(true))
    }

    @Test fun theWatcherFollowsTheFilter() {
        shadowOf(nm).setNotificationPolicyAccessGranted(true)
        nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
        val sent = mutableListOf<String>()
        val w = DoNotDisturbWatcher(ctx) { sent += it }
        w.start()
        assertEquals(DoNotDisturb.line(false), w.current)

        nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
        ctx.sendBroadcast(Intent(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED))
        shadowOf(Looper.getMainLooper()).idle()
        // Priority to alarms only is still on: no new line.
        nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALARMS)
        ctx.sendBroadcast(Intent(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED))
        shadowOf(Looper.getMainLooper()).idle()
        nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
        ctx.sendBroadcast(Intent(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(DoNotDisturb.line(true), DoNotDisturb.line(false)), sent)

        w.stop()
        assertNull(w.current)
    }
}
