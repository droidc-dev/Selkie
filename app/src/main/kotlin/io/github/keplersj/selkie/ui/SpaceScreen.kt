package io.github.keplersj.selkie.ui

import android.os.StatFs
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.keplersj.selkie.engine.engineEnvFrom
import io.github.keplersj.selkie.service.SessionService
import io.github.keplersj.selkie.storage.ContainerUse
import io.github.keplersj.selkie.storage.StorageUsage
import io.github.keplersj.selkie.storage.StorageUse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A container's line: `9.8 GB · your files 6.2 GB, system 3.6 GB`. */
internal fun containerUseText(c: ContainerUse): String =
    "${formatBytes(c.total)} · your files ${formatBytes(c.yourFiles)}, system ${formatBytes(c.system)}" +
        if (c.versions > 1) " in ${c.versions} versions" else ""

/** `3 images, 2 older versions kept` */
internal fun keptText(kept: List<io.github.keplersj.selkie.storage.KeptVersion>): String {
    val images = kept.mapNotNull { it.deployment.imageRef }.distinct().size
    val now = kept.filter { it.current }.map { it.deployment.manifestDigest }.toSet()
    val older = kept.map { it.deployment.manifestDigest }.filter { it !in now }.distinct().size
    return (if (images == 1) "1 image" else "$images images") + when (older) {
        0 -> ""
        1 -> ", 1 older version kept"
        else -> ", $older older versions kept"
    }
}

/**
 * Where Selkie's storage goes. Android opens this in place of "Clear storage", which would delete
 * every container at once; nothing here removes one. [use] is null while it is measured.
 */
@Composable
fun SpaceContent(
    use: StorageUse?,
    freeBytes: Long,
    /** A clean-up is running. */
    cleaning: Boolean,
    /** Why the last clean-up failed, if it did. */
    cleanError: String?,
    onCleanUp: () -> Unit,
    onOpenContainer: (String) -> Unit,
    onBack: () -> Unit,
    /** Every version each container keeps; null while it is read. */
    kept: List<io.github.keplersj.selkie.storage.KeptVersion>? = null,
    /** What cleaning up frees now; null when it can't be told. */
    toFree: Long? = null,
    onImages: () -> Unit = {},
    onBackup: () -> Unit = {},
) {
    var confirm by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column(Modifier.widthIn(max = 840.dp).fillMaxWidth().align(Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Storage", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                TextButton(onClick = onBack) { Text("Done") }
            }
            SelkieCard(tone = CardTone.Low) {
                val total = use?.let { u -> u.containers.sumOf { it.total } + u.downloads + u.linked }
                Text(total?.let(::formatBytes) ?: "Measuring…", style = MaterialTheme.typography.displaySmall)
                MutedText("used by containers and images · ${formatBytes(freeBytes)} free on this device")
            }

            SectionTitle("Containers", Modifier.padding(top = 8.dp))
            Group {
                if (use == null) GroupItem("Measuring…", muted = true)
                else if (use.containers.isEmpty()) GroupItem("No containers", muted = true)
                else for (c in use.containers) GroupItem(c.name, supporting = containerUseText(c),
                    leading = { ContainerMark(c.name, size = 40.dp) },
                    trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) },
                    onClick = { onOpenContainer(c.name) }, onClickLabel = "Open ${c.name}")
            }

            SectionTitle("Images and downloads", Modifier.padding(top = 8.dp))
            Group {
                if (kept?.isNotEmpty() == true) GroupItem("Images", supporting = keptText(kept),
                    leading = { Icon(SelkieIcons.Images, contentDescription = null) },
                    trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) }, onClick = onImages)
                GroupItem("Downloaded image layers",
                    supporting = (use?.let { formatBytes(it.downloads) } ?: "Measuring…") +
                        " · cleaning up removes the ones no container uses, and versions you can't go back to",
                    leading = { Icon(SelkieIcons.Download, contentDescription = null) },
                    trailing = { TextButton(onClick = { confirm = true }, enabled = !cleaning && use != null) {
                        Text(if (cleaning) "Cleaning…" else "Clean up…") } })
                if (use != null && use.linked > 0) GroupItem("Files shared inside images",
                    supporting = "${formatBytes(use.linked)} · kept once for the containers that use them",
                    leading = { Icon(SelkieIcons.Images, contentDescription = null) })
                if (cleanError != null) GroupItem("Clean-up didn't finish", supporting = cleanError,
                    leading = { Icon(SelkieIcons.Warn, contentDescription = null, tint = MaterialTheme.colorScheme.error) })
            }

            if (use?.containers?.isNotEmpty() == true) Group {
                GroupItem("Move or back up a container", supporting = "Before you free space by removing one",
                    leading = { Icon(SelkieIcons.Open, contentDescription = null) },
                    trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) }, onClick = onBackup)
            }

            MutedText("Android's \"Clear storage\" would delete every container at once, so Selkie shows this screen " +
                "instead. Nothing here removes a container: open one and use Remove in its Settings.",
                Modifier.padding(horizontal = 4.dp))
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Clean up images?") },
        text = { Text((toFree?.let { "Frees ${formatBytes(it)}. " } ?: "") +
            "Removes downloaded layers that no container uses. Your containers, their files and the version each can go back to stay. An image you add again downloads again.") },
        confirmButton = { TextButton(onClick = { confirm = false; onCleanUp() }) { Text("Clean up") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
    )
}

/** [SpaceContent] for this device, measured again after a clean-up. */
@Composable
fun SpaceScreen(service: SessionService, onOpenContainer: (String) -> Unit, onBack: () -> Unit,
                onImages: () -> Unit = {}, onBackup: () -> Unit = {}) {
    val ctx = LocalContext.current
    var round by remember { mutableIntStateOf(0) }
    var cleaning by remember { mutableStateOf(false) }
    var cleanError by remember { mutableStateOf<String?>(null) }
    val use by produceState<StorageUse?>(null, round) {
        value = null
        value = withContext(Dispatchers.IO) {
            val env = engineEnvFrom(ctx, dns = emptyList())
            runCatching { StorageUsage.measure(env.droidcRoot, env.prootL2s) }.getOrNull()
        }
    }
    val free by produceState(0L, round) {
        value = withContext(Dispatchers.IO) { runCatching { StatFs(ctx.filesDir.path).availableBytes }.getOrDefault(0L) }
    }
    val kept by produceState<List<io.github.keplersj.selkie.storage.KeptVersion>?>(null, round) {
        value = withContext(Dispatchers.IO) {
            io.github.keplersj.selkie.storage.ImageRecords.read(engineEnvFrom(ctx, dns = emptyList()).droidcRoot) }
    }
    val toFree by produceState<Long?>(null, round) { value = service.cleanUpPlan() }
    SpaceContent(use, free, cleaning, cleanError, kept = kept, toFree = toFree, onImages = onImages, onBackup = onBackup,
        onCleanUp = {
            cleaning = true
            cleanError = null
            service.cleanUpImages { error -> cleaning = false; cleanError = error; round++ }
        },
        onOpenContainer = onOpenContainer, onBack = onBack)
}
