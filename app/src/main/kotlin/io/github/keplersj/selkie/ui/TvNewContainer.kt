package io.github.keplersj.selkie.ui

import android.os.Build
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.keplersj.selkie.engine.EngineEnv

// The TV-New artboard: the picker as two rows a D-pad walks, instead of the touch screen's grid and name field.
// Choosing an image asks once, then creates a container named after it.

/**
 * What a TV still lacks for an image: a terminal-only image needs a keyboard, a desktop needs a pointer, unless it is made
 * for a TV ([forTv]). Null when
 * [inputs] already has it.
 */
internal fun tvImageNeed(terminalOnly: Boolean, inputs: TvInputs, forTv: Boolean = false): String? = when {
    forTv -> null
    terminalOnly -> "Needs a keyboard".takeIf { !inputs.keyboard }
    else -> "Needs a pointer".takeIf { !inputs.pointer }
}

/** The Pinniped OS row (what fits a TV, then what can be installed) and the variants left for the "More" card. */
internal fun tvTunedRows(variants: List<TunedVariant> = ImageCatalog.tuned): Pair<List<TunedVariant>, List<TunedVariant>> =
    ImageCatalog.orderedFor(DeviceClass.Tv, variants).partition {
        DeviceClass.Tv in it.fits || it.ready && (it.anyDevice || DeviceClass.Desktop in it.fits)
    }

/** The most images side by side in the TV picker. */
private const val TV_ROW = 5

/** "Ringed, Baikal and Weddell are for other devices". */
internal fun tvMoreLine(names: List<String>): String = when (names.size) {
    1 -> "${names[0]} is for other devices"
    else -> "${names.dropLast(1).joinToString(", ")} and ${names.last()} are for other devices"
}

/** A featured distro's family: "Pocketblue" for Pocketblue GNOME and Pocketblue Phosh. */
internal fun tvFamilies(images: List<KnownImage>): Map<String, List<KnownImage>> =
    images.groupBy { it.title.substringBefore(' ') }

/**
 * The name for a new container, which the TV picker doesn't ask for: droidc's default for the first one,
 * otherwise the image's name, numbered until it's free.
 */
internal fun tvContainerName(title: String, existing: List<String>): String {
    if (existing.isEmpty()) return EngineEnv.DEFAULT_CONTAINER
    val base = title.lowercase()
        .map { if (it in 'a'..'z' || it in '0'..'9' || it == '_' || it == '.') it else '-' }
        .joinToString("").split('-').filter { it.isNotEmpty() }.joinToString("-")
        .trim('.', '_').take(EngineEnv.MAX_CONTAINER_NAME).trimEnd('-', '.', '_')
        .takeIf { EngineEnv.isValidContainerName(it) } ?: "linux"
    return generateSequence(1) { it + 1 }.map { n ->
        if (n == 1) base else "$n".let { base.take(EngineEnv.MAX_CONTAINER_NAME - it.length - 1) + "-" + it }
    }.first { it !in existing }
}

@Composable
fun TvNewContainerScreen(
    existing: List<String>,
    onCreate: (name: String, ref: String, insecure: Boolean) -> Unit,
    modifier: Modifier = Modifier,
    /** The name a failed attempt used, kept for the retry. */
    initialName: String? = null,
    /** An image already chosen, as Images' Container button passes. */
    initialRef: String? = null,
    inputs: TvInputs = TvInputs(),
    free: Long = freeBytes(),
    variants: List<TunedVariant> = ImageCatalog.tuned,
    arch: String? = Arch.of(Build.SUPPORTED_ABIS.toList()),
    unsignedLowers: List<String>? = null,
    /** Set on a metered connection: creates it once Wi-Fi is there. */
    onCreateOnWifi: ((name: String, ref: String) -> Unit)? = null,
) {
    var chosenRef by rememberSaveable { mutableStateOf(initialRef) }
    var family by rememberSaveable { mutableStateOf<String?>(null) }
    var chooseTagFor by rememberSaveable { mutableStateOf<String?>(null) }
    var typing by rememberSaveable { mutableStateOf(false) }
    val (tuned, other) = tvTunedRows(variants)
    val families = tvFamilies(ImageCatalog.featuredFor(DeviceClass.Tv, arch))
    val start = (ImageCatalog.defaultSelection(DeviceClass.Tv, variants) as? ImageSelection.Tuned)?.name
    val first = remember { FocusRequester() }
    fun focus(isStart: Boolean) = if (isStart) Modifier.focusRequester(first) else Modifier

    Column(modifier.fillMaxSize().padding(horizontal = TV_H, vertical = TV_V).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            Text("New container", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
            MutedText("${formatBytes(free)} free")
        }

        // At most [TV_ROW] cards in a row, so that names fit on them. Null is the "More" card.
        val rows = (tuned + if (other.isEmpty()) emptyList() else listOf(null)).chunked(TV_ROW)
        rows.forEachIndexed { i, row ->
            TvPickerSection("Pinniped OS".takeIf { i == 0 }) {
                for (v in row) {
                    // Not a button: nothing on this TV can be done with them.
                    if (v == null) Column(Modifier.weight(1f).fillMaxHeight()
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, TV_CARD).padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("More", style = MaterialTheme.typography.titleMedium)
                        MutedText(tvMoreLine(other.map { it.name }))
                    } else TvImage(v.name, v.summary, Modifier.weight(1f).then(focus(v.name == start)),
                        enabled = v.ready, outlined = !v.ready,
                        onClick = { if (v.alternateTags.isEmpty()) chosenRef = v.ref else chooseTagFor = v.name }) {
                        if (DeviceClass.Tv in v.fits) StatusChip("Fits this TV", tone = ChipTone.Ok)
                        if (!v.ready) PlannedChip("Coming later")
                        else {
                            tvImageNeed(v.terminalOnly, inputs, DeviceClass.Tv in v.fits)?.let { StatusChip(it) }
                            if (!v.signed) StatusChip("Unsigned", tone = ChipTone.Bad)
                        }
                    }
                }
                // Keeps a short last row's cards as wide as the rows above.
                if (rows.size > 1) repeat(TV_ROW - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }

        TvPickerSection("Featured distros and other bootc images") {
            for (k in ImageCatalog.known) {
                val need = tvImageNeed(k.terminalOnly, inputs)
                TvImage(k.title, listOfNotNull(k.chips.first(), "not tuned", need?.lowercase()).joinToString(" · "),
                    Modifier.weight(1f).then(focus(start == null && k == ImageCatalog.known.first())),
                    onClick = { chosenRef = k.ref }) {
                    if (!k.signed) StatusChip("Unsigned", tone = ChipTone.Bad)
                }
            }
            for ((name, images) in families) {
                TvImage(name, if (images.size == 1) images[0].chips.first() else "Choose a variant",
                    Modifier.weight(1f), onClick = { if (images.size == 1) chosenRef = images[0].ref else family = name })
            }
            TvImage("Any other image", "Type its address with the remote, or with your phone as a keyboard", Modifier.weight(1.4f), outlined = true, badge = false,
                onClick = { typing = true })
        }

        MutedText("Left and right move along a row, up and down between rows, Back closes.")
    }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }

    variants.firstOrNull { it.name == chooseTagFor }?.let { variant ->
        TvDialog(title = "${variant.name} image tag", onDismiss = { chooseTagFor = null }) { focused ->
            variant.tagChoices.forEachIndexed { i, tag ->
                TvButton(if (i == 0) "$tag (recommended)" else tag, onClick = {
                    chooseTagFor = null
                    chosenRef = variant.refForTag(tag)
                }, modifier = if (i == 0) Modifier.focusRequester(focused) else Modifier)
            }
        }
    }

    families[family]?.let { images ->
        TvDialog(title = "$family variants", onDismiss = { family = null }) { focused ->
            images.forEachIndexed { i, k ->
                TvButton(k.title.substringAfter(' ') + if (k.signed) "" else " (unsigned)",
                    onClick = { family = null; chosenRef = k.ref },
                    modifier = if (i == 0) Modifier.focusRequester(focused) else Modifier)
            }
        }
    }

    if (typing) TvDialog(title = "Any other image", onDismiss = { typing = false }) { focused ->
        TvAddressEntry(focused, variants) { typing = false; chosenRef = it }
    }

    val chosen = chosenRef?.let {
        ImageCatalog.resolve(ImageCatalog.selectionFor(it, DeviceClass.Tv, variants), it, variants)
    }
    chosen?.let { resolved ->
        val name = initialName?.takeIf { containerNameProblem(it, existing) == null && it.isNotEmpty() }
            ?: tvContainerName(resolved.title, existing)
        if (!resolved.signed) {
            UnsignedDialog(resolved.title,
                onConfirm = { chosenRef = null; onCreate(name, resolved.ref, true) },
                onDismiss = { chosenRef = null }, lowers = unsignedLowers)
        } else {
            TvDialog(title = createLabel(resolved) + "?", onDismiss = { chosenRef = null }) { focused ->
                Text("A new container called $name. ${formatBytes(free)} free, and images are a few gigabytes. " +
                    "The signature is checked before anything is downloaded.")
                if (onCreateOnWifi != null) TvButton("Wait for Wi-Fi", { chosenRef = null; onCreateOnWifi(name, resolved.ref) },
                    Modifier.focusRequester(focused), primary = true)
                TvButton(if (onCreateOnWifi != null) "Download on this connection" else "Create",
                    { chosenRef = null; onCreate(name, resolved.ref, false) },
                    if (onCreateOnWifi != null) Modifier else Modifier.focusRequester(focused), primary = onCreateOnWifi == null)
                TvButton("Cancel", { chosenRef = null })
            }
        }
    }
}

/** The address field and its button, apart from the dialog so a test can drive them. */
@Composable
internal fun TvAddressEntry(
    focused: FocusRequester,
    variants: List<TunedVariant> = ImageCatalog.tuned,
    onContinue: (ref: String) -> Unit,
) {
    var address by rememberSaveable { mutableStateOf("") }
    val resolved = ImageCatalog.resolve(ImageSelection.Custom, address, variants)
    // Done continues too, so a remote need not find its way from the field to the button.
    val proceed = { resolved?.let { onContinue(it.ref) }; Unit }
    OutlinedTextField(address, { address = it }, Modifier.fillMaxWidth().focusRequester(focused),
        singleLine = true, label = { Text("Container image address") },
        placeholder = { Text("registry.example/name:tag", style = MonoStyle) },
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { proceed() }))
    TvButton("Continue", proceed, primary = true, enabled = resolved != null)
}

private val TV_CARD = RoundedCornerShape(20.dp)

@Composable
private fun TvPickerSection(title: String?, cards: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (title != null) Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(12.dp),
            content = cards)
    }
}

@Composable
private fun TvImage(
    title: String,
    line: String,
    modifier: Modifier,
    onClick: () -> Unit,
    enabled: Boolean = true,
    outlined: Boolean = false,
    badge: Boolean = true,
    chips: @Composable () -> Unit = {},
) {
    TvFocusable(onClick, modifier.fillMaxHeight(), shape = TV_CARD, enabled = enabled, outlined = outlined,
        color = if (outlined) Color.Transparent else MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (badge) ImageBadge(title, size = 32.dp)
                Text(title, style = MaterialTheme.typography.titleMedium)
            }
            MutedText(line)
            chips()
        }
    }
}

/** A dialog whose contents are stacked remote-friendly controls; [focused] goes on the one to start from. */
@Composable
private fun TvDialog(title: String, onDismiss: () -> Unit, content: @Composable (focused: FocusRequester) -> Unit) {
    val focused = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                content(focused)
                LaunchedEffect(Unit) { runCatching { focused.requestFocus() } }
            }
        },
        confirmButton = {},
    )
}
