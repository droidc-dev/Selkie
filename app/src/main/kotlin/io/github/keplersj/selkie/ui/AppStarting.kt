package io.github.keplersj.selkie.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** What a Linux app waits for before its window shows, in order (canvas: Phone-AppStart). */
enum class AppStartStep(val label: String) {
    Container("Container ready"),
    Services("Session services"),
    Open("Open the app"),
}

/** The screen while an app starts: what is done, what is being done now, and what is left. */
@Composable
fun AppStarting(name: String, container: String?, now: AppStartStep, modifier: Modifier = Modifier) {
    Column(modifier.widthIn(max = 320.dp).semantics { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        ContainerMark(name, size = 72.dp)
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(name, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
            if (container != null) MutedText("Starting $container…", textAlign = TextAlign.Center)
        }
        LinearProgressIndicator(progress = { (now.ordinal + 0.5f) / AppStartStep.entries.size }, Modifier.fillMaxWidth())
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for (s in AppStartStep.entries) Row(horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                when {
                    s < now -> Icon(SelkieIcons.Check, contentDescription = "Done", Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                    s == now -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    else -> androidx.compose.foundation.layout.Spacer(Modifier.size(20.dp))
                }
                Text(s.label, color = if (s > now) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}
