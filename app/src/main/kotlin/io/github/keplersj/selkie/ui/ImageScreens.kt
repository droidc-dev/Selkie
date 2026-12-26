package io.github.keplersj.selkie.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import io.github.keplersj.selkie.engine.EngineEnv

/** The canvas's 64dp top bar: one navigation icon and a title. */
@Composable
fun SelkieTopBar(title: String?, navIcon: ImageVector, navLabel: String, onNav: () -> Unit,
                 actions: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onNav) { Icon(navIcon, contentDescription = navLabel) }
        if (title != null) Text(title, Modifier.weight(1f).padding(start = 12.dp).semantics { heading() },
            style = MaterialTheme.typography.titleLarge, maxLines = 1)
        else Spacer(Modifier.weight(1f))
        actions()
    }
}

private val SelectionSaver: Saver<ImageSelection?, String> = Saver(
    save = {
        when (it) {
            is ImageSelection.Tuned -> "t:${it.name}" + (it.ref?.let { ref -> "\n$ref" } ?: "")
            is ImageSelection.Known -> "k:${it.id}"
            ImageSelection.Custom -> "c"
            null -> null
        }
    },
    restore = {
        when {
            it.startsWith("t:") -> {
                val nameAndRef = it.removePrefix("t:")
                ImageSelection.Tuned(nameAndRef.substringBefore('\n'), nameAndRef.substringAfter('\n', "").ifEmpty { null })
            }
            it.startsWith("k:") -> ImageSelection.Known(it.removePrefix("k:"))
            else -> ImageSelection.Custom
        }
    },
)

// Keep the exact reference the user confirmed, even if the catalog finishes loading while the dialog is open.
private val ImageConfirmationSaver = Saver<ImageCatalog.Resolved?, List<String>>(
    save = { image -> image?.let { listOf(it.title, it.ref, it.signed.toString()) } },
    restore = { ImageCatalog.Resolved(it[0], it[1], it[2].toBoolean()) },
)

/** A centred column no wider than a readable line, on every width. */
@Composable
private fun FormColumn(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().pageScroll(), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.widthIn(max = 840.dp).fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) { content() }
    }
}

/** Asks before an image whose signature Selkie can't check. */
@Composable
internal fun UnsignedDialog(title: String, onConfirm: () -> Unit, onDismiss: () -> Unit, lowers: List<String>? = null,
                            /** The exact address, and the container it is for. */
                            ref: String? = null, container: String? = null, sealed: Boolean = false) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(SelkieIcons.Warn, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
        title = { Text("Use $title without checking?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Selkie can't check this image's signature, so it can't tell whether the image was changed on " +
                    "the way. It's marked Unsigned everywhere, and its updates aren't checked either.")
                if (ref != null) Text(ref + container?.takeIf { it.isNotEmpty() }?.let { "\nfor the container \"$it\"" }.orEmpty(), style = MonoStyle)
                TrustText.unsignedEffect(lowers, sealed)?.let { Text(it) }
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                Text("Use without checking")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** The words for a container name that can't be used, or null. */
fun containerNameProblem(name: String, existing: List<String>): String? = when {
    name.isEmpty() -> null
    name in existing -> "A container with this name already exists."
    !EngineEnv.isValidContainerName(name) ->
        "Use up to ${EngineEnv.MAX_CONTAINER_NAME} of a-z, 0-9, - _ and . starting with a letter or digit."
    else -> null
}

/**
 * New container: a name and an image. With [fixedName] (the first container, which is always "default")
 * the name isn't asked for.
 */
@Composable
fun NewContainerScreen(
    existing: List<String>,
    onCreate: (name: String, ref: String, insecure: Boolean, waitForWifi: Boolean) -> Unit,
    onClose: (() -> Unit)?,
    fixedName: String? = null,
    /** Prefilled, still editable: "default" for the first container. */
    initialName: String = "",
    /** An image to start from, as Images' Container button passes; null preselects for this device. */
    initialRef: String? = null,
    free: Long = freeBytes(),
    device: DeviceClass = currentDeviceClass(),
    variants: List<TunedVariant> = ImageCatalog.tuned,
    /** The containers an unsigned image would disconnect from Android (`Trust.lowers`); null for none. */
    unsignedLowers: List<String>? = null,
    /** Whether the containers without root mode are connected to Android now; null where that isn't known. */
    connected: Boolean? = null,
    metered: Boolean = false,
    sizes: Map<String, Long> = emptyMap(),
    /** The picker's "More images" was opened, so their sizes are wanted too. */
    onMore: () -> Unit = {},
    /** Side by side from a foldable's width up. */
    wide: Boolean = device in setOf(DeviceClass.Foldable, DeviceClass.Tablet, DeviceClass.Desktop, DeviceClass.Xr),
) {
    var wait by rememberSaveable { mutableStateOf(true) }
    var name by rememberSaveable { mutableStateOf(fixedName ?: initialName) }
    val preselected = ImageCatalog.defaultSelection(device, variants)
    val initial = if (initialRef != null) ImageCatalog.selectionFor(initialRef, device, variants) else preselected
    var selected by rememberSaveable(stateSaver = SelectionSaver) { mutableStateOf<ImageSelection?>(null) }
    val selection = selected ?: initial
    var editedCustom by rememberSaveable { mutableStateOf<String?>(null) }
    val custom = editedCustom ?: if (initial == ImageSelection.Custom) initialRef.orEmpty() else ""
    var pending by rememberSaveable(stateSaver = ImageConfirmationSaver) { mutableStateOf<ImageCatalog.Resolved?>(null) }
    val trimmed = typedName(name)
    val problem = if (fixedName != null) null else containerNameProblem(trimmed, existing)
    val resolved = ImageCatalog.resolve(selection, custom, variants)
    val canCreate = resolved != null && trimmed.isNotEmpty() && problem == null

    val size = resolved?.ref?.let { sizes[it] }
    val picker: @Composable () -> Unit = {
        ImagePicker(selection, { selected = it }, custom, { editedCustom = it }, device = device, variants = variants,
            sizes = sizes, columns = if (wide && device != DeviceClass.Desktop) 1 else if (wide) 2 else null, onMore = onMore)
    }
    val head: @Composable () -> Unit = {
            if (onClose == null) Text("New container", style = MaterialTheme.typography.displaySmall,
                modifier = Modifier.padding(horizontal = 4.dp).semantics { heading() })
            // A parked car: what happens to a download once the car moves, before anything is chosen.
            if (device == DeviceClass.Car) SelkieCard(tone = CardTone.Low, shape = MaterialTheme.shapes.extraLarge) {
                StatusChip("Parked", tone = ChipTone.Ok)
                MutedText("Downloads and setup keep going while you drive. The new container is here when you park.")
            }
            if (fixedName == null) {
                OutlinedTextField(
                    // Shown in lower case, not rewritten: changing what the keyboard sent while it is still
                    // composing a word makes it lose its place, and letters land in the wrong spot.
                    value = name, onValueChange = { name = it }, singleLine = true,
                    visualTransformation = LowerCaseShown,
                    label = { Text("Name") }, isError = problem != null, modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.small,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
                    supportingText = {
                        Text(problem ?: "Up to ${EngineEnv.MAX_CONTAINER_NAME} of a-z, 0-9, - _ and . It becomes the hostname.")
                    },
                )
            } else {
                MutedText("Your first container is called $fixedName. It's a full Linux system from an image, with its " +
                    "own home folder. You can add more later.", style = MaterialTheme.typography.bodyLarge)
            }

    }
    val foot: @Composable () -> Unit = {
            if (connected != null && resolved != null) JoinsCard(connected, resolved.signed)

            SectionTitle("Space")
            SelkieCard(tone = CardTone.Low, shape = MaterialTheme.shapes.extraLarge) {
                Text((if (size != null) "${formatBytes(size)} to download · " else "") + "${formatBytes(free)} free",
                    style = MaterialTheme.typography.bodyLarge)
                if (mayNotFit(installNeeds(size), free)) Text("This may not fit. An image takes about four times its " +
                    "download: unpacked it is about three times the size, and the download is kept.",
                    color = MaterialTheme.colorScheme.error)
                MutedText((if (size != null) "It takes more once it is unpacked. " else "Images are a few gigabytes. ") +
                    "Each is downloaded once and shared between containers, and each container gets its own home folder.")
            }
            if (metered) MobileDataCard(size, wait) { wait = it }

            Button(
                onClick = {
                    resolved?.let { if (!it.signed) pending = it else onCreate(trimmed, it.ref, false, metered && wait) }
                },
                enabled = canCreate,
                modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp),
                shape = MaterialTheme.shapes.extraLarge,
            ) {
                Text(createLabel(resolved), style = MaterialTheme.typography.titleMedium)
            }
    }

    Column(Modifier.fillMaxSize()) {
        if (onClose != null) SelkieTopBar("New container", SelkieIcons.Close, "Close", onClose)
        else Spacer(Modifier.height(24.dp))
        if (!wide) FormColumn { head(); picker(); foot() }
        // The picker is the long part, so it scrolls beside a form that stays in reach.
        else Row(Modifier.fillMaxSize().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterHorizontally)) {
            Column(Modifier.widthIn(max = 420.dp).weight(1f).fillMaxHeight().pageScroll()
                .padding(top = 8.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) { head(); foot() }
            Column(Modifier.widthIn(max = 720.dp).weight(1.2f).fillMaxHeight().pageScroll()
                .padding(top = 8.dp, bottom = 24.dp)) { picker() }
        }
    }
    pending?.let { image ->
        UnsignedDialog(image.title,
            onConfirm = { pending = null; onCreate(trimmed, image.ref, true, metered && wait) },
            onDismiss = { pending = null }, lowers = unsignedLowers, ref = image.ref, container = trimmed)
    }
}

/** Every create button reads "Create with <image>", with "…" when a confirmation follows. */
fun createLabel(resolved: ImageCatalog.Resolved?): String =
    if (resolved == null) "Create" else "Create with ${resolved.title}" + if (resolved.signed) "" else "…"

/** What this image means for the containers' connection to Android, before it is made. */
@Composable
private fun JoinsCard(connected: Boolean, signed: Boolean) {
    SelkieCard(Modifier.fillMaxWidth(), tone = CardTone.Low, shape = MaterialTheme.shapes.extraLarge) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
            Icon(if (signed) SelkieIcons.Shield else SelkieIcons.Warn, contentDescription = null,
                tint = if (signed) androidx.compose.material3.LocalContentColor.current else MaterialTheme.colorScheme.error)
            Column(Modifier.weight(1f)) {
                Text(when {
                    !signed -> "Won't be connected to Android"
                    connected -> "Joins Selkie's Android connection"
                    else -> "Not connected to Android"
                }, style = MaterialTheme.typography.titleMedium)
                MutedText(when {
                    !signed -> "Nobody Selkie trusts signs this image. While it is here, no container without root mode is connected."
                    connected -> "If its signature is from a trusted publisher, its Linux apps get home screen icons, notifications, " +
                        "media controls, clipboard, links and files. In root mode each container has its own switch instead."
                    else -> "Its apps stay inside Selkie until you connect, under Settings, Android integration."
                })
            }
        }
    }
}

/** A short name for an image address: the catalog's title, or the last part of the address. */
fun imageTitle(ref: String?, variants: List<TunedVariant> = ImageCatalog.tuned): String = when {
    ref == null -> "No image"
    else -> ImageCatalog.tunedForRef(ref, variants)?.name
        ?: ImageCatalog.listed.firstOrNull { it.ref == ref }?.title
        ?: ref.substringAfterLast('/')
}

/** [imageTitle] with the tag it follows, as in `Bluefin LTS · stable`; an unlisted image's title has it already. */
fun imageWithTag(ref: String?): String {
    val title = imageTitle(ref)
    val tag = ref?.substringBefore('@')?.substringAfterLast('/')?.substringAfter(':', "").orEmpty()
    return if (tag.isEmpty() || tag in title) title else "$title · $tag"
}

/** Change image: the same container on a different system. Its files and name stay. */
@Composable
fun ChangeImageScreen(
    container: String,
    currentRef: String?,
    onChange: (ref: String, insecure: Boolean, waitForWifi: Boolean) -> Unit,
    onBack: () -> Unit,
    device: DeviceClass = currentDeviceClass(),
    variants: List<TunedVariant> = ImageCatalog.tuned,
    unsignedLowers: List<String>? = null,
    /** Who signed the image this container has now, and who would have to sign another. */
    signer: String? = null,
    publisherOf: (String) -> String? = { null },
    /** Whether Android is connected now, and whether that is this container's alone. */
    connected: Boolean = false,
    sealed: Boolean = false,
    metered: Boolean = false,
    sizes: Map<String, Long> = emptyMap(),
    onMore: () -> Unit = {},
) {
    var wait by rememberSaveable { mutableStateOf(true) }
    val initial = ImageCatalog.selectionFor(currentRef, device, variants)
    var selected by rememberSaveable(stateSaver = SelectionSaver) { mutableStateOf<ImageSelection?>(null) }
    val selection = selected ?: initial
    var editedCustom by rememberSaveable { mutableStateOf<String?>(null) }
    val custom = editedCustom ?: if (initial == ImageSelection.Custom) currentRef.orEmpty() else ""
    var pending by rememberSaveable(stateSaver = ImageConfirmationSaver) { mutableStateOf<ImageCatalog.Resolved?>(null) }
    val resolved = ImageCatalog.resolve(selection, custom, variants)
    val same = resolved?.ref == currentRef

    Column(Modifier.fillMaxSize()) {
        SelkieTopBar("Change image for $container", SelkieIcons.Back, "Back", onBack)
        FormColumn {
            SelkieCard(tone = CardTone.Low) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
                    Icon(SelkieIcons.ChangeImage, contentDescription = null)
                    Column(Modifier.weight(1f)) {
                        Text("Same container, different system", style = MaterialTheme.typography.titleMedium)
                        MutedText("$container keeps its name and your files. Only the system underneath changes. The " +
                            "version you have now stays on this device, so you can go back.")
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Now", Modifier.weight(1f), style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(imageTitle(currentRef, variants), style = MaterialTheme.typography.bodyMedium)
                }
            }

            ImagePicker(selection, { selected = it }, custom, { editedCustom = it }, device = device, variants = variants,
                sizes = sizes, onMore = onMore)

            if (metered && resolved != null && !same) MobileDataCard(sizes[resolved.ref], wait) { wait = it }
            Button(
                onClick = { pending = resolved },
                enabled = resolved != null && !same,
                modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp),
                shape = MaterialTheme.shapes.extraLarge,
            ) {
                Text(if (resolved == null || same) "Change image" else "Change to ${resolved.title}…",
                    style = MaterialTheme.typography.titleMedium)
            }
            if (same) MutedText("$container already uses this image. Pick another one to change it.",
                Modifier.padding(horizontal = 4.dp))
        }
    }
    pending?.let { image ->
        if (!image.signed) {
            UnsignedDialog(image.title, onConfirm = { pending = null; onChange(image.ref, true, metered && wait) },
                onDismiss = { pending = null }, lowers = unsignedLowers, ref = image.ref, container = container, sealed = sealed)
        } else {
            val next = publisherOf(image.ref)
            val moved = signer != null && next != null && next != signer
            AlertDialog(
                onDismissRequest = { pending = null },
                title = { Text("Change $container to ${image.title}?") },
                text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Your files in /home and /var stay. Close open terminals first. You can go back to " +
                        "the version you have now.")
                    if (moved) Text(TrustText.publisherMove(signer!!, next!!, connected, container.takeIf { sealed }))
                } },
                confirmButton = { TextButton(onClick = { pending = null; onChange(image.ref, false, metered && wait) }) {
                    Text(if (moved && connected) "Change and disconnect" else "Change image") } },
                dismissButton = { TextButton(onClick = { pending = null }) { Text("Cancel") } },
            )
        }
    }
}

/** The container name for what was typed: without the spaces around it, in lower case. */
internal fun typedName(typed: String): String = typed.trim().lowercase(java.util.Locale.ROOT)

/** Shows a field's text in lower case; a letter whose lower case is longer is left as typed, so offsets stay put. */
internal fun lowerCaseShown(text: String): String = buildString(text.length) {
    for (c in text) append(c.lowercase(java.util.Locale.ROOT).singleOrNull() ?: c)
}

private val LowerCaseShown = androidx.compose.ui.text.input.VisualTransformation { text ->
    androidx.compose.ui.text.input.TransformedText(
        androidx.compose.ui.text.AnnotatedString(lowerCaseShown(text.text)),
        androidx.compose.ui.text.input.OffsetMapping.Identity,
    )
}
