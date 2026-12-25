package io.github.keplersj.selkie.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.github.keplersj.selkie.platform.XrEye
import kotlin.math.abs
import kotlin.math.tan

// The canvas's XR Immersive artboard: an OpenXR app in a container asks for the whole view. Selkie asks first,
// every time; keeps its own controls one button away; and says why when the app can't start.

@Composable
private fun XrCard(content: @Composable () -> Unit) {
    Surface(Modifier.widthIn(max = 480.dp), shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(24.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) { content() }
    }
}

/** Asked every time an app wants the view. [onStart] gets whether the room stays visible at the edges. */
@Composable
fun XrAskPanel(app: String, container: String, onNotNow: () -> Unit,
               /** The app has set up controllers. It may still work without, so it is told, not refused. */
               controllers: Boolean = false,
               onStart: (Boolean) -> Unit) {
    var passthrough by rememberSaveable { mutableStateOf(false) }
    XrCard {
        Text("Start $app in $container?", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
        Text("It replaces your panels and fills the view. Selkie can't draw anything inside it.")
        if (controllers) Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
            Icon(SelkieIcons.Warn, contentDescription = null)
            Text("$app is set up for controllers or hands, and Selkie can't pass those on yet. You may only be able to look around.",
                Modifier.weight(1f))
        }
        Text("To leave, press the menu button. Selkie's controls then float in front of it.")
        Row(Modifier.fillMaxWidth().toggleable(passthrough, role = Role.Switch) { passthrough = it },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Show my room at the edges (passthrough)", Modifier.weight(1f))
            Switch(checked = passthrough, onCheckedChange = null)
        }
        MutedText("Selkie asks every time. Where your head is goes to this one container while it runs. " +
            (if (controllers) "The cameras don't reach it." else "Hands, controllers and the cameras don't reach it."))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
            TextButton(onClick = onNotNow) { Text("Not now") }
            Button(onClick = { onStart(passthrough) }) { Text("Start") }
        }
    }
}

/** Selkie's controls, in front of a running app after the menu button. They leave by themselves. */
@Composable
fun XrControlsPanel(app: String, container: String, minutes: Long, onBack: () -> Unit, onStop: () -> Unit, onCarryOn: () -> Unit,
                    passthrough: Boolean = false, onPassthrough: (Boolean) -> Unit = {}) {
    var confirm by rememberSaveable { mutableStateOf(false) }
    // Out of the way again after a few seconds, unless a question is open.
    LaunchedEffect(confirm, passthrough) { if (!confirm) { kotlinx.coroutines.delay(XR_CONTROLS_MS); onCarryOn() } }
    XrCard {
        Text("Selkie · $container", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (confirm) {
            Text("Stop $app?", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
            Text("What it hasn't saved is lost.")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                TextButton(onClick = { confirm = false }) { Text("Keep running") }
                Button(onClick = onStop) { Text("Stop") }
            }
        } else {
            Text("$app · running ${xrMinutes(minutes)}", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
            FilledTonalButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) { Text("Back to panels, keep it running") }
            Row(Modifier.fillMaxWidth().toggleable(passthrough, role = Role.Switch, onValueChange = onPassthrough),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Show my room at the edges", Modifier.weight(1f))
                Switch(checked = passthrough, onCheckedChange = null)
            }
            OutlinedButton(onClick = { confirm = true }, modifier = Modifier.fillMaxWidth()) { Text("Stop…") }
            Button(onClick = onCarryOn, modifier = Modifier.fillMaxWidth()) { Text("Carry on") }
        }
    }
}

/** Why an app wasn't given the view. */
@Composable
fun XrCantStartPanel(app: String, reason: String, log: List<String>, onBack: () -> Unit) {
    var showLog by rememberSaveable { mutableStateOf(false) }
    XrCard {
        Text("$app can't start here", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
        Text(reason)
        MutedText("Selkie checks what an app needs before it takes the view.")
        if (showLog) Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
            Column(Modifier.fillMaxWidth().heightIn(max = 200.dp).horizontalScroll(rememberScrollState()).padding(12.dp)) {
                for (line in log.ifEmpty { listOf("Nothing was logged.") })
                    Text(line, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, softWrap = false)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
            TextButton(onClick = { showLog = !showLog }) { Text(if (showLog) "Hide log" else "Show log") }
            Button(onClick = onBack) { Text("Back to panels") }
        }
    }
}

/** On the main panel while an app is kept running behind the panels. */
@Composable
fun XrRunningRow(app: String, minutes: Long, onReturn: () -> Unit, onStop: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("$app is running, out of view · ${xrMinutes(minutes)}", Modifier.weight(1f))
            TextButton(onClick = onStop) { Text("Stop") }
            FilledTonalButton(onClick = onReturn) { Text("Return to it") }
        }
    }
}

internal const val XR_CONTROLS_MS = 8_000L

internal fun xrMinutes(minutes: Long): String = when {
    minutes < 1 -> "less than a minute"
    minutes < 60 -> "$minutes min"
    else -> "${minutes / 60} h ${minutes % 60} min"
}

/** Compose for XR's default scale: this many dp to a metre. */
private const val DP_PER_METRE = 1151.856f

/**
 * The size of a flat picture that covers what [eye] sees, [distance] metres in front of it.
 * Angles past what a flat picture can cover are held to 80 degrees a side.
 */
internal fun xrViewSize(eye: XrEye, distance: Float = 0.5f): XrPanelSize {
    fun reach(angle: Float) = tan(abs(angle).coerceIn(0.1f, 1.4f))
    // The picture is centred on the eye, so it reaches as far to each side as the wider side sees.
    val width = 2 * maxOf(reach(eye.left), reach(eye.right)) * distance
    val height = 2 * maxOf(reach(eye.up), reach(eye.down)) * distance
    return XrPanelSize((width * DP_PER_METRE).dp, (height * DP_PER_METRE).dp)
}
