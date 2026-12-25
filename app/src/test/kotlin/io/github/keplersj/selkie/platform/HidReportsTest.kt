package io.github.keplersj.selkie.platform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HidReportsTest {
    @Test fun a_us_keyboard_types_printable_ascii() {
        assertEquals(0 to 0x04, HidReports.typed('a'))
        assertEquals(HidReports.SHIFT to 0x1d, HidReports.typed('Z'))
        assertEquals(0 to 0x27, HidReports.typed('0'))
        assertEquals(HidReports.SHIFT to 0x27, HidReports.typed(')'))
        assertEquals(0 to 0x38, HidReports.typed('/'))
        assertEquals(HidReports.SHIFT to 0x33, HidReports.typed(':'))
        for (c in ' '..'~') HidReports.typed(c) ?: error("can't type $c")
        // No two characters share a key and its modifiers.
        assertEquals(95, (' '..'~').map { HidReports.typed(it) }.toSet().size)
        assertNull(HidReports.typed('é'))
    }

    @Test fun a_fast_movement_takes_several_reports() {
        val r = HidReports.mouse(HidReports.LEFT, 300, -130)
        assertEquals(3, r.size)
        assertEquals(300, r.sumOf { it[1].toInt() })
        assertEquals(-130, r.sumOf { it[2].toInt() })
        assertEquals(1, HidReports.mouse(0, 0, 0).size)
    }

    @Test fun an_edit_is_deletions_and_text() {
        assertEquals(0 to "c", HidReports.edit("ab", "abc"))
        assertEquals(1 to "", HidReports.edit("ab", "a"))
        assertEquals(3 to "cat", HidReports.edit("dog", "cat"))
    }

    @Test fun the_descriptor_is_balanced() {
        // Walks the short items: every collection is closed, and the report sizes match what is sent.
        val d = HidReports.DESCRIPTOR
        var i = 0; var depth = 0; var size = 0; var count = 0; var id = 0
        val bits = HashMap<Int, Int>()
        while (i < d.size) {
            val head = d[i].toInt() and 0xff
            val n = head and 3
            val v = if (n > 0) d[i + 1].toInt() and 0xff else 0
            when (head and 0xfc) {
                0xa0 -> depth++
                0xc0 -> depth--
                0x84 -> id = v
                0x74 -> size = v
                0x94 -> count = v
                0x80 -> bits.merge(id, size * count, Int::plus)
            }
            i += 1 + n
        }
        assertEquals(0, depth)
        assertEquals(mapOf(HidReports.KEYBOARD to 64, HidReports.MOUSE to 32), bits)
    }
}
