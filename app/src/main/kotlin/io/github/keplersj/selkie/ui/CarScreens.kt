package io.github.keplersj.selkie.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.keplersj.selkie.platform.CarDriving
import io.github.keplersj.selkie.service.DesktopState
import io.github.keplersj.selkie.service.ServiceState

// The canvas's car artboards. Parked, Selkie is its tablet layout with a note on what driving does. Driving,
// nothing is interactive: one screen says what keeps running, and everything comes back when the car parks.
// Google Play doesn't take container managers for cars, so this is for sideloaded and OEM builds.

/** True while the car is moving. Always false off a car and in previews. */
@Composable
fun rememberCarDriving(): Boolean {
    val ctx = LocalContext.current
    val car = !LocalInspectionMode.current && remember(ctx) { CarDriving.isCar(ctx) }
    var driving by remember { mutableStateOf(car) }
    if (car) DisposableEffect(ctx) {
        val watch = CarDriving.watch(ctx) { driving = it }
        onDispose { watch.close() }
    }
    return car && driving
}

/** What the driving screen says keeps running, so the driver knows nothing was closed. */
internal fun carDrivingLine(state: ServiceState): String {
    val running = summaries(state).filter { it.running }.map { it.name }
    val desktop = state.desktop is DesktopState.Running || state.desktop is DesktopState.Starting
    val what = when (running.size) {
        0 -> return "Nothing is running. Selkie comes back when you park."
        1 -> "Selkie is trying to keep ${running[0]} running"
        else -> "Selkie is trying to keep ${running.dropLast(1).joinToString(", ")} and ${running.last()} running"
    }
    val back = when {
        desktop -> "The desktop comes back when you park."
        running.size > 1 -> "Their terminals come back when you park."
        else -> "Its terminals come back when you park."
    }
    return "$what. $back If Android closed it meanwhile, Selkie says so then."
}

/** Root requests are answered only while parked; while driving the screen says one is waiting. */
internal fun carRootLine(state: ServiceState): String? {
    val waiting = state.rootRequests
    return when {
        waiting.isEmpty() -> null
        waiting.size == 1 ->
            "A root request from ${waiting[0].container} waits until you park."
        else -> "${waiting.size} root requests wait until you park."
    }
}

/** Selkie while the car moves: nothing to press, only what keeps running. */
@Composable
fun CarDrivingScreen(state: ServiceState) {
    Box(Modifier.fillMaxSize().padding(48.dp), Alignment.Center) {
        Column(Modifier.widthIn(max = 720.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            androidx.compose.material3.Icon(SelkieIcons.Block, contentDescription = null, Modifier.size(56.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Selkie is hidden while you drive", Modifier.semantics { heading() },
                style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
            Text(carDrivingLine(state), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            carRootLine(state)?.let {
                Text(it, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.tertiary)
            }
        }
    }
}

/** Above the parked car's containers: what changes once the car moves. */
@Composable
fun CarParkedNote(modifier: Modifier = Modifier) {
    SelkieCard(modifier.fillMaxWidth(), tone = CardTone.Low) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            StatusChip("Parked", tone = ChipTone.Ok)
        }
        MutedText("When you start driving, the desktop and terminal are hidden. Selkie tries to keep the containers " +
            "running, and they come back when you park. If Android closed one meanwhile, Selkie says so then. " +
            "Root requests wait until you park, for ${io.github.keplersj.selkie.service.ROOT_WAIT_MS / 60_000} minutes at most.")
    }
}

/** The car's three destinations: Images opens from Settings, and New container picks its own image. */
val CAR_SECTIONS = listOf(Section.Containers, Section.Activity, Section.Settings)

/** The parked car's containers: two columns of large cards, each with what it can open and Stop. */
@Composable
fun CarHome(
    state: ServiceState,
    onDesktop: (String) -> Unit,
    onTerminal: (String) -> Unit,
    onStop: (String) -> Unit,
    onNewContainer: () -> Unit,
    notices: @Composable () -> Unit = {},
) {
    val all = summaries(state)
    var stopping by remember { mutableStateOf<ContainerSummary?>(null) }
    stopping?.let { c -> StopContainerDialog(c, onDismiss = { stopping = null }) { stopping = null; onStop(c.name) } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("Containers", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineLarge)
            CarButton("New container", filled = true, onClick = onNewContainer)
        }
        notices()
        if (all.isEmpty()) MutedText("No containers yet.", style = MaterialTheme.typography.titleMedium)
        for (pair in all.chunked(2)) Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            for (c in pair) SelkieCard(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    ContainerMark(c.name, size = 56.dp)
                    Column(Modifier.weight(1f)) {
                        Text(c.name, style = MaterialTheme.typography.headlineSmall)
                        MutedText(imageTitle(c.imageRef) + " · " + carStatus(c), style = MaterialTheme.typography.titleMedium)
                    }
                }
                // Whether an image has a desktop is only known for the container Selkie last read.
                val desktop = c.desktop || (c.name == state.container && state.graphical?.configured == true && desktopElsewhere(state) == null)
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (desktop) CarButton("Desktop", filled = true, Modifier.weight(1f)) { onDesktop(c.name) }
                    CarButton("Terminal", filled = !desktop, Modifier.weight(1f)) { onTerminal(c.name) }
                    if (c.running) CarButton("Stop…", filled = false, Modifier.weight(1f)) { stopping = c }
                }
            }
            if (pair.size == 1) Box(Modifier.weight(1f))
        }
        CarParkedNote()
    }
}

internal fun carStatus(c: ContainerSummary): String = when {
    c.desktop -> "desktop running"
    c.terminals > 0 -> plural(c.terminals, "terminal")
    else -> "stopped"
}

/** 76 dp high, the size cars ask of anything to press. */
@Composable
private fun CarButton(text: String, filled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val label: @Composable () -> Unit = { Text(text, style = MaterialTheme.typography.titleLarge, maxLines = 1) }
    if (filled) androidx.compose.material3.Button(onClick, modifier.height(76.dp)) { label() }
    else androidx.compose.material3.FilledTonalButton(onClick, modifier.height(76.dp)) { label() }
}
