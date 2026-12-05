package io.github.keplersj.selkie.ui

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class TerminalSettingsTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val prefs get() = context.getSharedPreferences("selkie", Context.MODE_PRIVATE)

    @Before fun clear() { prefs.edit().clear().commit() }

    @Test fun defaultsAndSelectionsPersist() {
        assertEquals(14, TerminalSettings.size(prefs))
        assertEquals(TerminalSettings.defaultKeys, TerminalSettings.selectedKeys(prefs))
        TerminalSettings.setSize(prefs, 21)
        TerminalSettings.setKeys(prefs, setOf("Esc", "Up", "unknown"))
        assertEquals(21, TerminalSettings.size(prefs))
        assertEquals(setOf("Esc", "Up"), TerminalSettings.selectedKeys(prefs))
        TerminalSettings.setKeys(prefs, emptySet())
        assertTrue(TerminalSettings.selectedKeys(prefs).isEmpty())
    }

    @Test fun pinchChangesTheStoredSettingAndClamps() {
        val client = SelkieTerminalClient(context)
        TerminalSettings.setSize(prefs, 20)
        assertEquals(1f, client.onScale(1.2f), 0f)
        assertEquals(21, TerminalSettings.size(prefs))
        assertEquals(0.95f, client.onScale(0.95f), 0f)
        assertEquals(21, TerminalSettings.size(prefs))
        client.onScale(0.8f)
        assertEquals(20, TerminalSettings.size(prefs))
        TerminalSettings.setSize(prefs, 100)
        client.onScale(1.2f)
        assertEquals(40, TerminalSettings.size(prefs))
        TerminalSettings.setSize(prefs, 0)
        client.onScale(0.8f)
        assertEquals(8, TerminalSettings.size(prefs))
    }

    @Test fun selectedKeysFitAndOverflowOnNarrowScreens() {
        val (primary, more) = TerminalSettings.rows(TerminalSettings.defaultKeys, false)
        assertEquals(listOf("Esc", "Tab", "Ctrl", "Alt", "Up", "Down"), primary)
        assertEquals(listOf("Left", "Right", "Home", "End", "PgUp", "PgDn"), more)
        assertEquals(TerminalSettings.keys to emptyList<String>(), TerminalSettings.rows(TerminalSettings.defaultKeys, true))
        assertEquals(listOf("Ctrl", "Left") to emptyList<String>(), TerminalSettings.rows(setOf("Ctrl", "Left"), false))
        assertEquals(emptyList<String>() to emptyList<String>(), TerminalSettings.rows(emptySet(), false))
    }
}
