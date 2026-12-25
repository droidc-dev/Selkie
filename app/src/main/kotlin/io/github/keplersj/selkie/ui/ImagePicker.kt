package io.github.keplersj.selkie.ui

import androidx.compose.ui.platform.LocalContext
import io.github.keplersj.selkie.service.WatchLink
import io.github.keplersj.selkie.watch.WatchImages
import android.content.res.Configuration
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

/** The device class of the current window, from its size and UI mode. */
@Composable
@ReadOnlyComposable
fun currentDeviceClass(): DeviceClass = deviceClassOf(LocalConfiguration.current)

/** The device class for a configuration, from its size and UI mode. */
fun deviceClassOf(c: Configuration): DeviceClass {
    return when (c.uiMode and Configuration.UI_MODE_TYPE_MASK) {
        Configuration.UI_MODE_TYPE_TELEVISION -> DeviceClass.Tv
        Configuration.UI_MODE_TYPE_CAR -> DeviceClass.Car
        Configuration.UI_MODE_TYPE_WATCH -> DeviceClass.Watch
        Configuration.UI_MODE_TYPE_VR_HEADSET -> DeviceClass.Xr
        else -> deviceClassForWidth(c.screenWidthDp)
    }
}

/** Compact width is a phone, medium a fold or small tablet, expanded a tablet, and very wide a desktop window. */
fun deviceClassForWidth(widthDp: Int): DeviceClass = when {
    widthDp < 600 -> DeviceClass.Phone
    widthDp < 840 -> DeviceClass.Foldable
    widthDp < 1440 -> DeviceClass.Tablet
    else -> DeviceClass.Desktop
}

/**
 * The image picker: the image Selkie recommends for this device, the others that work here, and a closed "More
 * images" with the ones that aren't ready, the featured distros that run on this device's [arch], other bootc
 * images Selkie knows, and any other address. The cards of a group are one radio group, so TalkBack reads each as
 * "radio button, selected/not selected, n of m".
 */
@Composable
fun ImagePicker(
    selection: ImageSelection,
    onSelect: (ImageSelection) -> Unit,
    customRef: String,
    onCustomRef: (String) -> Unit,
    modifier: Modifier = Modifier,
    device: DeviceClass = currentDeviceClass(),
    variants: List<TunedVariant> = ImageCatalog.tuned,
    arch: String? = Arch.of(Build.SUPPORTED_ABIS.toList()),
    /** Download sizes by address, as the registries say; an image not in it shows none. */
    sizes: Map<String, Long> = emptyMap(),
    /** How many cards sit side by side, where the picker shares the width with something else. */
    columns: Int? = null,
    /** Whether "More images" starts open; it always does when the choice is in there. */
    all: Boolean = false,
    onMore: () -> Unit = {},
) {
    val cols = columns ?: ImageCatalog.columns(device)
    val groups = ImageCatalog.groups(device, variants)
    val tuned = selection as? ImageSelection.Tuned
    val inMore = tuned == null || groups.notReady.any { it.name == tuned.name }
    var opened by rememberSaveable { mutableStateOf(all || inMore) }
    val open = opened || inMore
    LaunchedEffect(open) { if (open) onMore() }

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val selectedVariant = variants.firstOrNull { it.name == tuned?.name }
        val unavailable = tuned != null && selectedVariant?.availableRef(tuned.ref) == null
        if (unavailable) {
            val tag = tuned.ref?.substringAfterLast(':')
            val label = if (tag == null) tuned.name else "${tuned.name}: $tag"
            val action = if (selectedVariant?.ready == true) "Select ${tuned.name} again to use its recommended tag."
                else "Choose another image."
            MutedText("$label is unavailable in this catalog. $action")
        }
        val card: @Composable (TunedVariant) -> Unit = { v ->
            val selected = tuned?.name == v.name
            val recommended = v == groups.recommended
            PickerCard(
                title = v.name, subtitle = v.summary, mono = false, selected = selected, enabled = v.ready,
                size = v.ref?.takeIf { v.ready }?.let { sizes[it] },
                onClick = { if (!selected || unavailable || tuned.ref == null) onSelect(ImageSelection.Tuned(v.name, v.ref)) },
                chips = {
                    if (device in v.fits) StatusChip("Fits this device", tone = ChipTone.Ok)
                    StatusChip(v.forText)
                    when {
                        v.ref == null -> PlannedChip("Coming later")
                        !v.starts -> StatusChip("Doesn't start here yet", tone = ChipTone.Bad)
                        !v.signed -> StatusChip("Unsigned", tone = ChipTone.Bad)
                        else -> {
                            StatusChip("Signed", icon = SelkieIcons.Shield)
                            if (recommended) StatusChip("Starts on this kind of device", icon = SelkieIcons.Check)
                        }
                    }
                },
            )
            if (selected && !unavailable) {
                val existingTag = tuned.ref?.substringAfterLast(':')
                val choices = (v.tagChoices + listOfNotNull(v.plainTag, existingTag)).distinct()
                if (choices.size > 1) ImageTagPicker(choices, existingTag, v::tagNote) { tag ->
                    v.refForTag(tag)?.let { onSelect(ImageSelection.Tuned(v.name, it)) }
                }
            }
        }

        groups.recommended?.let { rec ->
            PickerHeading("Recommended for this ${deviceNoun(device)}", "Pinniped OS, built for Selkie")
            Grid(1, listOf(rec)) { card(it) }
        }
        MutedText(ImageCatalog.recommendation(device, variants), Modifier.padding(horizontal = 4.dp))
        if (groups.also.isNotEmpty()) {
            SectionTitle("Also works here", Modifier.padding(top = 8.dp))
            Grid(cols, groups.also) { card(it) }
        }

        val featured = ImageCatalog.featuredFor(device, arch)
        if (!open) Group {
            GroupItem("More images",
                supporting = listOfNotNull(
                    groups.notReady.takeIf { it.isNotEmpty() }
                        ?.let { "Not ready yet: " + ImageCatalog.shortNames(it.map(TunedVariant::name)) },
                    if (featured.isEmpty()) null else "Pocketblue and TunaOS",
                    ImageCatalog.known.joinToString { it.title }, "or any address").joinToString(" · "),
                leading = { Icon(SelkieIcons.Images, contentDescription = null) },
                trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) },
                onClick = { opened = true }, onClickLabel = "Show more images")
        } else {
            if (groups.notReady.isNotEmpty()) {
                PickerHeading("Pinniped OS, not ready yet", "Can't be chosen")
                Grid(cols, groups.notReady) { card(it) }
            }
            if (featured.isNotEmpty()) {
                PickerHeading("Featured distros", "Pocketblue and TunaOS")
                Grid(cols, featured) { k -> KnownCard(k, selection, onSelect, fits = device in k.fits, size = sizes[k.ref]) }
            }

            SectionTitle("Other bootc images", Modifier.padding(top = 8.dp))
            Grid(cols, ImageCatalog.known) { k -> KnownCard(k, selection, onSelect, fits = false, size = sizes[k.ref]) }

            SectionTitle("Any other image", Modifier.padding(top = 8.dp))
            AnyImage(selection, onSelect, customRef, onCustomRef)
        }
    }
}

/** "phone", for "Recommended for this phone". */
internal fun deviceNoun(d: DeviceClass): String = when (d) {
    DeviceClass.Phone -> "phone"
    DeviceClass.Foldable -> "foldable"
    DeviceClass.Tablet -> "tablet"
    DeviceClass.Desktop -> "window"
    DeviceClass.Xr -> "headset"
    DeviceClass.Tv -> "TV"
    DeviceClass.Car -> "car"
    DeviceClass.Watch -> "watch"
}

/** The note goes under the title where both don't fit on one line, as on a phone. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PickerHeading(title: String, note: String) {
    FlowRow(Modifier.fillMaxWidth().padding(top = 8.dp, start = 4.dp, end = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
        SectionTitle(title, Modifier.padding(end = 8.dp))
        Text(note, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun AnyImage(selection: ImageSelection, onSelect: (ImageSelection) -> Unit, customRef: String, onCustomRef: (String) -> Unit) {
    val customSelected = selection == ImageSelection.Custom
    Column {
        OutlinedTextField(
            value = customRef,
            onValueChange = { onCustomRef(it); if (it.isNotBlank()) onSelect(ImageSelection.Custom) },
            modifier = Modifier.fillMaxWidth().onFocusChanged {
                if (it.isFocused && customRef.isNotBlank()) onSelect(ImageSelection.Custom)
            },
            label = { Text("Container image address") },
            placeholder = { Text("registry.example/name:tag", style = MonoStyle) },
            textStyle = MonoStyle.copy(fontSize = MaterialTheme.typography.bodyLarge.fontSize),
            singleLine = true,
            shape = MaterialTheme.shapes.small,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false,
                keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
            supportingText = {
                Text(if (customSelected) "Selected. Its signature is checked before anything is downloaded."
                    else "Any bootc image. Its signature is checked before anything is downloaded.")
            },
        )
        // A watch has no keyboard worth the name: its New container screen can wait for an address from here.
        val address = WatchImages.address(customRef)
        if (WatchLink.SUPPORTED && address != null) {
            val ctx = LocalContext.current
            var sent by remember(address) { mutableStateOf<String?>(null) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = {
                    WatchLink.sendImage(ctx, address) { n ->
                        sent = if (n == 0) "No watch in reach." else "Sent. The watch takes it while its Send from phone screen is open."
                    }
                }) { Text("Send to watch") }
                sent?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
    }
}

@Composable
private fun ImageTagPicker(tags: List<String>, selectedTag: String?, note: (String) -> String, onSelect: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val recommended = tags.first()
    Box {
        TextButton(onClick = { open = true }) { Text("Tag: ${selectedTag ?: recommended}") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (tag in tags) {
                DropdownMenuItem(
                    text = {
                        Column(Modifier.padding(vertical = 6.dp)) {
                            Text(tag, style = MonoStyle)
                            MutedText(note(tag))
                        }
                    },
                    onClick = {
                        open = false
                        onSelect(tag)
                    },
                )
            }
        }
    }
}

@Composable
private fun KnownCard(k: KnownImage, selection: ImageSelection, onSelect: (ImageSelection) -> Unit, fits: Boolean, size: Long?) {
    PickerCard(
        title = k.title, subtitle = k.ref, mono = true, selected = selection == ImageSelection.Known(k.id),
        enabled = true, size = size, badge = k.title, onClick = { onSelect(ImageSelection.Known(k.id)) },
        chips = {
            if (fits) StatusChip("Fits this device", tone = ChipTone.Ok)
            for (c in k.chips) StatusChip(c, tone = if (c == "Unsigned") ChipTone.Bad else ChipTone.Neutral)
            k.madeFor?.let { StatusChip("Made for $it") }
        },
    )
}

@Composable
private fun <T> Grid(cols: Int, items: List<T>, cell: @Composable (T) -> Unit) {
    Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (row in items.chunked(cols)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (item in row) Column(Modifier.weight(1f)) { cell(item) }
                repeat(cols - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PickerCard(
    title: String, subtitle: String, mono: Boolean, selected: Boolean, enabled: Boolean,
    onClick: () -> Unit, chips: @Composable () -> Unit, size: Long? = null, badge: String = title,
) {
    val shape = RoundedCornerShape(20.dp)
    SelkieCard(
        Modifier.fillMaxWidth().selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick),
        tone = when { selected -> CardTone.Selected; enabled -> CardTone.Default; else -> CardTone.Outlined },
        shape = shape,
    ) {
        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            // The card is the radio button; this one only draws its state.
            RadioButton(selected = selected, onClick = null, enabled = enabled)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                MutedText(subtitle, style = if (mono) MonoStyle else MaterialTheme.typography.bodyMedium)
                if (size != null) MutedText("${formatBytes(size)} to download")
            }
            ImageBadge(badge, size = 48.dp)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { chips() }
    }
}
