package io.github.keplersj.selkie.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.keplersj.selkie.engine.engineEnvFrom
import io.github.keplersj.selkie.service.Operation
import io.github.keplersj.selkie.service.ServiceState
import io.github.keplersj.selkie.storage.ContainerUse
import io.github.keplersj.selkie.storage.StorageUsage
import io.github.keplersj.selkie.trust.Publishers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What the image detail screen says, apart from layout. */
internal object ImageDetailText {
    /** `2 versions kept · 3.6 GB`, for one container's copy of the system. */
    fun kept(use: ContainerUse?): String = when {
        use == null -> "Measuring…"
        else -> (if (use.versions == 1) "1 version kept" else "${use.versions} versions kept") + " · " + formatBytes(use.system)
    }

    /** Who signed it, by the engine's list. An image a person installed unchecked is unsigned whatever the list says. */
    fun signer(publisher: Publishers.Entry?, unsigned: Boolean): String = when {
        unsigned || publisher == null -> "Unsigned"
        else -> "From ${Publishers.name(publisher)}, on Selkie's list"
    }

    fun signerDetail(publisher: Publishers.Entry?, unsigned: Boolean): String = when {
        unsigned && publisher != null -> "${Publishers.name(publisher)} is on Selkie's list, but this copy was installed without its signature being checked."
        publisher == null -> "Nobody on Selkie's list signs this image, so Selkie can't say who made it."
        else -> Publishers.check(publisher) + ". Checked at install and at every update."
    }

    /** `It can't be removed while default and work use it` */
    fun cantRemove(users: List<String>): String = "It stays while " + when (users.size) {
        1 -> "${users[0]} uses it"
        else -> users.dropLast(1).joinToString(", ") + " and ${users.last()} use it"
    }
}

/**
 * One image (canvas: Phone-ImageDetail): who signed it, what it takes for each container that uses
 * it, and making another container from it. [use] is each container's measure, or null while measured.
 */
@Composable
fun ImageDetailContent(
    entry: ImageEntry,
    publisher: Publishers.Entry?,
    use: Map<String, ContainerUse>?,
    enabled: Boolean,
    onOpenContainer: (String) -> Unit,
    onNewContainer: () -> Unit,
    onPublishers: () -> Unit,
    onBack: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column(Modifier.widthIn(max = 840.dp).fillMaxWidth().align(Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(entry.title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                TextButton(onClick = onBack) { Text("Done") }
            }
            Text(entry.ref, style = MonoStyle, color = cs.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp))
            val unsigned = entry.unsigned || publisher == null
            Row(Modifier.padding(horizontal = 4.dp)) {
                StatusChip(ImageDetailText.signer(publisher, entry.unsigned), tone = if (unsigned) ChipTone.Bad else ChipTone.Ok,
                    icon = if (unsigned) SelkieIcons.Warn else SelkieIcons.Shield)
            }

            SectionTitle("On this device", Modifier.padding(top = 8.dp))
            Group {
                for (name in entry.usedBy) GroupItem(name,
                    supporting = ImageDetailText.kept(if (use == null) null else use[name] ?: ContainerUse(name, 0, 0, 0)),
                    leading = { ContainerMark(name, size = 40.dp) },
                    trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) },
                    onClick = { onOpenContainer(name) }, onClickLabel = "Open the container")
            }
            MutedText("Each container keeps its running version and one to go back to. Downloaded layers are stored once " +
                "however many containers use them.", Modifier.padding(horizontal = 4.dp))

            SectionTitle("Do", Modifier.padding(top = 8.dp))
            Group {
                GroupItem("Create another container from it", supporting = "Nothing more to download",
                    leading = { Icon(SelkieIcons.Plus, contentDescription = null) },
                    trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) },
                    onClick = if (enabled) onNewContainer else null)
                GroupItem(ImageDetailText.cantRemove(entry.usedBy),
                    supporting = "Remove the container, or change its image, and Clean up frees what nothing uses.",
                    leading = { Icon(SelkieIcons.Info, contentDescription = null) })
            }

            SectionTitle("Who signed it", Modifier.padding(top = 8.dp))
            Group {
                GroupItem(ImageDetailText.signer(publisher, entry.unsigned),
                    supporting = ImageDetailText.signerDetail(publisher, entry.unsigned),
                    leading = { Icon(if (unsigned) SelkieIcons.Warn else SelkieIcons.Shield, contentDescription = null) },
                    trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) },
                    onClick = onPublishers, onClickLabel = "Trusted publishers")
            }
        }
    }
}

@Composable
fun ImageDetailScreen(state: ServiceState, ref: String, onOpenContainer: (String) -> Unit, onNewContainer: (String) -> Unit,
                      onPublishers: () -> Unit, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val entry = imageEntries(state).firstOrNull { it.ref == ref }
    if (entry == null) {
        // Its last container was removed while this was open.
        androidx.compose.runtime.LaunchedEffect(Unit) { onBack() }
        return
    }
    val loaded by produceState<Pair<Publishers.Entry?, Map<String, ContainerUse>>?>(null, ref) {
        value = withContext(Dispatchers.IO) {
            val root = engineEnvFrom(ctx, dns = emptyList()).droidcRoot
            Publishers.covering(Publishers.read(root), ref) to StorageUsage.measure(root, null).containers.associateBy { it.name }
        }
    }
    ImageDetailContent(entry, loaded?.first, loaded?.second, enabled = state.operation !is Operation.Running,
        onOpenContainer = onOpenContainer, onNewContainer = { onNewContainer(ref) }, onPublishers = onPublishers, onBack = onBack)
}
