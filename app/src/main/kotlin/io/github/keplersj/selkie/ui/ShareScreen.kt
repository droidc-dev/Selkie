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

/** A container that can take what is shared, and the folder of its home it would go in. */
data class ShareTarget(val container: String, val folder: String)

/**
 * What Android's share sheet opens for Selkie. [what] is `3 photos`, or null when nothing Selkie can
 * take was shared; [targets] is null while Selkie reads which containers are connected.
 */
@Composable
fun ShareContent(
    what: String?,
    targets: List<ShareTarget>?,
    busy: Boolean,
    result: String?,
    onSave: (ShareTarget) -> Unit,
    onOpenSelkie: () -> Unit,
    onDone: () -> Unit,
    /** `3 photos · 11 MB · from Gallery`; [what] alone when null. */
    line: String? = null,
    /** The Linux apps that open all of it. */
    apps: List<OpenWithTarget> = emptyList(),
    /** The container and app id picked by name in Android's share sheet, listed first. */
    suggested: Pair<String, String>? = null,
    onApp: (OpenWithTarget) -> Unit = {},
    onTerminal: (container: String) -> Unit = {},
) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column(Modifier.widthIn(max = 840.dp).fillMaxWidth().align(Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Share to Linux", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                TextButton(onClick = onDone) { Text(if (result != null) "Done" else "Cancel") }
            }
            when {
                what == null -> SelkieCard(Modifier.fillMaxWidth(), tone = CardTone.Outlined) {
                    Text("Nothing Selkie can take", style = MaterialTheme.typography.titleMedium)
                    MutedText("Selkie takes files, photos, text and links.")
                }
                result != null -> SelkieCard(Modifier.fillMaxWidth()) {
                    Text(result, style = MaterialTheme.typography.titleMedium)
                    MutedText("They are copies. Nothing was opened.")
                }
                targets == null || busy -> Row(Modifier.padding(4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
                    Text(if (busy) "Copying $what…" else "Reading your containers…")
                }
                targets.isEmpty() -> {
                    SelkieCard(Modifier.fillMaxWidth(), tone = CardTone.Outlined) {
                        Text("No container can take this yet", style = MaterialTheme.typography.titleMedium)
                        MutedText("Sharing into Linux needs Selkie connected to Android: Settings, Android integration. " +
                            "A root-mode container also needs its home folder set up, which happens the first time it runs.")
                        FilledTonalButton(onClick = onOpenSelkie, modifier = Modifier.padding(top = 12.dp)) { Text("Open Selkie") }
                    }
                }
                else -> {
                    MutedText(line ?: what, Modifier.padding(horizontal = 4.dp))
                    fun picked(t: OpenWithTarget) = suggested == t.container to t.app.id
                    for (t in targets.sortedByDescending { it.container == suggested?.first }) {
                        SectionTitle("In ${t.container}", Modifier.padding(top = 8.dp))
                        Group {
                            for (a in apps.filter { it.container == t.container }.sortedByDescending(::picked)) GroupItem(a.app.name,
                                supporting = "Opens the $what", highlighted = picked(a),
                                leading = { AppIconView(a.app, size = 40.dp) }, onClick = { onApp(a) })
                            GroupItem("Save to ${t.container}'s ${t.folder}",
                                supporting = "Copies them; nothing opens",
                                leading = { Icon(SelkieIcons.Download, contentDescription = null) },
                                onClick = { onSave(t) })
                            GroupItem("Terminal", supporting = "Puts the file paths at the prompt. Runs nothing",
                                leading = { Icon(SelkieIcons.Terminal, contentDescription = null) }, onClick = { onTerminal(t.container) })
                        }
                    }
                    MutedText("The container gets these files only, as copies. Every program in it can read them. An app you share to often appears in Android's share sheet itself.",
                        Modifier.padding(horizontal = 4.dp))
                }
            }
        }
    }
}
