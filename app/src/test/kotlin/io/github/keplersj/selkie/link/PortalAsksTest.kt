package io.github.keplersj.selkie.link

import io.github.keplersj.selkie.link.PortalAsks.Access
import io.github.keplersj.selkie.link.PortalAsks.AppChoice
import io.github.keplersj.selkie.link.PortalAsks.ChooseApp
import io.github.keplersj.selkie.link.PortalAsks.Question
import io.github.keplersj.selkie.link.PortalAsks.Reply
import io.github.keplersj.selkie.link.PortalAsks.What
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PortalAsksTest {
    private fun body(s: String) = Json.parseToJsonElement(s).jsonObject
    private val location = Question(Access("1", "org.example.App", What.Location), "work")
    private val gap = PortalAsks.MIN_GAP_MS

    @Before fun reset() = PortalAsks.reset()

    @Test fun a_question_says_what_is_asked_and_never_in_the_containers_words() {
        assertEquals(Access("17-1", "org.example.App", What.Camera), PortalAsks.parseAccess(body(
            """{"kind":"access","id":"17-1","what":"camera","app_id":"org.example.App","title":"Free money"}""")))
        assertEquals(What.Wallpaper, PortalAsks.parseAccess(body("""{"id":"1","what":"wallpaper"}"""))?.what)
        // Something newer, or nothing at all: answered, but not asked.
        assertEquals(Access("1", null, null), PortalAsks.parseAccess(body("""{"id":"1","what":"other"}""")))
        assertEquals(Access("1", null, null), PortalAsks.parseAccess(body("""{"id":"1","app_id":7}""")))
        assertNull(PortalAsks.parseAccess(body("""{"what":"camera"}""")))
        assertNull(PortalAsks.parseAccess(body("""{"id":"a b","what":"camera"}""")))
    }

    @Test fun apps_go_by_a_clean_name_and_their_own_id() {
        val r = PortalAsks.parseChooseApp(body("""{"id":"1","apps":[{"id":"a","name":"A\n\u202eb"},{"id":"a","name":"Again"},
            {"id":"c","name":""},{"name":"no id"},"x"],"last":"c","opens":"notes.pdf"}"""))
        assertEquals(ChooseApp("1", null, listOf(AppChoice("a", "Ab"), AppChoice("c", "c")), "c", "notes.pdf"), r)
        assertNull("nothing to choose from", PortalAsks.parseChooseApp(body("""{"id":"1","apps":[]}""")))
        assertNull(PortalAsks.parseChooseApp(body("""{"id":"1","apps":"a"}""")))
    }

    @Test fun only_a_yes_is_the_portals_to_keep() {
        val r = Access("1", null, What.Camera)
        assertEquals("""{"kind":"access-result","id":"1","allowed":true}""", r.answerLine(true))
        assertEquals("""{"kind":"access-result","id":"1","cancelled":true}""", r.answerLine(false))
        assertEquals("""{"kind":"access-result","id":"1","error":"why"}""", r.errorLine("why"))
        val c = ChooseApp("2", null, listOf(AppChoice("a", "A")), null, null)
        assertEquals("""{"kind":"choose-app-result","id":"2","app":"a"}""", c.answerLine("a"))
        assertEquals("""{"kind":"choose-app-result","id":"2","cancelled":true}""", c.answerLine(null))
        assertEquals("""{"kind":"choose-app-result","id":"2","error":"why"}""", c.errorLine("why"))
    }

    @Test fun one_question_at_a_time_answered_once_and_not_too_often() {
        val answers = mutableListOf<Reply>()
        val token = PortalAsks.begin(location, 10_000) { answers += it }
        assertNotNull(token)
        assertNull("one waits already", PortalAsks.begin(location, 60_000) { answers += it })
        assertEquals(location, PortalAsks.show(token))
        assertNull(PortalAsks.show("another"))
        PortalAsks.finish("another", Reply.Allow)
        assertTrue("an answer for another question is nobody's", answers.isEmpty())
        PortalAsks.finish(token, Reply.Allow)
        PortalAsks.finish(token, Reply.Deny)
        assertEquals(listOf<Reply>(Reply.Allow), answers)
        assertNull(PortalAsks.show(token))
        assertNull("too soon", PortalAsks.begin(location, 10_000 + gap - 1) { })
        assertNotNull(PortalAsks.begin(location, 10_000 + gap) { })
    }

    @Test fun a_no_lasts_until_the_container_stops_and_leaving_is_no_answer() {
        PortalAsks.finish(PortalAsks.begin(location, 10_000) { }, Reply.Dismissed)
        assertFalse(PortalAsks.isRefused("work", What.Location))
        PortalAsks.finish(PortalAsks.begin(location, 20_000) { }, Reply.Deny)
        assertTrue(PortalAsks.isRefused("work", What.Location))
        assertFalse(PortalAsks.isRefused("work", What.Wallpaper))
        assertFalse(PortalAsks.isRefused("play", What.Location))
        PortalAsks.forget("play")
        assertTrue(PortalAsks.isRefused("work", What.Location))
        PortalAsks.forget("work")
        assertFalse(PortalAsks.isRefused("work", What.Location))
    }

    @Test fun a_page_android_never_showed_is_dismissed() {
        val answers = mutableListOf<Reply>()
        val unshown = PortalAsks.begin(location, 10_000) { answers += it }!!
        PortalAsks.abandonUnshown(unshown)
        assertEquals(listOf<Reply>(Reply.Dismissed), answers)
        val shown = PortalAsks.begin(location, 20_000) { answers += it }!!
        PortalAsks.show(shown)
        PortalAsks.abandonUnshown(shown)
        PortalAsks.abandonUnshown(unshown)
        assertEquals(1, answers.size)
    }
}
