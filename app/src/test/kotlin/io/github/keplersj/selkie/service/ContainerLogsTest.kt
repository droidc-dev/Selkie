package io.github.keplersj.selkie.service

import io.github.keplersj.selkie.service.ContainerLogs.Source
import io.github.keplersj.selkie.service.ContainerLogs.Tab
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ContainerLogsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun log(name: String, vararg lines: String) = File(tmp.root, name).apply { writeText(lines.joinToString("\n")) }

    @Test fun tail_keeps_the_end() {
        val f = log("a.log", *(1..10).map { "line $it" }.toTypedArray())
        assertEquals(listOf("line 8", "line 9", "line 10"), ContainerLogs.tail(f, 3))
        assertEquals(10, ContainerLogs.tail(f).size)
        assertEquals(emptyList<String>(), ContainerLogs.tail(File(tmp.root, "missing.log")))
    }

    @Test fun one_log_in_a_tab_shows_as_it_is() {
        val sources = listOf(Source(Tab.Session, "Desktop session", log("d.log", "a", "b")))
        assertEquals("a\nb", ContainerLogs.text(sources, Tab.Session))
        assertEquals("", ContainerLogs.text(sources, Tab.Engine))
    }

    @Test fun several_logs_go_under_their_titles_and_empty_ones_are_left_out() {
        val sources = listOf(
            Source(Tab.Services, "User services", log("u.log", "14 units started")),
            Source(Tab.Services, "Link to Android", File(tmp.root, "none.log")),
            Source(Tab.Services, "Sound", log("s.log", "exited with 1")),
            Source(Tab.Session, "Desktop session", log("d.log", "x")),
        )
        assertEquals("== User services ==\n14 units started\n\n== Sound ==\nexited with 1", ContainerLogs.text(sources, Tab.Services))
    }

    @Test fun sharing_says_what_the_text_is() {
        assertEquals("Selkie log · default · Session\n\nline", ContainerLogs.shared("default", Tab.Session, "line"))
    }
}
