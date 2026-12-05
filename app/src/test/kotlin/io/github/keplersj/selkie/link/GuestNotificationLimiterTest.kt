package io.github.keplersj.selkie.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GuestNotificationLimiterTest {
    private class Clock {
        var time = 0L
        var scheduled: Long? = null
        val posts = mutableListOf<GuestNotificationLimiter.Item>()
        val cancelled = mutableListOf<GuestNotificationLimiter.Id>()
        val active = linkedMapOf<GuestNotificationLimiter.Id, GuestNotificationLimiter.Item>()
        val promoted = mutableSetOf<String>()
        val limiter = GuestNotificationLimiter(
            now = { time },
            schedule = { scheduled = it?.let { delay -> time + delay } },
            post = { posts.add(it); active[it.id] = it; true },
            cancel = { cancelled.add(it); active.remove(it) },
            isPromoted = { it in promoted },
        )

        fun advance(ms: Long) {
            val end = time + ms
            while (scheduled != null && scheduled!! <= end) {
                time = scheduled!!
                scheduled = null
                limiter.drain()
            }
            time = end
        }

        fun n(key: String, container: String = "one", app: String = "app", priority: String = "normal") =
            GuestNotification(GuestNotification.scopedKey(container, key), key, appId = app, priority = priority)
    }

    @Test fun bucketIsSharedAndPendingUpdatesCoalesce() {
        val c = Clock()
        repeat(4) { c.limiter.show(c.n("$it", container = if (it % 2 == 0) "one" else "two")) }
        val n = c.n("waiting")
        c.limiter.show(n)
        c.limiter.show(n.copy(title = "newer"))
        c.limiter.show(n.copy(title = "last"))
        assertEquals(4, c.posts.size)
        c.advance(249)
        assertEquals(4, c.posts.size)
        c.advance(1)
        assertEquals("last", (c.posts.last() as GuestNotificationLimiter.Item.Guest).notification.title)
        c.advance(1_000)
        assertEquals(5, c.posts.size)
    }

    @Test fun burstSummaryIsPerAppAndContainerAndExpires() {
        val c = Clock()
        repeat(12) { c.limiter.show(c.n("$it")) }
        c.limiter.show(c.n("other", app = "other"))
        c.limiter.show(c.n("other", container = "two"))
        c.advance(3_000)
        val summary = c.active.values.filterIsInstance<GuestNotificationLimiter.Item.Summary>().single()
        assertEquals(2, summary.count)
        assertEquals("one", summary.app.container)
        assertEquals(13, c.active.size)
        c.limiter.show(c.n("11").copy(title = "updated"))
        c.advance(1_000)
        assertEquals(2, c.active.values.filterIsInstance<GuestNotificationLimiter.Item.Summary>().single().count)
        c.limiter.remove(c.n("10").key)
        c.advance(250)
        assertEquals(1, c.active.values.filterIsInstance<GuestNotificationLimiter.Item.Summary>().single().count)
        c.advance(60_000)
        assertTrue(c.active.values.none { it is GuestNotificationLimiter.Item.Summary })
        c.limiter.show(c.n("11").copy(title = "after expiry"))
        c.advance(250)
        assertTrue(c.active.values.filterIsInstance<GuestNotificationLimiter.Item.Guest>().any { it.notification.title == "after expiry" })
        c.limiter.show(c.n("fresh"))
        c.advance(250)
        assertTrue(c.active.values.filterIsInstance<GuestNotificationLimiter.Item.Guest>().any { it.notification.title == "fresh" })
    }

    @Test fun capEvictsOldestLowOrNormalOnlyAndNeverClosesGuest() {
        val c = Clock()
        repeat(40) {
            c.limiter.show(c.n("$it", app = "app$it", priority = if (it == 0) "urgent" else "normal"))
            c.advance(250)
        }
        c.limiter.show(c.n("new", app = "new"))
        assertEquals(40, c.active.size)
        assertEquals(GuestNotificationLimiter.Id.Guest(c.n("1").key), c.cancelled.single())
        assertTrue(c.active.containsKey(GuestNotificationLimiter.Id.Guest(c.n("0").key)))
        c.limiter.show(c.n("1", app = "app1").copy(title = "returned"))
        c.advance(250)
        assertEquals(40, c.active.size)
        assertEquals("returned", (c.active[GuestNotificationLimiter.Id.Guest(c.n("1").key)] as GuestNotificationLimiter.Item.Guest).notification.title)
    }

    @Test fun allUrgentAtCapRejectsNewInsteadOfEvictingUrgent() {
        val c = Clock()
        repeat(40) { c.limiter.show(c.n("$it", app = "$it", priority = "urgent")); c.advance(250) }
        c.limiter.show(c.n("extra", app = "extra"))
        assertEquals(40, c.active.size)
        assertTrue(c.cancelled.isEmpty())
    }

    @Test fun promotedUpdatesWaitOneSecondWithoutBlockingOtherKeys() {
        val c = Clock()
        val n = c.n("promoted")
        c.limiter.show(n)
        c.promoted.add(n.key)
        c.limiter.show(n.copy(title = "intermediate"))
        c.limiter.show(n.copy(title = "last"))
        c.limiter.show(c.n("other"))
        assertEquals(2, c.posts.size)
        c.advance(999)
        assertEquals(2, c.posts.size)
        c.advance(1)
        assertEquals("last", (c.posts.last() as GuestNotificationLimiter.Item.Guest).notification.title)
    }

    @Test fun cancellationAndContainerRestartRemoveQueuedWork() {
        val c = Clock()
        repeat(4) { c.limiter.show(c.n("$it")) }
        val cancelled = c.n("cancelled")
        val restarted = c.n("restarted", container = "two")
        c.limiter.show(cancelled)
        c.limiter.show(restarted)
        c.limiter.remove(cancelled.key)
        c.limiter.removeContainer("two")
        c.advance(2_000)
        assertEquals(4, c.posts.size)
        assertFalse(c.active.containsKey(GuestNotificationLimiter.Id.Guest(cancelled.key)))
    }

    @Test fun summaryDismissalDoesNotCloseGuestOrResurrectOldSummary() {
        val c = Clock()
        repeat(11) { c.limiter.show(c.n("$it")) }
        c.advance(2_000)
        val summary = c.active.values.filterIsInstance<GuestNotificationLimiter.Item.Summary>().single()
        c.limiter.dismissSummary(summary.app.container, summary.app.identity)
        c.advance(250)
        assertTrue(c.active.values.none { it is GuestNotificationLimiter.Item.Summary })
        assertEquals(1, c.cancelled.size)
        c.limiter.show(c.n("10").copy(title = "updated"))
        assertEquals("updated", (c.active[GuestNotificationLimiter.Id.Guest(c.n("10").key)] as GuestNotificationLimiter.Item.Guest).notification.title)
        c.limiter.show(c.n("11"))
        c.advance(250)
        assertEquals(1, c.active.values.filterIsInstance<GuestNotificationLimiter.Item.Summary>().single().count)
    }

    @Test fun activeUpdatesCoalesceWhileBucketIsEmpty() {
        val c = Clock()
        val n = c.n("one")
        c.limiter.show(n)
        repeat(3) { c.limiter.show(c.n("$it", app = "other$it")) }
        c.limiter.show(n.copy(title = "first"))
        c.limiter.show(n.copy(title = "last"))
        assertEquals(4, c.posts.size)
        c.advance(250)
        assertEquals("last", (c.active[GuestNotificationLimiter.Id.Guest(n.key)] as GuestNotificationLimiter.Item.Guest).notification.title)
    }
}
