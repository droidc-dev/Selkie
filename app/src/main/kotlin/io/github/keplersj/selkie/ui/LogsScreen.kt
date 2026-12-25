package io.github.keplersj.selkie.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.github.keplersj.selkie.service.ContainerLogs
import io.github.keplersj.selkie.service.SessionService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One container's logs, a tab at a time. [text] is the chosen tab's, or null while it is read. */
@Composable
fun LogsContent(
    container: String,
    tab: ContainerLogs.Tab,
    text: String?,
    onTab: (ContainerLogs.Tab) -> Unit,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onBack: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column(Modifier.widthIn(max = 840.dp).fillMaxWidth().align(Alignment.CenterHorizontally).weight(1f),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Log · $container", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                TextButton(onClick = onBack) { Text("Done") }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (t in ContainerLogs.Tab.entries)
                    FilterChip(selected = t == tab, onClick = { onTab(t) }, label = { Text(t.label) })
            }
            Column(Modifier.weight(1f).fillMaxWidth().clip(MaterialTheme.shapes.large).background(cs.surfaceContainer)
                .verticalScroll(rememberScrollState()).padding(16.dp)) {
                when {
                    text == null -> MutedText("Reading…")
                    text.isEmpty() -> MutedText(when (tab) {
                        ContainerLogs.Tab.Session -> "No desktop session has run in $container lately."
                        ContainerLogs.Tab.Terminals -> "No terminal has been open in $container lately."
                        ContainerLogs.Tab.Services -> "Nothing of $container has started lately."
                        ContainerLogs.Tab.Engine -> "Nothing has been installed or updated in $container lately."
                    })
                    else -> SelectionContainer {
                        Text(text, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                    }
                }
            }
            MutedText("Kept on this device for ${ContainerLogs.KEEP_DAYS} days, the last ${ContainerLogs.MAX_LINES} lines of each run. " +
                (if (tab == ContainerLogs.Tab.Terminals) "What you type in a terminal, and what it prints, is never logged. " else "") +
                "Logs can include paths and user names; read them before you share.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onCopy, enabled = !text.isNullOrEmpty()) { Text("Copy") }
                OutlinedButton(onClick = onShare, enabled = !text.isNullOrEmpty()) { Text("Share…") }
            }
        }
    }
}

@Composable
fun LogsScreen(service: SessionService, container: String, onBack: () -> Unit) {
    val ctx = LocalContext.current
    var tab by rememberSaveable { mutableStateOf(ContainerLogs.Tab.Session) }
    val text by produceState<String?>(null, container, tab) {
        value = null
        value = withContext(Dispatchers.IO) { 
            service.logSources(container).let { l -> l.forEach { ContainerLogs.prune(it.file) }; ContainerLogs.text(l, tab) }
        }
    }
    LogsContent(container, tab, text, onTab = { tab = it },
        onCopy = {
            text?.let {
                ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Selkie log", it))
            }
        },
        onShare = {
            text?.let {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, ContainerLogs.shared(container, tab, it))
                runCatching { ctx.startActivity(Intent.createChooser(send, "Share log")) }
            }
        },
        onBack = onBack)
}
