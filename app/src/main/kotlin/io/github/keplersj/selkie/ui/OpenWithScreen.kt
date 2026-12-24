package io.github.keplersj.selkie.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.keplersj.selkie.engine.AppEntry

/** A Linux app that opens the file, and the container it is in. */
data class OpenWithTarget(val container: String, val app: AppEntry)

/**
 * What Android's "Open with" opens for Selkie. [name] is the file's name, or null when Selkie was
 * handed nothing it can read; [targets] is null while the containers' apps are read.
 */
@Composable
fun OpenWithContent(
    name: String?,
    kind: String,
    targets: List<OpenWithTarget>?,
    busy: Boolean,
    problem: String?,
    onOpen: (OpenWithTarget) -> Unit,
    onOpenSelkie: () -> Unit,
    onDone: () -> Unit,
) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column(Modifier.widthIn(max = 840.dp).fillMaxWidth().align(Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Open with a Linux app", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                TextButton(onClick = onDone) { Text("Cancel") }
            }
            when {
                name == null -> SelkieCard(Modifier.fillMaxWidth(), tone = CardTone.Outlined) {
                    Text("Nothing Selkie can open", style = MaterialTheme.typography.titleMedium)
                    MutedText("Selkie opens a file another Android app hands it.")
                }
                problem != null -> SelkieCard(Modifier.fillMaxWidth(), tone = CardTone.Error) {
                    Text(problem, style = MaterialTheme.typography.titleMedium)
                    Text("Nothing was opened.")
                }
                targets == null || busy -> Row(Modifier.padding(4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
                    Text(if (busy) "Copying $name…" else "Reading your containers' apps…")
                }
                targets.isEmpty() -> SelkieCard(Modifier.fillMaxWidth(), tone = CardTone.Outlined) {
                    Text("No Linux app opens $kind", style = MaterialTheme.typography.titleMedium)
                    MutedText("Selkie lists apps in containers connected to Android: Settings, Android integration. " +
                        "A root-mode container is listed only on a device with root.")
                    FilledTonalButton(onClick = onOpenSelkie, modifier = Modifier.padding(top = 12.dp)) { Text("Open Selkie") }
                }
                else -> {
                    MutedText(name, Modifier.padding(horizontal = 4.dp))
                    for ((container, apps) in targets.groupBy { it.container }) {
                        SectionTitle("In $container", Modifier.padding(top = 8.dp))
                        Group {
                            for (t in apps) GroupItem(t.app.name,
                                supporting = t.app.comment ?: t.app.genericName,
                                leading = { ContainerMark(t.app.name, size = 40.dp) },
                                trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) },
                                onClick = { onOpen(t) })
                        }
                    }
                    MutedText("Selkie copies this one file into the container's Downloads and opens the copy. Everything " +
                        "in that container can read it. The original changes only if you say so: when the app closes " +
                        "and the copy has changed, Selkie asks whether to save it back, where Android allows that.",
                        Modifier.padding(horizontal = 4.dp))
                }
            }
        }
    }
}
