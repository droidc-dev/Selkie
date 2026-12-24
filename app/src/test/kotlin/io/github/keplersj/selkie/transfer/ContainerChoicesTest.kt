package io.github.keplersj.selkie.transfer

import io.github.keplersj.selkie.engine.SessionChoice
import io.github.keplersj.selkie.engine.SessionPick
import io.github.keplersj.selkie.engine.ShapeChange
import io.github.keplersj.selkie.ui.Fixtures
import io.github.keplersj.selkie.ui.buildNumberPath
import io.github.keplersj.selkie.ui.keptText
import io.github.keplersj.selkie.ui.needsText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
class ContainerChoicesTest {
    private fun prefs(name: String) = RuntimeEnvironment.getApplication().getSharedPreferences(name, 0)

    @Test fun choices_travel_in_androids_backup_and_fill_an_empty_phone() {
        val old = prefs("old")
        SessionChoice.write(old, "work", SessionPick(formFactor = "phone"), "gnome-mobile")
        SessionChoice.write(old, "work", SessionPick(formFactor = "tablet"), "gnome")
        SessionChoice.write(old, "other", SessionPick(formFactor = "tablet"), "plasma")
        ShapeChange.keep(old, "work")
        val choices = ContainerChoices.read(old, "work")!!
        assertEquals(mapOf("phone" to "gnome-mobile", "tablet" to "gnome"), choices.sessions)

        val entry = ContainerMemo.Entry("work", "ghcr.io/a/b:1", choices)
        val back = ContainerMemo.decode(ContainerMemo.encode(listOf(entry, ContainerMemo.Entry("bare", "ghcr.io/a/b:1"))))
        assertEquals(listOf(entry, ContainerMemo.Entry("bare", "ghcr.io/a/b:1")), back)

        val new = prefs("new")
        ContainerChoices.apply(new, "work", back[0].choices!!)
        assertEquals(choices, ContainerChoices.read(new, "work"))
        // What was chosen on this phone stays.
        ContainerChoices.apply(new, "work", ContainerChoices(byDevice = false))
        assertEquals(choices, ContainerChoices.read(new, "work"))
        assertNull(ContainerChoices.read(new, "other"))
    }

    @Test fun choices_from_outside_are_checked() {
        assertNull(ContainerChoices.decode("""{"sessions":{"phone":"a b; rm"}}"""))
        assertNull(ContainerChoices.decode("""{"sessions":{"../x":"gnome"}}"""))
        assertNull(ContainerChoices.decode("nonsense"))
        // A backup with choices Selkie couldn't have written is still a backup.
        val note = ContainerBackup.parseNote("""{"version":1,"container":"work","image":"ghcr.io/a/b:1","signer":"me\u001b[31m",
            "choices":{"sessions":{"phone":"a/b"}}}""")!!
        assertNull(note.choices)
        assertEquals("me[31m", note.signer)
    }

    @Test fun a_copy_is_counted_and_stops_when_told_to() {
        var seen = 0L
        val out = ByteArrayOutputStream()
        CountingOutput(out) { seen = it }.use { it.write(ByteArray(10)); it.write(1) }
        assertEquals(11L, seen)
        assertEquals(11, out.size())
        CountingInput(ByteArrayInputStream(ByteArray(10))) { seen = it }.use { it.readBytes() }
        assertEquals(10L, seen)
        val stopped = runCatching { CountingOutput(out) { error("stop") }.write(1) }
        assertTrue(stopped.isFailure)
        assertEquals(50, Copying("x", 5, 10).percent)
        assertNull(Copying("x", 5).percent)
    }

    @Test fun texts() {
        assertEquals("1 image, 1 older version kept", keptText(Fixtures.keptVersions))
        assertTrue(needsText(null, false, 0).startsWith("Its size isn't known"))
        assertTrue(needsText(1_073_741_824, true, 2_147_483_648).startsWith("Needs about 1.0 GB. 2.0 GB free"))
        assertEquals("Settings › About phone › tap Build number 7 times", buildNumberPath("Google", tablet = false))
        assertEquals("Settings › About tablet › Software information › tap Build number 7 times", buildNumberPath("samsung", tablet = true))
    }
}
