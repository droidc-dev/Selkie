package io.github.keplersj.selkie.wear

import io.github.keplersj.selkie.engine.GraphicalSession
import io.github.keplersj.selkie.engine.SessionEntry
import io.github.keplersj.selkie.engine.ShellSpec
import io.github.keplersj.selkie.wear.WatchTouchEvent.Cancel
import io.github.keplersj.selkie.wear.WatchTouchEvent.Down
import io.github.keplersj.selkie.wear.WatchTouchEvent.Leave
import io.github.keplersj.selkie.wear.WatchTouchEvent.Move
import io.github.keplersj.selkie.wear.WatchTouchEvent.Up
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WatchDesktopTest {
    private fun touch() = WatchTouch(edge = 40f, slop = 16f, leave = 128f)

    @Test fun `a touch away from the edge goes straight to the shell`() {
        val t = touch()
        assertEquals(listOf(Down(0, 200f, 100f)), t.down(0, 200f, 100f, first = true))
        assertEquals(listOf(Move(0, 260f, 100f)), t.move(0, 260f, 100f))
        assertEquals(listOf(Up(0)), t.up(0, 260f))
    }

    @Test fun `a swipe from the left edge leaves, and the shell hears nothing of it`() {
        val t = touch()
        assertEquals(emptyList<WatchTouchEvent>(), t.down(0, 10f, 190f, first = true))
        assertEquals(emptyList<WatchTouchEvent>(), t.move(0, 20f, 191f))
        assertEquals(emptyList<WatchTouchEvent>(), t.move(0, 90f, 195f))
        assertEquals(listOf(Leave), t.up(0, 150f))
    }

    @Test fun `a swipe from the edge that stops short does nothing`() {
        val t = touch()
        t.down(0, 10f, 190f, first = true)
        t.move(0, 60f, 190f)
        assertEquals(emptyList<WatchTouchEvent>(), t.up(0, 100f))
        // The next touch starts clean.
        assertEquals(listOf(Down(0, 200f, 100f)), t.down(0, 200f, 100f, first = true))
    }

    @Test fun `a tap at the edge reaches the shell where it landed`() {
        val t = touch()
        t.down(0, 12f, 190f, first = true)
        assertEquals(emptyList<WatchTouchEvent>(), t.move(0, 14f, 192f))
        assertEquals(listOf(Down(0, 12f, 190f), Up(0)), t.up(0, 14f))
    }

    @Test fun `a touch at the edge that goes up or down is the shell's, from where it started`() {
        val t = touch()
        t.down(0, 12f, 190f, first = true)
        assertEquals(listOf(Down(0, 12f, 190f), Move(0, 14f, 150f)), t.move(0, 14f, 150f))
        assertEquals(listOf(Move(0, 14f, 100f)), t.move(0, 14f, 100f))
        assertEquals(listOf(Up(0)), t.up(0, 14f))
    }

    @Test fun `a second finger hands an undecided edge touch to the shell`() {
        val t = touch()
        t.down(0, 12f, 190f, first = true)
        assertEquals(listOf(Down(0, 12f, 190f), Down(1, 200f, 100f)), t.down(1, 200f, 100f, first = false))
        assertEquals(listOf(Move(0, 150f, 190f)), t.move(0, 150f, 190f))
        assertEquals(listOf(Up(1)), t.up(1, 200f))
        assertEquals(listOf(Up(0)), t.up(0, 150f))
    }

    @Test fun `a cancelled touch is cancelled for the shell only if it heard of it`() {
        val t = touch()
        t.down(0, 200f, 100f, first = true)
        assertEquals(listOf(Cancel), t.cancel())
        t.down(0, 10f, 100f, first = true)
        assertEquals(emptyList<WatchTouchEvent>(), t.cancel())
    }

    @Test fun `the crown scrolls down when it is turned towards the user`() {
        assertEquals(10f, WatchTouch.crown(-1f), 0f)
        assertEquals(-5f, WatchTouch.crown(0.5f), 0f)
    }

    private fun spec(session: GraphicalSession? = null, sessions: List<SessionEntry> = emptyList()) =
        ShellSpec(rootfs = "/r", session = session, sessions = sessions)

    @Test fun `a terminal-only image has no screen`() {
        assertNull(pickSession(spec()))
        assertNull(pickSession(spec(GraphicalSession(renderer = "wayland", configured = false))))
    }

    @Test fun `the image's session is the watch's screen`() {
        assertEquals("label" to "Asteroid", pickSession(spec(GraphicalSession(id = "label", name = "Asteroid", renderer = "wayland", configured = true))))
        assertEquals(null to "Screen", pickSession(spec(GraphicalSession(renderer = "wayland", configured = true))))
    }

    @Test fun `a session that says it suits a watch comes before the default`() {
        val sessions = listOf(
            SessionEntry("gnome", name = "GNOME", runnable = true, renderer = "wayland", formFactors = listOf("desktop")),
            SessionEntry("face", name = "Watch face", runnable = true, renderer = "wayland", formFactors = listOf("watch")),
        )
        assertEquals("face" to "Watch face",
            pickSession(spec(GraphicalSession(id = "gnome", name = "GNOME", renderer = "wayland", configured = true), sessions)))
    }

    @Test fun `a phone's shell isn't offered on a watch`() {
        val sessions = listOf(SessionEntry("phosh", name = "Phosh", runnable = true, renderer = "wayland", formFactors = listOf("phone")))
        assertNull(pickSession(spec(GraphicalSession(id = "phosh", name = "Phosh", renderer = "wayland", configured = true), sessions)))
    }

    @Test fun `a screencast session isn't offered on a watch`() {
        assertNull(pickSession(spec(GraphicalSession(id = "gnome", name = "GNOME", renderer = "screencast", configured = true))))
    }
}
