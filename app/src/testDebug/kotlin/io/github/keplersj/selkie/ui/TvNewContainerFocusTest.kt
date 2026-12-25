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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The TV picker under a D-pad. Debug tests only: the activity Compose tests run in comes from
 * ui-test-manifest, which release builds don't have.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-television-night-xhdpi")
class TvNewContainerFocusTest {
    @get:Rule val compose = createComposeRule()

    private val created = mutableListOf<Triple<String, String, Boolean>>()

    // Every image published, as the online list will have them, which takes a second row.
    private val published = ImageCatalog.tuned.map { v ->
        if (v.name in setOf("Leopard", "Baikal")) v else v.copy(ref = PinnipedOs.droidcRef(v.name.lowercase()), signed = true)
    }

    private fun show(existing: List<String> = emptyList(), variants: List<TunedVariant> = ImageCatalog.tuned) = compose.setContent {
        CompositionLocalProvider(LocalInputModeManager provides remote) {
            SelkieTheme(dark = true, dynamicColor = false) {
                Surface {
                    TvNewContainerScreen(existing, { n, r, i -> created += Triple(n, r, i) }, free = 40L shl 30,
                        arch = Arch.AARCH64, variants = variants)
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
        show(variants = published)
        card("Elephant").assertIsFocused()
        press(Key.DirectionRight)
        // Leopard, between them, can't be installed yet.
        card("Monk").assertIsFocused()
        press(Key.DirectionLeft)
        card("Elephant").assertIsFocused()
        press(Key.DirectionDown)
        card("Weddell").assertIsFocused()
        press(Key.DirectionDown)
        // The other images; which card depends on how the rows line up.
        val second = ImageCatalog.known.map { it.title } + listOf("Pocketblue", "TunaOS")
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
}
