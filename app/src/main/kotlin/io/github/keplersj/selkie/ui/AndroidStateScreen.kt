package io.github.keplersj.selkie.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import io.github.keplersj.selkie.link.AndroidState
import io.github.keplersj.selkie.service.SessionService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** What a refused file shows in place of a value, by its directory. */
internal fun refusedReason(dir: String): String = when (dir) {
    "wifi" -> "Wi-Fi network names is off"
    "telephony" -> "Phone status is off"
    "sensors" -> "Steps and heart rate is off"
    "location" -> "Location is off"
    else -> "Not allowed"
}

/**
 * The simplest bridge: Android's state as one small text file per value under the container's
 * `/run/android`. [values] is what the files hold now ([AndroidState]); [shared] is whether this
 * container is shown them, or null while that is read.
 */
@Composable
fun AndroidStateContent(
    container: String,
    shared: Boolean?,
    values: Map<String, String?>,
    onBack: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column(Modifier.widthIn(max = 840.dp).fillMaxWidth().align(Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Android state as files", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                TextButton(onClick = onBack) { Text("Done") }
            }
            MutedText("One small text file per value under /run/android, the way Linux shows hardware in /sys. " +
                "Any script, status bar or prompt in $container can read them. They change as the phone does.")

            if (shared == false) SelkieCard(tone = CardTone.Error) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(SelkieIcons.Warn, contentDescription = null)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Not shown to your containers", style = MaterialTheme.typography.titleMedium)
                        Text("One of your images is unsigned. Containers can reach each other's files, so none of " +
                            "them is told what the phone is doing: /run/android is empty until every image is signed.",
                            style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }

            for ((dir, files) in AndroidState.sections(values)) {
                SectionTitle("/run/android/$dir", Modifier.padding(top = 8.dp))
                Group {
                    for ((name, value) in files) Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)).background(cs.surfaceContainer)
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(name, style = MonoStyle, color = cs.onSurface, modifier = Modifier.weight(1f))
                        if (value != null) Text(shownValue(name, value), style = MonoStyle, color = cs.onSurfaceVariant)
                        else StatusChip(refusedReason(dir), tone = ChipTone.Neutral)
                    }
                }
            }

            Group {
                GroupItem("Read-only, with three exceptions",
                    supporting = "Once Selkie is connected to Android, a container can write audio/volume and " +
                        "haptics/vibrate, and display/brightness with \"Modify system settings\" allowed. " +
                        "Nothing else changes the phone.")
                GroupItem("A file that needs a permission can't be read",
                    supporting = "It stays in place and reading it is refused, so scripts fail clearly. " +
                        "Turn them on in Settings, Android integration, Android permissions.")
                GroupItem("Unsigned images get none of this",
                    supporting = "The folder is empty unless every image passed its signature check.")
            }
        }
    }
}

/** [AndroidStateContent] for [container], read again every few seconds while it shows. */
@Composable
fun AndroidStateScreen(service: SessionService, container: String, onBack: () -> Unit) {
    val values by produceState(emptyMap<String, String?>()) {
        while (true) {
            value = withContext(Dispatchers.IO) { service.androidStateSnapshot() }
            delay(2_000)
        }
    }
    val shared by produceState<Boolean?>(null, container) {
        value = withContext(Dispatchers.IO) { runCatching { service.androidStateShared(container) }.getOrDefault(false) }
    }
    AndroidStateContent(container, shared, values, onBack)
}

/** A value for the list: a whole file such as the contacts is counted, not printed on the screen. */
internal fun shownValue(name: String, value: String): String = when {
    '\n' !in value -> value
    name == "all" -> "${value.lineSequence().count { it == "BEGIN:VCARD" }} contacts"
    name == "upcoming" -> "${value.lineSequence().count { it == "BEGIN:VEVENT" }} events"
    else -> "${value.lineSequence().count()} lines"
}
