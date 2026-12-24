package io.github.keplersj.selkie.link

import io.github.keplersj.selkie.link.AndroidState.Access
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StateAccessTest {
    private val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("access-test", 0)

    @Test fun an_answer_is_dated_and_an_unasked_one_is_not() {
        assertNull(StateAccess.answeredAt(prefs, Access.Contacts))
        StateAccess.choose(prefs, Access.Contacts, false)
        assertNotNull(StateAccess.answeredAt(prefs, Access.Contacts))
        // A sealed-off container is asked on its own.
        assertNull(StateAccess.answeredAt(prefs, Access.Contacts, "lab"))
    }

    @Test fun this_time_only_ends_and_is_asked_again() {
        StateAccess.choose(prefs, Access.Location, true)
        StateAccess.choose(prefs, Access.Calendar, true)
        StateAccess.thisTime(prefs, Access.Calendar, null)
        StateAccess.choose(prefs, Access.Calendar, true, "lab")
        StateAccess.thisTime(prefs, Access.Calendar, "lab")
        assertTrue(StateAccess.isThisTime(prefs, Access.Calendar, null))
        assertTrue(StateAccess.endThisTime(prefs))
        assertEquals(setOf(Access.Location), StateAccess.chosen(prefs))
        assertEquals(emptySet<Access>(), StateAccess.chosen(prefs, "lab"))
        assertNull(StateAccess.answeredAt(prefs, Access.Calendar))
        assertFalse(StateAccess.endThisTime(prefs))
    }

    @Test fun forgetting_is_per_group_or_container() {
        StateAccess.choose(prefs, Access.Location, true)
        StateAccess.choose(prefs, Access.Location, true, "lab")
        StateAccess.forget(prefs, null)
        assertEquals(emptySet<Access>(), StateAccess.chosen(prefs))
        assertEquals(setOf(Access.Location), StateAccess.chosen(prefs, "lab"))
        assertNull(StateAccess.answeredAt(prefs, Access.Location))
    }
}
