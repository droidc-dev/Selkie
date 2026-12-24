package io.github.keplersj.selkie.ui

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.keplersj.selkie.engine.ImageRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Whether downloading on the network in use may cost money. Being offline isn't. */
fun metered(ctx: Context): Boolean = ctx.getSystemService(ConnectivityManager::class.java)
    ?.let { it.activeNetwork != null && it.isActiveNetworkMetered } == true

/** [metered], read again whenever Selkie comes back on screen. */
@Composable
fun rememberMetered(): Boolean {
    val ctx = LocalContext.current
    var now by remember { mutableStateOf(metered(ctx)) }
    LifecycleResumeEffect(Unit) { now = metered(ctx); onPauseOrDispose { } }
    return now
}

private val knownSizes = mutableStateMapOf<String, Long>()

/** Asks the registries how big [refs] are, one after the other, and gives what is known so far. */
@Composable
fun rememberSizes(refs: List<String>): Map<String, Long> {
    LaunchedEffect(refs) {
        val arch = ImageRegistry.platform(Arch.of(Build.SUPPORTED_ABIS.toList())) ?: return@LaunchedEffect
        val registry = ImageRegistry()
        for (ref in refs) if (ref !in knownSizes) {
            withContext(Dispatchers.IO) { runCatching { registry.lookUp(ref, arch).bytes } }.getOrNull()
                ?.takeIf { it > 0 }?.let { knownSizes[ref] = it }
        }
    }
    return knownSizes
}

/** "You're on mobile data": wait for Wi-Fi, which is what happens unless the person says otherwise. */
@Composable
fun MobileDataCard(bytes: Long?, wait: Boolean, onWait: (Boolean) -> Unit) {
    SelkieCard(Modifier.fillMaxWidth(), tone = CardTone.Low, shape = MaterialTheme.shapes.extraLarge) {
        Text("You're on mobile data", style = MaterialTheme.typography.titleMedium)
        MutedText((if (bytes != null) "This image is a ${formatBytes(bytes)} download. " else "Images are gigabytes. ") +
            "Selkie waits for Wi-Fi unless you say otherwise.")
        Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = wait, onClick = { onWait(true) }, label = { Text("Wait for Wi-Fi") })
            FilterChip(selected = !wait, onClick = { onWait(false) }, label = { Text("Download anyway") })
        }
    }
}

/**
 * `About 2 minutes left`, from how much came in the time since the first look; null until there is enough to go by.
 */
internal fun timeLeft(elapsedMs: Long, came: Long, left: Long): String? {
    if (elapsedMs < 5_000 || came <= 0 || left <= 0) return null
    val seconds = left.toDouble() / came * elapsedMs / 1000
    return when {
        seconds < 60 -> "Less than a minute left"
        seconds < 90 -> "About 1 minute left"
        seconds < 3600 -> "About ${Math.round(seconds / 60)} minutes left"
        seconds < 5400 -> "About 1 hour left"
        seconds < 86_400 -> "About ${Math.round(seconds / 3600)} hours left"
        else -> null
    }
}

/** `Today, 08:14`, `Yesterday, 22:40` or `18 Nov`. */
internal fun whenText(at: Long, now: java.time.ZonedDateTime = java.time.ZonedDateTime.now()): String {
    val t = java.time.Instant.ofEpochMilli(at).atZone(now.zone)
    val clock = "%02d:%02d".format(t.hour, t.minute)
    return when (t.toLocalDate()) {
        now.toLocalDate() -> "Today, $clock"
        now.toLocalDate().minusDays(1) -> "Yesterday, $clock"
        else -> t.format(java.time.format.DateTimeFormatter.ofPattern("d MMM", java.util.Locale.US))
    }
}
