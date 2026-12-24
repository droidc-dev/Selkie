package io.github.keplersj.selkie.transfer

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SettingsMemoTest {
    private fun prefs(name: String) = RuntimeEnvironment.getApplication().getSharedPreferences(name, Context.MODE_PRIVATE)

    @Test fun onlyTheNamedSettingsTravel() {
        val old = prefs("old"); val memo = prefs("memo"); val new = prefs("new")
        old.edit().putInt("terminal_text_size", 20).putBoolean("desktop.pause", true).putBoolean("root.confirm", true)
            .putStringSet("state.access", setOf("location")).commit()
        SettingsMemo.save(old, memo)
        assertEquals(setOf("settings.terminal_text_size", "settings.desktop.pause"), memo.all.keys)

        new.edit().putBoolean("desktop.pause", false).commit()
        SettingsMemo.restore(memo, new)
        assertEquals(20, new.getInt("terminal_text_size", 0))
        // The person had already chosen here.
        assertFalse(new.getBoolean("desktop.pause", true))
        assertFalse(new.contains("root.confirm"))
    }

    @Test fun aSettingPutBackToItsDefaultStaysThere() {
        val p = prefs("p"); val memo = prefs("m")
        memo.edit().putInt("settings.terminal_text_size", 20).commit()
        SettingsMemo.restore(memo, p)
        p.edit().remove("terminal_text_size").commit()
        SettingsMemo.restore(memo, p)
        assertFalse(p.contains("terminal_text_size"))
    }

    @Test fun aValueOfTheWrongKindIsLeftOut() {
        val p = prefs("q"); val memo = prefs("n")
        memo.edit().putString("settings.terminal_text_size", "20").commit()
        SettingsMemo.restore(memo, p)
        assertFalse(p.contains("terminal_text_size"))
    }
}
