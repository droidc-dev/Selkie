package io.github.keplersj.selkie.service

import io.github.keplersj.selkie.engine.DroidcError
import io.github.keplersj.selkie.engine.ErrorKind
import io.github.keplersj.selkie.engine.Published
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageNewsTest {
    private val digest = "sha256:" + "ab".repeat(32)
    private val news = ImageNews(Published(digest, 1_200, "2026-11-24T08:00:00Z"), 99)

    @Test fun a_version_is_compared_in_full_or_by_droidcs_short_id() {
        assertFalse(news.differsFrom(digest))
        assertFalse(news.differsFrom("ab".repeat(8)))
        assertTrue(news.differsFrom("cd".repeat(8)))
        // Nothing to compare with is not an update.
        for (none in listOf(null, "", "ab")) assertFalse(news.differsFrom(none))
    }

    @Test fun kept_answers_survive_and_damaged_ones_are_dropped() {
        val m = mapOf("ghcr.io/a/b:c" to news, "quay.io/d/e:f" to news.copy(published = news.published.copy(created = null)))
        assertEquals(m, ImageNews.decode(ImageNews.encode(m)))
        assertEquals(emptyMap<String, ImageNews>(), ImageNews.decode("ghcr.io/a/b:c\tx\ty"))
    }

    @Test fun an_update_forgets_the_answer_it_was_made_on() {
        val m = mapOf("a" to news, "b" to news)
        assertEquals(setOf("b"), ImageNews.without(m, "a").keys)
        assertEquals(m, ImageNews.without(m, null))
    }

    @Test fun the_terminal_screen_starts_on_the_shown_containers_tab() {
        assertEquals(1, io.github.keplersj.selkie.ui.firstTerminalOf("harbor", listOf("monk", "harbor", "harbor")))
        // None of its own: a new one is opened instead of showing another container's.
        assertNull(io.github.keplersj.selkie.ui.firstTerminalOf("harbor", listOf("monk", null)))
    }

    @Test fun a_container_updated_elsewhere_drops_the_answer_it_went_past() {
        val news = mapOf("r/a" to ImageNews(Published("sha256:" + "b".repeat(64), 1, null), 5))
        val old = "a".repeat(12); val newer = "c".repeat(12); val published = "b".repeat(12)
        // Moved past what the registry said then: the answer is stale.
        assertEquals(setOf("r/a"), ImageNews.outdated(listOf(Triple("one", "r/a", old)), listOf(Triple("one", "r/a", newer)), news))
        // Moved to the published version, or not at all: the answer stands.
        assertEquals(emptySet<String>(), ImageNews.outdated(listOf(Triple("one", "r/a", old)), listOf(Triple("one", "r/a", published)), news))
        assertEquals(emptySet<String>(), ImageNews.outdated(listOf(Triple("one", "r/a", old)), listOf(Triple("one", "r/a", old)), news))
        // A new container has no earlier version to have moved from.
        assertEquals(emptySet<String>(), ImageNews.outdated(emptyList(), listOf(Triple("one", "r/a", old)), news))
        // Another container still on the old version keeps the answer.
        assertEquals(emptySet<String>(), ImageNews.outdated(
            listOf(Triple("one", "r/a", old), Triple("two", "r/a", old)),
            listOf(Triple("one", "r/a", newer), Triple("two", "r/a", old)), news))
    }

    @Test fun each_new_version_is_told_once() {
        val here = listOf(Triple("default", "a", "cd".repeat(8)), Triple("dev", "a", "ab".repeat(8)), Triple("lab", "b", "cd".repeat(8)))
        assertEquals(listOf("default"), ImageNews.fresh(here, mapOf("a" to news)))
        assertEquals(emptyList<String>(), ImageNews.fresh(here, mapOf("a" to news), told = setOf(digest)))
        assertEquals(here, ImageNews.decodeInstalled(ImageNews.encodeInstalled(here)))
    }

    @Test fun history_keeps_the_newest_and_no_line_breaks() {
        var l = emptyList<HistoryEntry>()
        for (i in 1..30) l = History.add(l, HistoryEntry(i.toLong(), "a\tb\n$i", "", true))
        assertEquals(History.MAX, l.size)
        assertEquals("a b 30", l.first().title)
        assertEquals(l, History.decode(History.encode(l)))
    }

    @Test fun history_says_what_failed() {
        val f = Operation.Failed(OpKind.SWITCH, "x/y", false, DroidcError(ErrorKind.SIGNATURE, "long technical text"), "", "lab", creating = true)
        assertEquals(HistoryEntry(5, "Couldn't create lab", "the signature check failed", false, "lab"), History.of(f, 5))
        assertNull(History.of(Operation.Cancelled(OpKind.SWITCH), 5))
        assertEquals("Android closed default", History.of(Closed("default", 3, desktop = true), 5).title)
    }

    @Test fun `an answer from before the version was installed is not an update`() {
        val news = ImageNews(io.github.keplersj.selkie.engine.Published("sha256:" + "a".repeat(64), 1), checkedAt = 1_000_000)
        val have = "sha256:" + "b".repeat(64)
        org.junit.Assert.assertTrue(news.differsFrom(have))
        org.junit.Assert.assertTrue(news.differsFrom(have, "1970-01-01T00:10:00Z"))   // installed before the check
        org.junit.Assert.assertFalse(news.differsFrom(have, "1970-01-01T00:20:00Z"))  // installed after it
        org.junit.Assert.assertTrue(news.differsFrom(have, "not a date"))
    }
}
