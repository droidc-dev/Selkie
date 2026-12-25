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

    @Test fun earlier_runs_are_kept_for_a_week() {
        val day = 24L * 60 * 60 * 1000
        val now = 1_798_000_000_000L
        val f = log("desktop.log", "first")
        f.setLastModified(now - 3 * day)
        ContainerLogs.begin(listOf(f), now - 3 * day)
        f.writeText("second"); f.setLastModified(now)
        ContainerLogs.begin(listOf(f), now)
        f.writeText("third")
        // Another container's log beside it isn't one of its runs.
        log("desktop-dev.log", "other")
        assertEquals(listOf("second", "first"), ContainerLogs.earlier(f).map { it.second.readText() })
        val text = ContainerLogs.text(listOf(Source(Tab.Session, "Desktop session", f)), Tab.Session, zone = java.time.ZoneOffset.UTC)
        assertEquals("== Desktop session ==\nthird\n\n== Desktop session, until 23 Dec 04:26 ==\nsecond\n\n" +
            "== Desktop session, until 20 Dec 04:26 ==\nfirst", text)
        ContainerLogs.prune(f, now + 5 * day)
        assertEquals(listOf("second"), ContainerLogs.earlier(f).map { it.second.readText() })
    }

    @Test fun terminal_notes_drop_old_lines() {
        val f = File(tmp.root, "terminals.log")
        val t = java.time.Instant.parse("2026-12-10T10:00:00Z")
        ContainerLogs.note(f, "Session 1 opened", t)
        ContainerLogs.note(f, "Session 1 ended,\nstatus 0", t.plusSeconds(60))
        assertEquals(listOf("2026-12-10T10:00:00Z Session 1 opened", "2026-12-10T10:01:00Z Session 1 ended,status 0"), ContainerLogs.tail(f))
        ContainerLogs.note(f, "Session 2 opened", t.plusSeconds(8 * 24 * 3600))
        assertEquals(listOf("2026-12-18T10:00:00Z Session 2 opened"), ContainerLogs.tail(f))
    }

    @Test fun the_ongoing_notification_names_what_runs() {
        assertEquals("Selkie", runningTitle(emptyList()))
        assertEquals("default is running", runningTitle(listOf("default")))
        assertEquals("default and dev are running", runningTitle(listOf("default", "dev")))
        assertEquals("default and 2 more are running", runningTitle(listOf("default", "dev", "work")))
    }
}
