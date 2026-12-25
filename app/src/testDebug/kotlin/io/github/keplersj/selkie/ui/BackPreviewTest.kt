package io.github.keplersj.selkie.ui

import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BackPreviewTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private var at by mutableStateOf("about")
    private var drawn = mutableSetOf<String>()
    private var homeBacks = 0

    private fun show() = rule.setContent {
        BackPreview(at) { page, back ->
            drawn += page
            if (page == "about") back.To("auto") { at = "auto" }
            // The page underneath has a Back of its own, which must not answer this gesture.
            else BackHandler { homeBacks++ }
            Text(page)
        }
    }

    private fun event(progress: Float) = BackEventCompat(0f, 0f, progress, BackEventCompat.EDGE_LEFT)

    @Test fun aSwipeShowsWhereBackGoesAndThenGoesThere() {
        show(); rule.waitForIdle()
        assertEquals(setOf("about"), drawn)
        val d = rule.activity.onBackPressedDispatcher
        rule.runOnUiThread { d.dispatchOnBackStarted(event(0f)) }; rule.waitForIdle()
        rule.runOnUiThread { d.dispatchOnBackProgressed(event(0.5f)) }; rule.waitForIdle()
        assertEquals(setOf("about", "auto"), drawn)
        assertEquals("about", at)
        rule.runOnUiThread { d.onBackPressed() }; rule.waitForIdle()
        assertEquals("auto", at)
        assertEquals(0, homeBacks)
        rule.onNodeWithText("auto").assertExists()
        rule.onNodeWithText("about").assertDoesNotExist()
    }

    @Test fun lettingGoStaysOnThePage() {
        show(); rule.waitForIdle()
        val d = rule.activity.onBackPressedDispatcher
        rule.runOnUiThread { d.dispatchOnBackStarted(event(0f)) }; rule.waitForIdle()
        rule.runOnUiThread { d.dispatchOnBackProgressed(event(0.5f)) }; rule.waitForIdle()
        rule.runOnUiThread { d.dispatchOnBackCancelled() }; rule.waitForIdle()
        assertEquals("about", at)
        rule.onNodeWithText("about").assertExists()
        rule.onNodeWithText("auto").assertDoesNotExist()
    }

    @Test fun thePageShrinksWithTheSwipe() {
        assertEquals(1f, backScale(0f), 0f)
        assertEquals(BACK_SCALE, backScale(1f), 0.0001f)
        assertEquals(BACK_SCALE, backScale(3f), 0.0001f)
    }
}
