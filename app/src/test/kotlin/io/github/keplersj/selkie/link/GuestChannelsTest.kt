package io.github.keplersj.selkie.link

import android.app.NotificationManager
import android.net.Uri
import androidx.core.app.NotificationCompat
import io.github.keplersj.selkie.engine.AppEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32])
class GuestChannelsTest {
    private val context = RuntimeEnvironment.getApplication()
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val channels = GuestChannels(manager)

    @Test fun appChannelsUseDesktopNamesAndContainerGroups() {
        channels.setApps("bluefin", listOf(AppEntry("org.example.Mail.desktop", "Mail")))
        val normal = channels.channel("bluefin", "org.example.Mail", "Wrong name", "normal")
        val urgent = channels.channel("bluefin", "org.example.Mail.desktop", null, "high")
        assertEquals("guest/bluefin/org.example.Mail", normal)
        assertEquals("$normal/urgent", urgent)
        assertEquals("Mail", manager.getNotificationChannel(normal).name.toString())
        assertEquals("Mail · Urgent", manager.getNotificationChannel(urgent).name.toString())
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, manager.getNotificationChannel(normal).importance)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, manager.getNotificationChannel(urgent).importance)
        assertEquals("Linux apps · bluefin", manager.getNotificationChannelGroup("guest/bluefin").name.toString())
        assertEquals("guest/bluefin", manager.getNotificationChannel(normal).group)
        assertNotEquals(normal, channels.channel("aurora", "org.example.Mail", null, "normal"))
    }

    @Test fun fallbackAndNameMatching() {
        channels.setApps("bluefin", listOf(AppEntry("mail.desktop", "Mail")))
        assertEquals("guest/bluefin/mail", channels.channel("bluefin", null, "Mail", "normal"))
        assertEquals("guest/bluefin/~other", channels.channel("bluefin", null, "Unknown", "low"))
        assertEquals("guest/bluefin/~other/urgent", channels.channel("bluefin", "../bad", null, "urgent"))
        assertEquals("Other Linux apps", manager.getNotificationChannel("guest/bluefin/~other").name.toString())
        assertEquals(GuestNotification.CHANNEL_LOW, channels.channel("", null, null, "low"))
        channels.setApps("bluefin", listOf(AppEntry("mail.desktop", "Mail"), AppEntry("other.desktop", "Mail")))
        assertEquals("guest/bluefin/~other", channels.channel("bluefin", null, "Mail", "normal"))
    }

    @Test fun existingChannelSettingsAreNeverReplaced() {
        val id = channels.channel("bluefin", "mail", "Mail", "normal")
        val channel = manager.getNotificationChannel(id)
        channel.importance = NotificationManager.IMPORTANCE_LOW
        channel.setSound(Uri.parse("content://example/sound"), null)
        channels.channel("bluefin", "mail", "Changed", "normal")
        assertEquals(NotificationManager.IMPORTANCE_LOW, manager.getNotificationChannel(id).importance)
        assertEquals(Uri.parse("content://example/sound"), manager.getNotificationChannel(id).sound)
    }

    @Test fun unavailableAppsKeepTheirChannelsAndNames() {
        val id = channels.channel("bluefin", "missing", "Missing", "normal")
        manager.getNotificationChannel(id).importance = NotificationManager.IMPORTANCE_LOW
        channels.setApps("bluefin", listOf(AppEntry("missing.desktop", "Missing", available = false)))
        assertEquals(NotificationManager.IMPORTANCE_LOW, manager.getNotificationChannel(id).importance)
        assertEquals("$id/urgent", manager.getNotificationChannel("$id/urgent").id)
        assertEquals(id, channels.channel("bluefin", null, "Missing", "normal"))
    }

    @Test fun refreshRemovesOnlyUninstalledAppChannelsEvenAfterRestart() {
        val removed = channels.channel("bluefin", "removed", null, "normal")
        val kept = channels.channel("bluefin", "kept", null, "normal")
        val hidden = channels.channel("bluefin", "hidden", null, "normal")
        val other = channels.channel("bluefin", null, null, "normal")
        val job = channels.channel("bluefin", null, null, "normal", job = true)
        val terminal = channels.terminalChannel("bluefin")
        val differentContainer = channels.channel("aurora", "removed", null, "normal")
        manager.getNotificationChannel(kept).importance = NotificationManager.IMPORTANCE_LOW

        GuestChannels(manager).setApps("bluefin", listOf(AppEntry("kept.desktop", "Kept")), listOf("hidden.desktop"))

        assertNull(manager.getNotificationChannel(removed))
        assertNull(manager.getNotificationChannel("$removed/urgent"))
        assertEquals(NotificationManager.IMPORTANCE_LOW, manager.getNotificationChannel(kept).importance)
        assertEquals("$kept/urgent", manager.getNotificationChannel("$kept/urgent").id)
        assertEquals(hidden, manager.getNotificationChannel(hidden).id)
        assertEquals("$hidden/urgent", manager.getNotificationChannel("$hidden/urgent").id)
        assertEquals(other, manager.getNotificationChannel(other).id)
        assertEquals(job, manager.getNotificationChannel(job).id)
        assertEquals(terminal, manager.getNotificationChannel(terminal).id)
        assertEquals(differentContainer, manager.getNotificationChannel(differentContainer).id)

        channels.setApps("bluefin", emptyList())
        assertNull(manager.getNotificationChannel(kept))
        assertNull(manager.getNotificationChannel("$kept/urgent"))
        assertEquals(other, manager.getNotificationChannel(other).id)
        assertEquals(terminal, manager.getNotificationChannel(terminal).id)
    }

    @Test fun terminalChannelIsSeparateAndPreservesSettings() {
        val id = channels.terminalChannel("bluefin")
        val channel = manager.getNotificationChannel(id)
        assertEquals("guest/bluefin/~terminal", id)
        assertEquals("Terminal", channel.name.toString())
        assertEquals("guest/bluefin", channel.group)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, channel.importance)
        channel.importance = NotificationManager.IMPORTANCE_LOW
        channel.setSound(Uri.parse("content://example/sound"), null)
        assertEquals(id, channels.terminalChannel("bluefin"))
        assertEquals(NotificationManager.IMPORTANCE_LOW, manager.getNotificationChannel(id).importance)
        assertEquals(Uri.parse("content://example/sound"), manager.getNotificationChannel(id).sound)
        assertNotEquals(id, channels.terminalChannel("aurora"))
        assertEquals(GuestNotification.CHANNEL, channels.terminalChannel(""))
        channels.removeContainer("bluefin")
        assertNull(manager.getNotificationChannel(id))
    }

    @Test fun lowPostsSilentlyAndJobsHaveTheirOwnChannel() {
        val notifier = GuestNotifier(context)
        notifier.show(GuestNotification(GuestNotification.scopedKey("bluefin", "1"), "Low", priority = "low"))
        val low = manager.activeNotifications.single().notification
        assertEquals("guest/bluefin/~other", low.channelId)
        assertEquals(NotificationCompat.GROUP_ALERT_SUMMARY, low.groupAlertBehavior)
        val job = channels.channel("bluefin", "mail", "Mail", "high", job = true)
        assertEquals("guest/bluefin/~jobs", job)
        assertEquals("Running tasks · bluefin", manager.getNotificationChannel(job).name.toString())
        assertEquals(NotificationManager.IMPORTANCE_LOW, manager.getNotificationChannel(job).importance)
    }

    @Test fun containerRemovalKeepsOtherContainersAndSharedFallback() {
        val bluefin = channels.channel("bluefin", "mail", null, "normal")
        val aurora = channels.channel("aurora", "mail", null, "normal")
        channels.removeContainer("bluefin")
        assertNull(manager.getNotificationChannel(bluefin))
        assertNull(manager.getNotificationChannel("$bluefin/urgent"))
        assertEquals(aurora, manager.getNotificationChannel(aurora).id)
    }
}
