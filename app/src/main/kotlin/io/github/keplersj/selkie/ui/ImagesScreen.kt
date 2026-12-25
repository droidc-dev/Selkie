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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.keplersj.selkie.service.Operation
import io.github.keplersj.selkie.service.ServiceState

/** One image on the Images screen: what it is and which containers use it. */
data class ImageEntry(
    val ref: String,
    val title: String,
    val usedBy: List<String>,
    /** "Signed by projectbluefin" or "Unsigned", where the selected container's status says; else null. */
    val signature: String?,
    val unsigned: Boolean,
    /** What was downloaded for it, 0 if unknown. */
    val bytes: Long = 0,
    /** Every version of it that a container keeps. */
    val versions: List<io.github.keplersj.selkie.storage.KeptVersion> = emptyList(),
)

/** `2 versions kept · newest 18 Nov`, or null when nothing was read. */
internal fun versionsText(l: List<io.github.keplersj.selkie.storage.KeptVersion>): String? {
    val different = l.distinctBy { it.deployment.manifestDigest }
    if (different.isEmpty()) return null
    val newest = different.mapNotNull { it.deployment.created }.maxOrNull()?.let(::shortDate)
    return (if (different.size == 1) "1 version kept" else "${different.size} versions kept") + (newest?.let { " · newest $it" } ?: "")
}

/** The title Selkie gives an image: its catalog name, else the last part of its address without the tag. */
internal fun imageTitle(ref: String): String =
    ImageCatalog.tunedForRef(ref)?.name
        ?: ImageCatalog.listed.firstOrNull { it.ref == ref }?.title
        ?: ref.substringAfterLast('/').substringBefore('@').substringBefore(':').ifEmpty { ref }

/**
 * The images the containers use, one entry per address, in the containers' order. droidc stores layers once
 * however many containers use an image, which is why the screen groups by image and not by container.
 */
fun imageEntries(state: ServiceState, records: List<io.github.keplersj.selkie.storage.KeptVersion> = emptyList()): List<ImageEntry> {
    val selected = state.status?.current
    return summaries(state).filter { it.imageRef != null }.groupBy { it.imageRef!! }.map { (ref, users) ->
        // The selected container's status is the freshest; the records droidc keeps answer for the others.
        val kept = records.filter { it.deployment.imageRef == ref }
        val mine = selected?.takeIf { s -> s.imageRef == ref && users.any { it.name == state.container } }
            ?: kept.firstOrNull { it.current }?.deployment
        // One unchecked copy is enough to say so.
        val unsigned = listOfNotNull(mine).plus(kept.filter { it.current }.map { it.deployment })
            .any { it.insecure || it.signature?.verified == false }
        val signature = when {
            mine == null -> null
            unsigned -> "Unsigned"
            mine.signature?.verified == true -> signer(mine.signature.subject)?.let { "Signed by $it" } ?: "Signed"
            else -> null
        }
        ImageEntry(ref, imageTitle(ref), users.map { it.name }, signature, unsigned,
            kept.distinctBy { it.deployment.manifestDigest }.filter { it.current }.maxOfOrNull { it.bytes } ?: 0, kept)
    }
}

/**
 * Images: every image a container uses, shared on disk by the containers that use it, with a way to make
 * another container from one and to free the layers nothing uses.
 */
@Composable
fun ImagesScreen(
    state: ServiceState,
    rail: Boolean,
    onNewContainer: (ref: String) -> Unit,
    onCleanUp: (done: (String?) -> Unit) -> Unit,
    onPublishers: () -> Unit = {},
    onOpenImage: (ref: String) -> Unit = {},
    /** Downloads an image no container uses yet. Offered only when the engine can ([ServiceState.canPull]). */
    onDownload: (ref: String, waitForWifi: Boolean) -> Unit = { _, _ -> },
    records: List<io.github.keplersj.selkie.storage.KeptVersion> = emptyList(),
    /** What cleaning up frees now; null when it can't be told. */
    toFree: Long? = null,
    publishers: String? = null,
    device: DeviceClass = deviceClassOf(androidx.compose.ui.platform.LocalConfiguration.current),
    variants: List<TunedVariant> = ImageCatalog.tuned,
    metered: Boolean = false,
    sizes: Map<String, Long> = emptyMap(),
) {
    val entries = imageEntries(state, records)
    val waiting = io.github.keplersj.selkie.engine.Pulled.waiting(state.pulled, entries.map { it.ref })
    var asking by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var cleaning by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    val busy = state.operation is Operation.Running

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).topInsetInside().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.widthIn(max = 840.dp).fillMaxWidth().align(Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionHeader("Images", "Downloaded once, shared by every container that uses it", rail)
            if (state.canPull) FilledTonalButton(onClick = { asking = true }, enabled = !busy) {
                Icon(SelkieIcons.Download, contentDescription = null, Modifier.size(18.dp))
                Text("Download image", Modifier.padding(start = 8.dp))
            }
            if (entries.isEmpty()) SelkieCard(Modifier.fillMaxWidth(), tone = CardTone.Outlined) {
                Text("No images yet", style = MaterialTheme.typography.titleMedium)
                MutedText("A container's image shows here once it is installed. Make one from the Containers section.")
            }
            for (e in entries) ImageCard(e, enabled = !busy, onNewContainer = { onNewContainer(e.ref) }, onOpen = { onOpenImage(e.ref) })

            if (waiting.isNotEmpty()) {
                SectionTitle("Downloaded, not used yet", Modifier.padding(top = 12.dp))
                Group {
                    for (p in waiting) GroupItem(imageTitle(p.ref),
                        supporting = downloadedText(p),
                        leading = { Icon(SelkieIcons.Download, contentDescription = null) },
                        trailing = { TextButton(onClick = { onNewContainer(p.ref) }, enabled = !busy) { Text("New container") } })
                }
            }

            SectionTitle("Store", Modifier.padding(top = 12.dp))
            Group {
                GroupItem("Trusted publishers",
                    supporting = publishers ?: "Who Selkie accepts image signatures from",
                    leading = { Icon(SelkieIcons.Shield, contentDescription = null) },
                    trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) },
                    onClick = onPublishers)
                GroupItem("Free up space",
                    supporting = result ?: if (toFree == 0L) "Nothing to remove: a container uses every layer"
                        else if (toFree != null) "Removes ${formatBytes(toFree)} no container uses"
                        else if (waiting.isEmpty()) "Removes downloaded layers no container uses"
                        else "Removes downloaded layers and images no container uses",
                    leading = { Icon(SelkieIcons.Storage, contentDescription = null) },
                    trailing = {
                        if (cleaning) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
                        else TextButton(onClick = { confirm = true }, enabled = !busy && toFree != 0L) { Text("Clean up…") }
                    })
            }
        }
    }

    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        icon = { Icon(SelkieIcons.Storage, contentDescription = null) },
        title = { Text("Clean up images?") },
        text = { Text((if (toFree != null) "Frees ${formatBytes(toFree)}: downloaded layers" else "Selkie removes downloaded layers") +
            " that no container uses. Every container keeps what it needs, the version it can go back to included, and a removed layer downloads again if an image needs it later." +
            if (waiting.isEmpty()) "" else " The ${waiting.size} downloaded ${if (waiting.size == 1) "image" else "images"} " +
                "no container uses ${if (waiting.size == 1) "goes" else "go"} too.") },
        confirmButton = {
            TextButton(onClick = {
                confirm = false; cleaning = true; result = null
                onCleanUp { err -> cleaning = false; result = err?.let { "Couldn't clean up: $it" } ?: "Cleaned up" }
            }) { Text("Clean up") }
        },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
    )

    if (asking) DownloadImageDialog(device, variants, sizes, metered, onDismiss = { asking = false },
        onDownload = { ref, wait -> asking = false; onDownload(ref, wait) })
}

/** Choosing an image to have ready (canvas: Phone-Catalog): the same picker as a new container's. */
@Composable
private fun DownloadImageDialog(device: DeviceClass, variants: List<TunedVariant>, sizes: Map<String, Long>, metered: Boolean,
                                onDismiss: () -> Unit, onDownload: (String, Boolean) -> Unit) {
    var selection by remember { mutableStateOf<ImageSelection>(ImageCatalog.defaultSelection(device, variants)) }
    var custom by remember { mutableStateOf("") }
    var wait by remember { mutableStateOf(true) }
    val chosen = ImageCatalog.resolve(selection, custom, variants)
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        androidx.compose.material3.Surface(Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(16.dp), shape = MaterialTheme.shapes.extraLarge) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Download image", style = MaterialTheme.typography.headlineSmall)
                MutedText("Have it ready before you make a container from it. Only images from a trusted publisher can be " +
                    "downloaded ahead; an unsigned one is asked about when you make a container.")
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    ImagePicker(selection, { selection = it }, custom, { custom = it }, device = device, variants = variants, sizes = sizes)
                    if (metered && chosen != null) MobileDataCard(sizes[chosen.ref], wait) { wait = it }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                    FilledTonalButton(onClick = { chosen?.let { onDownload(it.ref, metered && wait) } },
                        enabled = chosen != null && chosen.signed && downloadable(chosen.ref)) { Text("Download") }
                }
            }
        }
    }
}

/** Whether [address] names an image well enough to try: a registry or owner, and a name. */
internal fun downloadable(address: String): Boolean =
    address.none { it.isWhitespace() } && address.contains('/') && !address.startsWith("/") && !address.endsWith("/") &&
        !address.endsWith(":") && !address.contains("://")

/** `412 MB downloaded · Signed by owner`. */
internal fun downloadedText(p: io.github.keplersj.selkie.engine.Pulled): String =
    listOfNotNull(if (p.bytes > 0) "${formatBytes(p.bytes)} downloaded" else null,
        signer(p.signer)?.let { "Signed by $it" } ?: "Signature checked").joinToString(" · ")

@Composable
private fun ImageCard(e: ImageEntry, enabled: Boolean, onNewContainer: () -> Unit, onOpen: () -> Unit) {
    SelkieCard(Modifier.fillMaxWidth()) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            ImageBadge(e.title, size = 48.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(e.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(e.ref, style = MonoStyle, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        androidx.compose.foundation.layout.FlowRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            e.signature?.let {
                StatusChip(it, tone = if (e.unsigned) ChipTone.Bad else ChipTone.Ok,
                    icon = if (e.unsigned) SelkieIcons.Warn else SelkieIcons.Shield)
            }
            if (e.bytes > 0) StatusChip("${formatBytes(e.bytes)} downloaded")
            StatusChip("Used by ${e.usedBy.joinToString(", ")}")
        }
        versionsText(e.versions)?.let { MutedText(it, Modifier.padding(top = 8.dp)) }
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
            TextButton(onClick = onOpen, modifier = Modifier.semantics { contentDescription = "Details of ${e.title}" }) { Text("Details") }
            FilledTonalButton(onClick = onNewContainer, enabled = enabled,
                modifier = Modifier.semantics { contentDescription = "New container from ${e.title}" }) {
                Icon(SelkieIcons.Plus, contentDescription = null, Modifier.size(18.dp))
                Text("Container", Modifier.padding(start = 8.dp))
            }
        }
    }
}
