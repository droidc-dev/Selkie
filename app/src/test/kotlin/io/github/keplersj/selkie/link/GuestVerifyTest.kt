package io.github.keplersj.selkie.link

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class GuestVerifyTest {
    private fun body(s: String) = Json.parseToJsonElement(s).jsonObject

    @Before fun reset() = GuestVerify.reset()

    @Test fun only_a_plain_id_is_a_request() {
        assertEquals("v12", GuestVerify.parse(body("""{"kind":"verify-user","id":"v12"}""")))
        assertNull(GuestVerify.parse(body("""{"kind":"verify-user"}""")))
        assertNull(GuestVerify.parse(body("""{"id":""}""")))
        assertNull(GuestVerify.parse(body("""{"id":"a b"}""")))
        assertNull(GuestVerify.parse(body("""{"id":7}""")))
        assertNull(GuestVerify.parse(body("""{"id":"${"x".repeat(65)}"}""")))
    }

    @Test fun the_answer_names_its_request() {
        assertEquals("""{"kind":"user-verified","id":"v1","ok":true}""", GuestVerify.answerLine("v1", true))
        assertEquals("A Linux program in work is asking", GuestVerify.subtitle("work"))
    }

    @Test fun one_question_at_a_time_answered_once_and_not_too_often() {
        val answers = mutableListOf<Pair<String, Boolean>>()
        assertTrue(GuestVerify.begin("v1", 10_000) { answers += "v1" to it })
        assertFalse("one waits already", GuestVerify.begin("v2", 60_000) { answers += "v2" to it })
        GuestVerify.finish("v2", true)
        assertTrue("an answer for another question is nobody's", answers.isEmpty())
        GuestVerify.finish("v1", true)
        GuestVerify.finish("v1", false)
        assertEquals(listOf("v1" to true), answers)
        assertFalse("too soon", GuestVerify.begin("v3", 10_000 + GuestVerify.MIN_GAP_MS - 1) { })
        assertTrue(GuestVerify.begin("v3", 10_000 + GuestVerify.MIN_GAP_MS) { answers += "v3" to it })
        GuestVerify.finish("v3", false)
        assertEquals(listOf("v1" to true, "v3" to false), answers)
    }
}
