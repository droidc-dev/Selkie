package io.github.keplersj.selkie.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** `GNOME in default closed by itself at 14:02, without an error.` */
internal fun sessionEndedText(session: String?, container: String, at: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    val time = DateTimeFormatter.ofPattern("HH:mm").format(Instant.ofEpochMilli(at).atZone(zone))
    return "${session ?: "The session"} in $container closed by itself at $time, without an error."
}

/** What a desktop or app that stopped with an error leaves behind, and what it doesn't touch. */
internal fun failedText(f: io.github.keplersj.selkie.service.DesktopState.Failed, app: String?, terminals: Int,
                        zone: ZoneId = ZoneId.systemDefault()): String = listOfNotNull(
    if (f.at > 0) "Stopped at ${DateTimeFormatter.ofPattern("HH:mm").format(Instant.ofEpochMilli(f.at).atZone(zone))}." else null,
    "Anything unsaved in ${app ?: "it"} is lost. The files you saved are safe.",
    when (terminals) {
        0 -> null
        1 -> "The terminal open in ${f.container ?: "the container"} is not affected."
        else -> "The $terminals terminals open in ${f.container ?: "the container"} are not affected."
    }).joinToString(" ")

/**
 * Where a session that closed by itself leaves the person, in place of an empty screen.
 * [terminals] is how many of the container's terminals still run.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SessionEndedCard(
    session: String?,
    container: String,
    at: Long,
    logTail: String,
    terminals: Int,
    canChoose: Boolean,
    onStartAgain: () -> Unit,
    onChoose: () -> Unit,
    onShowLog: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    zone: ZoneId = ZoneId.systemDefault(),
) {
    Card(modifier.padding(24.dp).widthIn(max = 640.dp)) {
        Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("The session ended", style = MaterialTheme.typography.titleLarge)
            Text(sessionEndedText(session, container, at, zone))
            if (logTail.isNotBlank()) Text(logTail, Modifier.fillMaxWidth().heightIn(max = 160.dp),
                style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(when (terminals) {
                0 -> "Nothing of it is still running. Your files are safe."
                1 -> "Its display and sound are closed. Your files are safe, and the terminal open in $container is not affected."
                else -> "Its display and sound are closed. Your files are safe, and the $terminals terminals open in $container are not affected."
            }, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onStartAgain) { Text("Start again") }
                if (canChoose) OutlinedButton(onClick = onChoose) { Text("Choose another session") }
                TextButton(onClick = onShowLog) { Text("Show log") }
                TextButton(onClick = onBack) { Text("Back to $container") }
            }
        }
    }
}
