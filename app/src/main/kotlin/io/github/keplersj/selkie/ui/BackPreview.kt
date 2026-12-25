package io.github.keplersj.selkie.ui

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.animate
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.launch

/** How small a page gets while it is swiped away; what is underneath shows around it. */
internal const val BACK_SCALE = 0.9f

/** The page's size for a back gesture that is [progress] (0 to 1) of the way. */
internal fun backScale(progress: Float): Float = 1f - (1f - BACK_SCALE) * progress.coerceIn(0f, 1f)

/** Lets a page say where Back goes, so the swipe can show it. Made by [BackPreview]. */
class PageBack internal constructor(private val gesture: BackGesture?) {
    /** Back opens page [to] through [go]. In the page drawn underneath this does nothing. */
    @Composable
    fun To(to: String, go: () -> Unit) {
        val g = gesture ?: return
        val scope = rememberCoroutineScope()
        PredictiveBackHandler { events ->
            try {
                events.collect { g.under = to; g.progress = it.progress }
                g.clear()
                go()
            } catch (e: CancellationException) {
                scope.launch {
                    try { animate(g.progress, 0f) { v, _ -> g.progress = v } } finally { g.clear() }
                }
                throw e
            }
        }
    }
}

internal class BackGesture {
    var under by mutableStateOf<String?>(null)
    var progress by mutableFloatStateOf(0f)
    fun clear() { under = null; progress = 0f }
}

/** Draws [page] for [at] and, during a back gesture, the page Back leads to underneath it. */
@Composable
fun BackPreview(at: String, page: @Composable (at: String, back: PageBack) -> Unit) {
    val gesture = remember { BackGesture() }
    val under = gesture.under
    Box(Modifier.fillMaxSize()) {
        if (under != null && under != at) key("under") {
            NoBack { Box(Modifier.fillMaxSize().clearAndSetSemantics {}) { page(under, remember { PageBack(null) }) } }
        }
        val moving = under != null
        Box(Modifier.fillMaxSize().then(if (!moving) Modifier else Modifier
            .graphicsLayer {
                val s = backScale(gesture.progress)
                scaleX = s; scaleY = s
                shape = RoundedCornerShape(28.dp); clip = true
            }
            .background(MaterialTheme.colorScheme.background))) {
            page(at, remember { PageBack(gesture) })
        }
    }
}

/** Keeps the page underneath from answering the gesture that is showing it. */
@Composable
private fun NoBack(content: @Composable () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val old = remember(lifecycle) { object : OnBackPressedDispatcherOwner {
        override val lifecycle: Lifecycle = lifecycle
        override val onBackPressedDispatcher = OnBackPressedDispatcher()
    } }
    val new = remember { object : NavigationEventDispatcherOwner {
        override val navigationEventDispatcher = NavigationEventDispatcher()
    } }
    CompositionLocalProvider(LocalOnBackPressedDispatcherOwner provides old,
        LocalNavigationEventDispatcherOwner provides new, content = content)
}

/** A page that scrolls under the status bar and the gesture bar, and ends with room for them. */
@Composable
internal fun Modifier.pageScroll(): Modifier = imePadding().verticalScroll(rememberScrollState())
    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Bottom))

/** Pages with a bar that stays at the top: [pageScroll] takes them under the gesture bar only. */
internal val BOTTOM_EDGE_PAGES = setOf("new", "change")

/** Keeps the clock readable over whatever scrolls under it. */
@Composable
internal fun StatusBarShade() = Box(Modifier.fillMaxWidth().windowInsetsTopHeight(WindowInsets.safeDrawing)
    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f)))

/** The pages that use [pageScroll], so the window leaves the top and bottom to them. */
internal val EDGE_PAGES = setOf("about", "session", "session-own", "shape", "terminal-settings", "storage",
    "integrations", "permissions", "image", "access", "publishers", "transfer", "export", "special", "space", "android-state")
