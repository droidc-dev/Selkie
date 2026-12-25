package io.github.keplersj.selkie.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * A flip phone's cover screen (canvas: Cover). Fixed rules, no settings: the list and terminals work
 * there, a desktop is hidden until asked for, and a root request can be refused but never approved.
 */
object Cover {
    /**
     * Whether a window this size is a cover screen: small in both directions, and the whole display
     * rather than a slice of a bigger one. The smallest phones are narrow but much taller than this.
     */
    fun isCover(widthDp: Int, heightDp: Int, multiWindow: Boolean): Boolean =
        !multiWindow && widthDp in 1..MAX_SHORT_DP + 80 && heightDp in 1..MAX_LONG_DP && minOf(widthDp, heightDp) <= MAX_SHORT_DP

    const val MAX_SHORT_DP = 400
    const val MAX_LONG_DP = 480

    fun title(running: Int): String = if (running == 0) "Selkie" else "Selkie · $running running"

    /** `Desktop hidden · 2 terminals`, `1 terminal`, `Not running`. */
    fun summary(c: ContainerSummary): String = listOfNotNull(
        if (c.desktop) "Desktop hidden" else null,
        when (c.terminals) { 0 -> null; 1 -> "1 terminal"; else -> "${c.terminals} terminals" },
    ).joinToString(" · ").ifEmpty { "Not running" }
}

/** The containers, each with a way into a terminal. Anything more needs the phone open. */
@Composable
fun CoverList(containers: List<ContainerSummary>, onTerminal: (String) -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(Cover.title(containers.count { it.running }), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        if (containers.isEmpty()) MutedText("No containers yet. Open the phone to make one.")
        // The whole card opens the terminal, the one thing that works folded.
        for (c in containers) SelkieCard(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.extraLarge)
            .clickable(onClickLabel = "Open a terminal in ${c.name}") { onTerminal(c.name) }, tone = CardTone.Low) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(c.name, style = MaterialTheme.typography.titleMedium)
                    MutedText(Cover.summary(c))
                }
                OutlinedButton(onClick = { onTerminal(c.name) }) { Text("Terminal") }
            }
        }
        MutedText("Open the phone for desktops, apps and settings.")
    }
}

/** Closing the phone on a desktop or app hides it. It keeps running at the main screen's size. */
@Composable
fun CoverHidden(name: String, onShow: () -> Unit, onBack: () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("$name is hidden", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        MutedText("It keeps running at the main screen's size, just not drawn here. Open the phone to carry on.")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
            TextButton(onClick = onBack) { Text("Back") }
            OutlinedButton(onClick = onShow) { Text("Show it here anyway") }
        }
    }
}

/** The cover screen never approves a root request. It can refuse; otherwise the request waits. */
@Composable
fun CoverRoot(container: String, onDeny: () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("$container wants to run a command as root", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        MutedText("Open and unlock the phone to see it. It can't be allowed from here, and isn't run " +
            "if nobody answers in ${io.github.keplersj.selkie.service.ROOT_WAIT_MS / 60_000} minutes.")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Button(onClick = onDeny) { Text("Don't run") }
        }
    }
}
