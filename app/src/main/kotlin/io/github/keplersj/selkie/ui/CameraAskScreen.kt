package io.github.keplersj.selkie.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.keplersj.selkie.camera.CameraChoice
import kotlinx.coroutines.delay

/** The words of the camera question. Without root mode containers can reach each other, and it says so. */
internal object CameraAskText {
    const val TITLE = "Let Selkie's containers use the camera?"
    fun body(container: String) = "$container asked. Without root mode containers can reach each other, so " +
        "everything in every container will be able to use it."
    fun titleSealed(container: String) = "Let the container \"$container\" use the camera?"
    fun bodySealed(container: String) = "Everything running in $container will be able to use it. It is sealed off in " +
        "root mode, so other containers will not."
    fun whileRunning(container: String) = "While $container is running"
    fun foot(container: String) = "The camera turns off when the program lets go of it, and when $container's desktop " +
        "stops. It works only while Selkie is on screen; Android shows its camera indicator while it is on."
}

/**
 * A program in a container connected to the camera. The answers wake after [ROOT_BUTTONS_WAKE_MS], so a
 * tap meant for the app underneath can't land on one.
 */
@Composable
fun CameraAskScreen(container: String, image: String?, onAnswer: (CameraChoice) -> Unit, awake: Boolean = false,
                    /** Sealed off in root mode: the answer is this container's alone. */
                    sealed: Boolean = false) {
    AskPage(container, SelkieIcons.Camera,
        title = if (sealed) CameraAskText.titleSealed(container) else CameraAskText.TITLE,
        body = if (sealed) CameraAskText.bodySealed(container) else CameraAskText.body(container), awake = awake) { ready ->
        Group {
            DetailItem("Asked by", listOfNotNull(container, image).joinToString(" · "))
            GroupItem("Which program asked",
                supporting = "Selkie can't tell: it only sees that something in $container opened the camera.",
                muted = true)
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Answer(CameraAskText.whileRunning(container), AskShapes.first, ready) { onAnswer(CameraChoice.WhileRunning) }
            Answer("Only this time", AskShapes.middle, ready) { onAnswer(CameraChoice.Once) }
            Answer("Don't allow", AskShapes.last, ready) { onAnswer(CameraChoice.Deny) }
        }
        MutedText(CameraAskText.foot(container))
    }
}

/**
 * A question from a container on a page of its own. [content] gets whether the answers are awake, which
 * they are [ROOT_BUTTONS_WAKE_MS] after the page for [key] shows.
 */
@Composable
internal fun AskPage(key: Any, icon: ImageVector, title: String, body: String, awake: Boolean,
                     content: @Composable ColumnScope.(ready: Boolean) -> Unit) {
    var ready by remember(key) { mutableStateOf(awake) }
    LaunchedEffect(key) { if (!ready) { delay(ROOT_BUTTONS_WAKE_MS); ready = true } }
    HideOverlays()
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(Modifier.widthIn(max = 560.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Mark(size = 40.dp) { Icon(SelkieIcons.Containers, contentDescription = null, Modifier.size(24.dp)) }
                Text("Selkie", style = MaterialTheme.typography.titleLarge)
            }
            Mark(style = MarkStyle.Tertiary, size = 72.dp) {
                Icon(icon, contentDescription = null, Modifier.size(32.dp))
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
                MutedText(body, style = MaterialTheme.typography.bodyLarge)
            }
            content(ready)
        }
    }
}

/** The answers' shapes: one rounded block, split into rows. */
internal object AskShapes {
    val first = RoundedCornerShape(24.dp, 24.dp, 6.dp, 6.dp)
    val middle = RoundedCornerShape(6.dp)
    val last = RoundedCornerShape(6.dp, 6.dp, 24.dp, 24.dp)
    val whole = RoundedCornerShape(24.dp)
}

@Composable
internal fun Answer(text: String, shape: RoundedCornerShape, enabled: Boolean, onClick: () -> Unit) {
    FilledTonalButton(onClick, Modifier.fillMaxWidth().height(56.dp), enabled = enabled, shape = shape) { Text(text) }
}
