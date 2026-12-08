package io.github.keplersj.selkie.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import io.github.keplersj.selkie.engine.EngineEnv
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The TV picker: what each row holds, and that a D-pad can walk it. */
@OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-television-night-xhdpi")
class TvNewContainerTest {
    @get:Rule val compose = createComposeRule()

    private val created = mutableListOf<Triple<String, String, Boolean>>()

    private fun show(existing: List<String> = emptyList()) = compose.setContent {
        CompositionLocalProvider(LocalInputModeManager provides remote) {
            SelkieTheme(dark = true, dynamicColor = false) {
                Surface {
                    TvNewContainerScreen(existing, { n, r, i -> created += Triple(n, r, i) }, free = 40L shl 30,
                        arch = Arch.AARCH64)
                }
            }
        }
    }

    // A TV is never in touch mode, and cards take focus only outside it. Robolectric starts in it.
    private val remote = object : InputModeManager {
        override val inputMode = InputMode.Keyboard
        override fun requestInputMode(inputMode: InputMode) = inputMode == InputMode.Keyboard
    }

    private fun card(text: String) = compose.onNode(hasText(text) and hasClickAction())

    private fun press(key: Key) {
        compose.onRoot().performKeyInput { pressKey(key) }
        compose.waitForIdle()
    }

    @Test fun focusStartsOnTheFirstInstallableImageAndFollowsTheDpad() {
        show()
        card("Monk").assertIsFocused()
        press(Key.DirectionRight)
        card("Harbor").assertIsFocused()
        press(Key.DirectionLeft)
        card("Monk").assertIsFocused()
        press(Key.DirectionDown)
        // The second row; which card depends on how the rows line up.
        val second = listOf(ImageCatalog.known[0].title, ImageCatalog.known[1].title)
        assertTrue(second.any { title ->
            runCatching { card(title).assertIsFocused() }.isSuccess
        })
        press(Key.DirectionUp)
        press(Key.DirectionDown)
    }

    @Test fun choosingAnImageAsksOnceThenCreatesTheDefaultContainer() {
        show()
        card("Monk").performClick()
        assertTrue(created.isEmpty())
        card("Create").assertIsFocused()
        card("Create").performClick()
        assertEquals(listOf(Triple("default", PinnipedOs.droidcRef("monk"), false)), created)
    }

    @Test fun anUnsignedImageIsAskedAboutFirst() {
        show(listOf("default"))
        card(ImageCatalog.known.first { !it.signed }.title).performClick()
        compose.onNodeWithText("Use without checking").performClick()
        assertEquals("centos-stream-10", created.single().first)
        assertTrue(created.single().third)
    }

    // Not through the dialog: a Material text field in a dialog never goes idle under Robolectric.
    @Test fun theKeyboardsDoneContinuesWithATypedAddress() {
        val focused = FocusRequester()
        var chosen: String? = null
        compose.setContent {
            CompositionLocalProvider(LocalInputModeManager provides remote) {
                SelkieTheme(dark = true, dynamicColor = false) {
                    Column { TvAddressEntry(focused) { chosen = it } }
                }
            }
        }
        compose.runOnIdle { focused.requestFocus() }
        val field = compose.onNode(hasSetTextAction())
        field.performTextInput("registry.example/os/tv:latest")
        field.performImeAction()
        assertEquals("registry.example/os/tv:latest", chosen)
    }

    @Test fun theRowsHoldWhatATvCanUse() {
        val (tuned, other) = tvTunedRows()
        assertEquals(listOf("Elephant", "Monk", "Harbor", "Hooded"), tuned.map { it.name })
        assertEquals("Ringed, Baikal and Weddell are for other devices", tvMoreLine(other.map { it.name }))
        assertEquals(setOf("Pocketblue", "TunaOS"),
            tvFamilies(ImageCatalog.featuredFor(DeviceClass.Tv, Arch.AARCH64)).keys)
    }

    @Test fun onlyAMissingInputIsNamed() {
        assertEquals("Needs a keyboard", tvImageNeed(terminalOnly = true, TvInputs()))
        assertEquals("Needs a pointer", tvImageNeed(terminalOnly = false, TvInputs(keyboard = true)))
        assertEquals(null, tvImageNeed(terminalOnly = false, TvInputs(pointer = true)))
        assertTrue(ImageCatalog.tuned.first { it.name == "Monk" }.terminalOnly)
    }

    @Test fun containerNamesAreValidAndFree() {
        assertEquals("default", tvContainerName("Monk", emptyList()))
        assertEquals("monk", tvContainerName("Monk", listOf("default")))
        assertEquals("monk-2", tvContainerName("Monk", listOf("default", "monk")))
        assertEquals("linux", tvContainerName("---", listOf("default")))
        val long = "a-very-long-image-name-indeed:latest"
        val first = tvContainerName(long, listOf("default"))
        for (name in listOf(first, tvContainerName(long, listOf("default", first)))) {
            assertTrue(name, EngineEnv.isValidContainerName(name))
        }
    }

    @Test fun runningTimeReadsInMinutesThenHours() {
        assertEquals("running", tvRunningFor(null, 10_000_000))
        assertEquals("running", tvRunningFor(0, 59_000))
        assertEquals("running for 42 min", tvRunningFor(0, 42 * 60_000))
        assertEquals("running for 2 h 5 min", tvRunningFor(0, 125 * 60_000))
    }
}
