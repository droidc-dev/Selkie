package io.github.keplersj.selkie.ui

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

@Composable
internal fun TerminalSettingsContent(
    size: Int,
    keys: Set<String>,
    onSize: (Int) -> Unit,
    onKeys: (Set<String>) -> Unit,
    onBack: () -> Unit,
) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column(Modifier.widthIn(max = 840.dp).fillMaxWidth().align(Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Terminal", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                TextButton(onClick = onBack) { Text("Done") }
            }
            SectionTitle("Text size", Modifier.padding(top = 8.dp))
            Text("$size sp")
            Slider(value = size.toFloat(), onValueChange = { onSize(it.roundToInt()) },
                modifier = Modifier.semantics { contentDescription = "Terminal text size" },
                valueRange = TerminalSettings.MIN_SIZE.toFloat()..TerminalSettings.MAX_SIZE.toFloat(),
                steps = TerminalSettings.MAX_SIZE - TerminalSettings.MIN_SIZE - 1)
            MutedText("Pinch in the terminal to change the text size too.")
            SectionTitle("Extra keys", Modifier.padding(top = 8.dp))
            MutedText("Choose which keys appear above the keyboard. On narrow screens, more keys are available in a second row.")
            Group {
                TerminalSettings.keys.forEach { key ->
                    GroupItem(key, trailing = {
                        Switch(checked = key in keys, modifier = Modifier.semantics { contentDescription = key }, onCheckedChange = {
                            onKeys(if (it) keys + key else keys - key)
                        })
                    })
                }
            }
        }
    }
}

@Composable
internal fun TerminalSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("selkie", Context.MODE_PRIVATE) }
    var size by remember { mutableIntStateOf(TerminalSettings.size(prefs)) }
    var keys by remember { mutableStateOf(TerminalSettings.selectedKeys(prefs)) }
    TerminalSettingsContent(size, keys,
        onSize = { TerminalSettings.setSize(prefs, it); size = TerminalSettings.size(prefs) },
        onKeys = { TerminalSettings.setKeys(prefs, it); keys = TerminalSettings.selectedKeys(prefs) },
        onBack = onBack)
}
