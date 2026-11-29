package io.github.keplersj.selkie.display

import android.graphics.Rect
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import io.github.keplersj.selkie.display.GuestTextInput.State
import io.github.keplersj.selkie.display.GuestTextInput.Update
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GuestTextInputTest {
    private val sent = mutableListOf<Update>()
    private val session = GuestTextInput.Session { sent += it }
    private val connection get() = GuestTextInput.Connection(View(RuntimeEnvironment.getApplication()), session)

    @Test fun purposesBecomeInputTypes() {
        fun type(purpose: Int, hint: Int = 0) = GuestTextInput.inputType(State(purpose = purpose, hint = hint))
        assertEquals(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            type(GuestTextInput.PURPOSE_EMAIL))
        assertEquals(InputType.TYPE_CLASS_PHONE, type(GuestTextInput.PURPOSE_PHONE))
        assertEquals(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD,
            type(GuestTextInput.PURPOSE_PIN))
        assertEquals(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            type(GuestTextInput.PURPOSE_PASSWORD))
        assertEquals("hidden text is a password field",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            type(0, GuestTextInput.HINT_HIDDEN_TEXT))
        val terminal = type(GuestTextInput.PURPOSE_TERMINAL)
        assertTrue((terminal and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) != 0)
    }

    @Test fun hintsBecomeTextFlags() {
        val t = GuestTextInput.inputType(State(text = "", hint = GuestTextInput.HINT_SPELLCHECK or
            GuestTextInput.HINT_AUTO_CAPITALIZATION or GuestTextInput.HINT_MULTILINE))
        assertEquals(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT or
            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE, t)
        val plain = GuestTextInput.inputType(State(text = ""))
        assertEquals("suggestions stay on for a plain field", InputType.TYPE_CLASS_TEXT, plain)
        val sensitive = GuestTextInput.inputType(State(hint = GuestTextInput.HINT_SENSITIVE_DATA))
        assertTrue((sensitive and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) != 0)
    }

    @Test fun aBlindFieldGetsKeysAsTyped() {
        val bridge = State(hint = GuestTextInput.HINT_SPELLCHECK)
        assertTrue(bridge.blind)
        assertEquals(GuestTextInput.KEYS_AS_TYPED, GuestTextInput.inputType(bridge))
        val placed = State(cursorRect = Rect(0, 0, 4, 30))
        assertFalse("a field with a cursor rectangle can show composing", placed.blind)
        assertEquals(InputType.TYPE_CLASS_TEXT, GuestTextInput.inputType(placed))
        assertEquals("a blind password field is still a password field",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            GuestTextInput.inputType(State(purpose = GuestTextInput.PURPOSE_PASSWORD)))
    }

    @Test fun editorInfoCarriesTheSelection() {
        val out = EditorInfo()
        GuestTextInput.editorInfo(State(text = "hello world", cursor = 8, anchor = 6), out)
        assertEquals(6, out.initialSelStart)
        assertEquals(8, out.initialSelEnd)
        assertEquals("hello ", out.getInitialTextBeforeCursor(20, 0).toString())
        assertTrue((out.imeOptions and EditorInfo.IME_FLAG_NO_EXTRACT_UI) != 0)

        val secret = EditorInfo()
        GuestTextInput.editorInfo(State(text = "hunter2", purpose = GuestTextInput.PURPOSE_PASSWORD), secret)
        assertTrue((secret.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0)
        assertNull("a password isn't handed to the keyboard", secret.getInitialTextBeforeCursor(20, 0))
    }

    @Test fun composingCommittingAndDeleting() {
        session.state = State(text = "I like ", cursor = 7, anchor = 7)
        val c = connection
        assertTrue(c.setComposingText("cats", 1))
        assertEquals("I like cats", c.getTextBeforeCursor(100, 0))
        assertArrayEquals(intArrayOf(11, 11, 7, 11), session.selection())
        assertTrue(c.deleteSurroundingText(2, 0))
        assertTrue(c.commitText("cats!", 1))
        assertNull(session.composing)
        assertTrue(c.setComposingText("x", 1))
        assertTrue(c.finishComposingText())
        assertTrue("nothing to finish twice", c.finishComposingText())
        assertEquals(
            listOf(
                Update(preedit = "cats"),
                Update(deleteBefore = 2, preedit = "cats"),
                Update(commit = "cats!"),
                Update(preedit = "x"),
                Update(commit = "x"),
            ),
            sent,
        )
    }

    @Test fun codePointDeletesCountSurrogatePairs() {
        session.state = State(text = "a😀b", cursor = 3, anchor = 3) // a, 😀, b
        connection.deleteSurroundingTextInCodePoints(1, 1)
        assertEquals(listOf(Update(deleteBefore = 2, deleteAfter = 1)), sent)
    }

    @Test fun withoutSurroundingTextTheKeyboardSeesNone() {
        session.state = State()
        val c = connection
        assertNull(c.getTextBeforeCursor(10, 0))
        assertNull(c.getTextAfterCursor(10, 0))
        assertNull(session.selection())
        assertFalse(c.setSelection(0, 1))
        assertEquals(0, c.getCursorCapsMode(InputType.TYPE_TEXT_FLAG_CAP_SENTENCES))
    }

    @Test fun selectionAndCapsFromTheGuestText() {
        session.state = State(text = "Done. next", cursor = 10, anchor = 6)
        val c = connection
        assertEquals("next", c.getSelectedText(0))
        assertEquals("Done. ", c.getTextBeforeCursor(100, 0))
        assertEquals("", c.getTextAfterCursor(100, 0))
        assertTrue(c.getCursorCapsMode(InputType.TYPE_TEXT_FLAG_CAP_SENTENCES) != 0)
    }
}
