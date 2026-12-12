package io.github.keplersj.selkie.display

import android.app.Activity
import android.graphics.Rect
import android.view.inputmethod.InputMethodManager
import io.github.keplersj.selkie.display.GuestTextInput.State
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** When the guest's text fields bring up and put away the Android keyboard (#151). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CompositorViewTextInputTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val view = CompositorView(activity) { null }.also { activity.setContentView(it) }
    private val imm = activity.getSystemService(InputMethodManager::class.java)
    private val keyboard get() = shadowOf(imm).isSoftInputVisible

    private fun hide() = imm.hideSoftInputFromWindow(view.windowToken, 0)

    @Test fun theKeyboardFollowsTheGuestField() {
        assertFalse(keyboard)
        view.textInputChanged(State(text = "", enables = 1))
        assertTrue("a newly enabled field shows the keyboard", keyboard)

        hide()
        view.textInputChanged(State(text = "a", cursor = 1, anchor = 1, enables = 1))
        assertFalse("typing doesn't bring back a keyboard the user hid", keyboard)

        view.textInputChanged(State(text = "a", cursor = 1, anchor = 1, enables = 2))
        assertTrue("enabling the field again (a tap on it) does", keyboard)

        view.textInputChanged(null)
        assertFalse("the keyboard goes when no guest field wants it", keyboard)
    }

    @Test fun theBridgeFieldWaitsForTheKeyboardButton() {
        view.textInputChanged(State(enables = 1))
        assertFalse(keyboard)
        view.textInputChanged(State(enables = 2))
        assertFalse(keyboard)
        view.textInputChanged(State(cursorRect = Rect(0, 0, 1, 10), enables = 3))
        assertTrue("a field that places its cursor isn't the bridge's", keyboard)
    }
}
