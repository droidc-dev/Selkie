package io.github.keplersj.selkie.display

import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.text.InputType
import android.text.TextUtils
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo

/**
 * The Android keyboard as a guest app's input method (#151): while a guest text field has
 * `zwp_text_input_v3` enabled, the keyboard composes into it (preedit), commits text and deletes
 * around the cursor, with autocorrect, suggestions, voice typing and every script. Offsets are in
 * UTF-16 code units; the compositor converts them to the protocol's bytes.
 */
object GuestTextInput {
    /** `zwp_text_input_v3.content_hint` bits. */
    const val HINT_SPELLCHECK = 0x2
    const val HINT_AUTO_CAPITALIZATION = 0x4
    const val HINT_UPPERCASE = 0x10
    const val HINT_TITLECASE = 0x20
    const val HINT_HIDDEN_TEXT = 0x40
    const val HINT_SENSITIVE_DATA = 0x80
    const val HINT_MULTILINE = 0x200

    /** `zwp_text_input_v3.content_purpose` values. */
    const val PURPOSE_DIGITS = 2
    const val PURPOSE_NUMBER = 3
    const val PURPOSE_PHONE = 4
    const val PURPOSE_URL = 5
    const val PURPOSE_EMAIL = 6
    const val PURPOSE_NAME = 7
    const val PURPOSE_PASSWORD = 8
    const val PURPOSE_PIN = 9
    const val PURPOSE_DATE = 10
    const val PURPOSE_TIME = 11
    const val PURPOSE_DATETIME = 12
    const val PURPOSE_TERMINAL = 13

    /**
     * The focused guest field: its text around the cursor (null: not sent), content type and cursor.
     * [enables] counts the guest's requests to enable it; each new one asks for the keyboard.
     */
    data class State(
        val text: String? = null,
        val cursor: Int = 0,
        val anchor: Int = 0,
        val hint: Int = 0,
        val purpose: Int = 0,
        val cursorRect: Rect? = null,
        val enables: Int = 0,
    ) {
        val selStart get() = minOf(cursor, anchor).coerceIn(0, text?.length ?: 0)
        val selEnd get() = maxOf(cursor, anchor).coerceIn(0, text?.length ?: 0)

        /**
         * The field says neither what it holds nor where its cursor is, as from `droidc bridge`, which
         * can't see which GNOME field has focus. It can't show composing text, so the keyboard types
         * keys as they're pressed, and it opens only from the keyboard button, not by itself.
         */
        val blind get() = text == null && cursorRect == null
    }

    /** One update for the guest field (see `TextInputUpdate` in the compositor). */
    data class Update(
        val deleteBefore: Int = 0,
        val deleteAfter: Int = 0,
        val commit: String? = null,
        val preedit: String? = null,
    )

    /** Each key as it's pressed: no suggestions or autocorrect, nothing held back to compose. */
    const val KEYS_AS_TYPED = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
        InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD

    /** The Android input type for a guest field. */
    fun inputType(s: State): Int {
        val password = s.purpose == PURPOSE_PASSWORD || (s.hint and HINT_HIDDEN_TEXT) != 0
        val base = when (s.purpose) {
            PURPOSE_DIGITS -> return InputType.TYPE_CLASS_NUMBER
            PURPOSE_PIN -> return InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            PURPOSE_NUMBER -> return InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or
                InputType.TYPE_NUMBER_FLAG_SIGNED
            PURPOSE_PHONE -> return InputType.TYPE_CLASS_PHONE
            PURPOSE_DATE -> return InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_DATE
            PURPOSE_TIME -> return InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_TIME
            PURPOSE_DATETIME -> return InputType.TYPE_CLASS_DATETIME
            // Terminals want keys as typed: no suggestions, no autocorrect (as before #151).
            PURPOSE_TERMINAL -> return KEYS_AS_TYPED
            PURPOSE_URL -> InputType.TYPE_TEXT_VARIATION_URI
            PURPOSE_EMAIL -> InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            PURPOSE_NAME -> InputType.TYPE_TEXT_VARIATION_PERSON_NAME
            else -> if (password) InputType.TYPE_TEXT_VARIATION_PASSWORD else if (s.blind) return KEYS_AS_TYPED else 0
        }
        var t = InputType.TYPE_CLASS_TEXT or base
        if (password) return InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        if ((s.hint and HINT_SENSITIVE_DATA) != 0) t = t or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        if ((s.hint and HINT_SPELLCHECK) != 0) t = t or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
        if ((s.hint and HINT_UPPERCASE) != 0) t = t or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
        else if ((s.hint and HINT_TITLECASE) != 0) t = t or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        else if ((s.hint and HINT_AUTO_CAPITALIZATION) != 0) t = t or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        if ((s.hint and HINT_MULTILINE) != 0) t = t or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        return t
    }

    /** Fills [out] for a guest field. */
    fun editorInfo(s: State, out: EditorInfo) {
        out.inputType = inputType(s)
        var ime = EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        val secret = s.purpose == PURPOSE_PASSWORD || s.purpose == PURPOSE_PIN ||
            (s.hint and (HINT_HIDDEN_TEXT or HINT_SENSITIVE_DATA)) != 0
        if (secret) ime = ime or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        if ((s.hint and HINT_MULTILINE) != 0) ime = ime or EditorInfo.IME_FLAG_NO_ENTER_ACTION
        out.imeOptions = ime
        val text = s.text
        if (text != null) {
            out.initialSelStart = s.selStart
            out.initialSelEnd = s.selEnd
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !secret) out.setInitialSurroundingText(text)
        } else {
            out.initialSelStart = -1
            out.initialSelEnd = -1
        }
    }

    /**
     * What the keyboard sees of the guest field: the guest's text with the composing text at the
     * cursor (guests leave preedit out of the surrounding text they report). [send] carries each
     * edit to the guest.
     */
    class Session(private val send: (Update) -> Unit) {
        var state: State? = null
        var composing: String? = null
            private set

        private val before get() = state?.let { s -> s.text?.substring(0, s.selStart) }
        private val after get() = state?.let { s -> s.text?.substring(s.selEnd) }

        /** Selection start and end in the keyboard's view of the text, and the composing region. */
        fun selection(): IntArray? {
            val s = state ?: return null
            if (s.text == null) return null
            val c = composing?.length ?: 0
            val start = s.selStart
            return if (c > 0) intArrayOf(start + c, start + c, start, start + c)
            else intArrayOf(s.selStart, s.selEnd, -1, -1)
        }

        fun textBeforeCursor(n: Int): String? = before?.let { (it + (composing ?: "")).takeLast(n) }
        fun textAfterCursor(n: Int): String? = after?.take(n)
        fun selectedText(): String? = state?.let { s -> s.text?.substring(s.selStart, s.selEnd) }

        fun setComposing(text: CharSequence) {
            composing = text.toString()
            send(Update(preedit = composing))
        }

        fun commit(text: CharSequence) {
            composing = null
            send(Update(commit = text.toString()))
        }

        fun finishComposing() {
            val c = composing ?: return
            composing = null
            send(Update(commit = c))
        }

        fun delete(before: Int, after: Int) {
            if (before <= 0 && after <= 0) return
            send(Update(deleteBefore = before, deleteAfter = after, preedit = composing))
        }

        /** [before] and [after] code points as UTF-16 units, using the guest's text when it has some. */
        fun deleteCodePoints(before: Int, after: Int) {
            val b = this.before?.let { units(it, before, fromEnd = true) } ?: before
            val a = this.after?.let { units(it, after, fromEnd = false) } ?: after
            delete(b, a)
        }

        /**
         * The guest enabled the field again (a tap on it): a new editing session with [s]. The
         * composing text is committed first, as an Android text field does when its cursor moves;
         * the guest keeps showing it until told otherwise, and the keyboard forgets it on restart.
         */
        fun restart(s: State) {
            finishComposing()
            state = s
        }

        /** Ends the session (the guest field went away). */
        fun reset() {
            state = null
            composing = null
        }

        private fun units(s: String, codePoints: Int, fromEnd: Boolean): Int {
            var i = if (fromEnd) s.length else 0
            repeat(codePoints) {
                if (fromEnd) { if (i > 0) i = s.offsetByCodePoints(i, -1) }
                else { if (i < s.length) i = s.offsetByCodePoints(i, 1) }
            }
            return if (fromEnd) s.length - i else i
        }
    }

    /**
     * The keyboard's connection to the guest field. Key events (Enter, Backspace with nothing before
     * the cursor) and editor actions, which [BaseInputConnection] sends as Enter, go to the view, which
     * sends them as key presses.
     */
    open class Connection(view: View, private val session: Session) : BaseInputConnection(view, false) {
        override fun setComposingText(text: CharSequence, newCursorPosition: Int): Boolean {
            session.setComposing(text)
            return true
        }

        override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
            // Some keyboards commit a line break for Enter: send the key, so a single-line field
            // activates (as it does for Gboard's key event) and a terminal gets Return.
            if (text.toString() == "\n") {
                session.finishComposing()
                enter(KeyEvent.ACTION_DOWN)
                enter(KeyEvent.ACTION_UP)
                return true
            }
            session.commit(text)
            return true
        }

        /** An Enter key event as a soft keyboard sends it (one that doesn't leave touch mode). */
        private fun enter(action: Int) {
            val now = SystemClock.uptimeMillis()
            sendKeyEvent(KeyEvent(now, now, action, KeyEvent.KEYCODE_ENTER, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0,
                KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE))
        }

        override fun finishComposingText(): Boolean {
            session.finishComposing()
            return true
        }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
            session.delete(beforeLength, afterLength)
            return true
        }

        override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean {
            session.deleteCodePoints(beforeLength, afterLength)
            return true
        }

        override fun getTextBeforeCursor(length: Int, flags: Int): CharSequence? = session.textBeforeCursor(length)
        override fun getTextAfterCursor(length: Int, flags: Int): CharSequence? = session.textAfterCursor(length)
        override fun getSelectedText(flags: Int): CharSequence? = session.selectedText()?.takeIf { it.isNotEmpty() }

        override fun getCursorCapsMode(reqModes: Int): Int {
            val before = session.textBeforeCursor(Int.MAX_VALUE) ?: return 0
            return TextUtils.getCapsMode(before, before.length, reqModes)
        }

        // The guest owns the cursor and the text: Selkie can't move or re-compose them.
        override fun setSelection(start: Int, end: Int) = false
        override fun setComposingRegion(start: Int, end: Int) = false
    }
}
