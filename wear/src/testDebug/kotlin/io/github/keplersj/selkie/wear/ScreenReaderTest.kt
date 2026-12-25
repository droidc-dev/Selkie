package io.github.keplersj.selkie.wear

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import sergio.sastre.composable.preview.scanner.android.AndroidComposablePreviewScanner

/** Every control on every previewed screen has something for the watch's TalkBack to say, and room for a finger. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1000dp-h2400dp-mdpi")
class ScreenReaderTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun says(n: SemanticsNode): String = buildList {
        n.config.getOrNull(SemanticsProperties.ContentDescription)?.let(::addAll)
        n.config.getOrNull(SemanticsProperties.Text)?.forEach { add(it.text) }
        n.config.getOrNull(SemanticsProperties.EditableText)?.let { add(it.text) }
    }.joinToString(" ").trim()

    @Test fun everyControlHasANameAndRoom() {
        val previews = AndroidComposablePreviewScanner().scanPackageTrees("io.github.keplersj.selkie.wear").getPreviews()
            .distinctBy { it.methodName }
        assertTrue("found ${previews.size} previews", previews.size > 5)
        var shown by mutableStateOf(previews.first())
        rule.mainClock.autoAdvance = false
        rule.setContent { CompositionLocalProvider(LocalInspectionMode provides true) { key(shown.methodName) { shown() } } }
        val problems = mutableListOf<String>()
        var checked = 0
        val control = SemanticsMatcher("is a control") {
            SemanticsActions.OnClick in it.config || SemanticsActions.SetProgress in it.config || SemanticsActions.SetText in it.config
        }
        for (p in previews) {
            rule.runOnUiThread { shown = p; Snapshot.sendApplyNotifications() }
            repeat(3) { rule.mainClock.advanceTimeBy(500) }
            for (n in rule.onAllNodes(control).fetchSemanticsNodes(atLeastOneRootRequired = false)) {
                checked++
                val name = says(n)
                if (name.none(Char::isLetterOrDigit)) problems += "${p.methodName}: a control at ${n.boundsInRoot} has no name"
                // Scrolled out of view, or cut off at its edge: its size there says nothing.
                val seen = n.boundsInRoot
                if (seen.width < n.size.width - 1 || seen.height < n.size.height - 1) continue
                val size = n.touchBoundsInRoot
                // A slider is as tall as Material makes it, 44 dp, and moves by dragging.
                if (SemanticsActions.SetProgress in n.config) continue
                if (size.width < 47.5f || size.height < 47.5f) problems += "${p.methodName}: \"$name\" is ${size.width} by ${size.height} dp"
            }
        }
        assertTrue("only $checked controls on ${previews.size} previews", checked > 25)
        assertEquals("", problems.distinct().joinToString("\n"))
    }
}
