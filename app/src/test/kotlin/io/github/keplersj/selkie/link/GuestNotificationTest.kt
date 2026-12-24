package io.github.keplersj.selkie.link

import android.app.Notification
import android.app.NotificationManager
import android.os.Looper
import androidx.core.app.NotificationCompat
import io.github.keplersj.selkie.engine.SelkieJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32])
class GuestNotificationTest {
    private fun obj(s: String) = SelkieJson.parseToJsonElement(s) as JsonObject

    @Test fun notifyLinesParse() {
        // As droidc host-link writes them (crates/droidc/tests/notifications.rs).
        val n = GuestNotification.parse(obj(
            """{"kind":"notify","key":"gtk:org.example.Chat-App/m1","app_id":"org.example.Chat-App","title":"Ada",
               "body":"Lunch?","icon":{"names":["avatar-default"]},"priority":"high","category":"im.received",
               "actions":[{"id":"0","label":"Reply","reply":true},{"id":"1","label":"Mark read"},{"label":"no id"}]}"""))!!
        assertEquals("gtk:org.example.Chat-App/m1", n.key)
        assertEquals("Ada", n.title)
        assertEquals("Lunch?", n.body)
        assertEquals("high", n.priority)
        assertEquals("Chat-App", n.source)
        assertEquals(listOf(GuestAction("0", "Reply", true), GuestAction("1", "Mark read")), n.actions)
        assertEquals(GuestNotification.CHANNEL_URGENT, GuestNotification.channelFor(n.priority))
        assertEquals("msg", GuestNotification.androidCategory(n.category))

        val bare = GuestNotification.parse(obj("""{"kind":"notify","key":"fdo:7","app_name":"Evolution","title":"New mail","priority":"normal"}"""))!!
        assertEquals("Evolution", bare.source)
        assertEquals("", bare.body)
        assertEquals(emptyList<GuestAction>(), bare.actions)
        assertEquals(GuestNotification.CHANNEL, GuestNotification.channelFor(bare.priority))
        assertNull(GuestNotification.androidCategory(null))

        assertNull(GuestNotification.parse(obj("""{"kind":"notify","title":"no key"}""")))
    }

    @Test fun hostLinesMatchWhatDroidcReads() {
        val reply = obj(GuestNotification.actionLine("gtk:a/b", "0", "Sure"))
        assertEquals("notification-action", reply["kind"]!!.jsonPrimitive.content)
        assertEquals("gtk:a/b", reply["key"]!!.jsonPrimitive.content)
        assertEquals("0", reply["action"]!!.jsonPrimitive.content)
        assertEquals("Sure", reply["text"]!!.jsonPrimitive.content)
        assertEquals(setOf("kind", "key"), obj(GuestNotification.actionLine("fdo:7", null, null)).keys)
        val closed = obj(GuestNotification.closedLine("fdo:7"))
        assertEquals("notification-closed", closed["kind"]!!.jsonPrimitive.content)
        assertEquals("fdo:7", closed["key"]!!.jsonPrimitive.content)
    }

    @Test fun lockScreenVisibilityDefaultsToPrivate() {
        val context = RuntimeEnvironment.getApplication()
        val manager = context.getSystemService(NotificationManager::class.java)
        val notifier = GuestNotifier(context)
        val cases = listOf(
            "" to NotificationCompat.VISIBILITY_PRIVATE,
            """"lock_screen":"hide"""" to NotificationCompat.VISIBILITY_SECRET,
            """"lock_screen":"hide-content"""" to NotificationCompat.VISIBILITY_PRIVATE,
            """"lock_screen":"show"""" to NotificationCompat.VISIBILITY_PUBLIC,
            """"lock_screen":"unknown"""" to NotificationCompat.VISIBILITY_PRIVATE,
            """"lock_screen":true""" to NotificationCompat.VISIBILITY_PRIVATE,
            """"lock_screen":"show","transient":true""" to NotificationCompat.VISIBILITY_SECRET,
        )
        for ((fields, expected) in cases) {
            val n = GuestNotification.parse(obj("""{"key":"fdo:1"${if (fields.isEmpty()) "" else ",$fields"}}"""))!!
            assertEquals(expected, GuestNotification.visibility(n.lockScreen, n.transient))
            notifier.show(n.copy(key = GuestNotification.scopedKey("bluefin", n.key)))
            shadowOf(Looper.getMainLooper()).idleFor(250, TimeUnit.MILLISECONDS)
            val posted = manager.activeNotifications.single().notification
            assertEquals(expected, posted.visibility)
            assertEquals("New notification", posted.publicVersion!!.extras.getCharSequence(Notification.EXTRA_TEXT))
        }
    }

    @Test fun publicVersionNeverContainsGuestContentOrActions() {
        val context = RuntimeEnvironment.getApplication()
        val manager = context.getSystemService(NotificationManager::class.java)
        val notifier = GuestNotifier(context)
        val n = GuestNotification.parse(obj(
            """{"key":"fdo:1","title":"Private title","body":"Visit <a href=\"https://example.com/secret\">here</a>",
               "body_markup":true,"app_name":"Mail","actions":[{"id":"1","label":"Private action"}]}"""))!!
            .copy(key = GuestNotification.scopedKey("bluefin", "fdo:1"))
        notifier.show(n)
        val posted = manager.activeNotifications.single().notification
        assertEquals(Notification.VISIBILITY_PRIVATE, posted.visibility)
        assertEquals("Visit here", posted.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        val public = posted.publicVersion!!
        assertEquals("Mail", public.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals("bluefin", public.extras.getCharSequence(Notification.EXTRA_SUB_TEXT).toString())
        assertEquals("New notification", public.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertTrue(public.actions.isNullOrEmpty())
    }

    @Test fun jobPublicVersionShowsOnlySafeProgress() {
        val context = RuntimeEnvironment.getApplication()
        val manager = context.getSystemService(NotificationManager::class.java)
        val notifier = GuestNotifier(context)
        val n = GuestNotification.parse(obj(
            """{"key":"job","title":"Private title","body":"Private body","app_name":"Updater",
               "job":{"source":"app"},"progress":{"value":42,"state":"normal"}}"""))!!
            .copy(key = GuestNotification.scopedKey("bluefin", "job"))
        notifier.show(n)
        val public = manager.activeNotifications.single().notification.publicVersion!!
        assertEquals("Updater", public.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals("bluefin", public.extras.getCharSequence(Notification.EXTRA_SUB_TEXT).toString())
        assertEquals("Running", public.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertEquals(42, public.extras.getInt(Notification.EXTRA_PROGRESS))
        assertEquals(100, public.extras.getInt(Notification.EXTRA_PROGRESS_MAX))

        notifier.show(n.copy(progress = null))
        val indeterminate = manager.activeNotifications.single().notification.publicVersion!!
        assertTrue(indeterminate.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
    }

    @Test fun scopedKeysKeepContainersApart() {
        val a = GuestNotification.scopedKey("bluefin", "gtk:a/b:c")
        val b = GuestNotification.scopedKey("aurora", "gtk:a/b:c")
        assertNotEquals(a, b)
        assertEquals("bluefin" to "gtk:a/b:c", GuestNotification.splitScopedKey(a))
        assertEquals("my:box" to "fdo:7", GuestNotification.splitScopedKey(GuestNotification.scopedKey("my:box", "fdo:7")))
        assertEquals("" to "fdo:7", GuestNotification.splitScopedKey(GuestNotification.scopedKey("", "fdo:7")))
        assertNull(GuestNotification.splitScopedKey("fdo:7"))
        assertNull(GuestNotification.splitScopedKey("9:short:x"))
        assertNull(GuestNotification.splitScopedKey(""))
    }

    @org.junit.Test fun only_an_urgent_alarm_or_incoming_call_takes_the_screen() {
        org.junit.Assert.assertTrue(GuestNotification.fullScreen("alarm", "urgent"))
        org.junit.Assert.assertTrue(GuestNotification.fullScreen("alarm.clock", "urgent"))
        org.junit.Assert.assertTrue(GuestNotification.fullScreen("call.incoming", "urgent"))
        org.junit.Assert.assertFalse(GuestNotification.fullScreen("call.ended", "urgent"))
        org.junit.Assert.assertFalse(GuestNotification.fullScreen("alarm", "high"))
        org.junit.Assert.assertFalse(GuestNotification.fullScreen("im.received", "urgent"))
        org.junit.Assert.assertFalse(GuestNotification.fullScreen(null, "urgent"))
    }
}
