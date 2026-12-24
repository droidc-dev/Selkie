package io.github.keplersj.selkie.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.runtime.setValue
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

    /** What it opens to: its desktop, or a terminal only. Null for an image Selkie doesn't list. */
    fun desktop(ref: String): String? = ImageCatalog.tunedForRef(ref)?.let { if (it.terminalOnly) "Terminal only" else "Desktop" }
        ?: ImageCatalog.listed.firstOrNull { it.ref == ref }?.chips?.firstOrNull()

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
@OptIn(ExperimentalLayoutApi::class)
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
    onChangeImage: (String) -> Unit = {},
    /** What a registry said last, and asking it again. */
    news: io.github.keplersj.selkie.service.ImageNews? = null,
    checking: Boolean = false,
    onCheck: () -> Unit = {},
    /** What removing each container's kept version frees; a container that isn't in it can't be asked. */
    dropping: Map<String, Long> = emptyMap(),
    onDrop: (String) -> Unit = {},
    dropError: String? = null,
) {
    var drop by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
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
            val known = ImageCatalog.tunedForRef(entry.ref)
            FlowRow(Modifier.padding(horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusChip(ImageDetailText.signer(publisher, entry.unsigned), tone = if (unsigned) ChipTone.Bad else ChipTone.Ok,
                    icon = if (unsigned) SelkieIcons.Warn else SelkieIcons.Shield)
                StatusChip(if (known != null) "Made for Selkie" else "Not tuned")
                ImageDetailText.desktop(entry.ref)?.let { StatusChip(it) }
            }

            SectionTitle("On this device", Modifier.padding(top = 8.dp))
            Group {
                for (name in entry.usedBy) GroupItem(name,
                    supporting = ImageDetailText.kept(if (use == null) null else use[name] ?: ContainerUse(name, 0, 0, 0)),
                    leading = { ContainerMark(name, size = 40.dp) },
                    trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) },
                    onClick = { onOpenContainer(name) }, onClickLabel = "Open the container")
            }
            if (entry.versions.isNotEmpty()) Group {
                for (v in entry.versions) GroupItem(
                    (shortDate(v.deployment.created) ?: "Version " + v.deployment.shortDigest) + if (v.current) ", in use" else ", kept",
                    supporting = if (v.current) "${v.container} runs it" else "Kept so ${v.container} can go back",
                    leading = { Icon(if (v.current) SelkieIcons.Check else SelkieIcons.Rollback, contentDescription = null) },
                    trailing = if (v.current || v.container !in dropping) null else ({
                        TextButton(onClick = { drop = v.container }, enabled = enabled) { Text("Remove…") } }))
            }
            dropError?.let { MutedText("Couldn't remove it: $it", Modifier.padding(horizontal = 4.dp)) }
            MutedText("Each container keeps its running version and one to go back to. Downloaded layers are stored once " +
                "however many containers use them.", Modifier.padding(horizontal = 4.dp))

            SectionTitle("Do", Modifier.padding(top = 8.dp))
            Group {
                GroupItem("Create another container from it", supporting = "Nothing more to download",
                    leading = { Icon(SelkieIcons.Plus, contentDescription = null) },
                    trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) },
                    onClick = if (enabled) onNewContainer else null)
                GroupItem("Check for a newer version",
                    supporting = when {
                        checking -> "Asking the registry…"
                        news == null -> "Installs nothing"
                        entry.versions.any { it.current && news.differsFrom(it.deployment.manifestDigest) } ->
                            "A newer version was published. Update it from the container's Updates tab."
                        else -> "You have the newest version · checked ${whenText(news.checkedAt).replaceFirstChar { it.lowercase() }}"
                    },
                    leading = { Icon(SelkieIcons.Upgrade, contentDescription = null) },
                    onClick = if (checking) null else onCheck)
                for (name in entry.usedBy) GroupItem("Change $name's image",
                    leading = { Icon(SelkieIcons.ChangeImage, contentDescription = null) },
                    trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) },
                    onClick = if (enabled) ({ onChangeImage(name) }) else null)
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
    drop?.let { name ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { drop = null },
            title = { Text("Remove the version $name can go back to?") },
            text = { Text("Frees ${formatBytes(dropping[name] ?: 0)}. If the version it runs now breaks, $name can't go back until it is updated again. Its files stay.") },
            confirmButton = { TextButton(onClick = { drop = null; onDrop(name) },
                colors = androidx.compose.material3.ButtonDefaults.textButtonColors(contentColor = cs.error)) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { drop = null }) { Text("Cancel") } })
    }
}

@Composable
fun ImageDetailScreen(state: ServiceState, ref: String, onOpenContainer: (String) -> Unit, onNewContainer: (String) -> Unit,
                      onPublishers: () -> Unit, onBack: () -> Unit, onChangeImage: (String) -> Unit = {}, onCheck: () -> Unit = {},
                      plan: suspend (String) -> Long? = { null }, onDrop: (String, (String?) -> Unit) -> Unit = { _, _ -> }) {
    val ctx = LocalContext.current
    var round by androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(0) }
    var dropError by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    val records by produceState(emptyList<io.github.keplersj.selkie.storage.KeptVersion>(), ref, round, state.status) {
        value = withContext(Dispatchers.IO) { io.github.keplersj.selkie.storage.ImageRecords.read(engineEnvFrom(ctx, dns = emptyList()).droidcRoot) }
    }
    val dropping by produceState(emptyMap<String, Long>(), records) {
        value = records.filter { !it.current && it.deployment.imageRef == ref }.mapNotNull { v -> plan(v.container)?.let { v.container to it } }.toMap()
    }
    val entry = imageEntries(state, records).firstOrNull { it.ref == ref }
    if (entry == null) {
        // Its last container was removed while this was open.
        androidx.compose.runtime.LaunchedEffect(Unit) { onBack() }
        return
    }
    val loaded by produceState<Pair<Publishers.Entry?, Map<String, ContainerUse>>?>(null, ref, round) {
        value = withContext(Dispatchers.IO) {
            val root = engineEnvFrom(ctx, dns = emptyList()).droidcRoot
            Publishers.covering(Publishers.read(root), ref) to StorageUsage.measure(root, null).containers.associateBy { it.name }
        }
    }
    ImageDetailContent(entry, loaded?.first, loaded?.second, enabled = state.operation !is Operation.Running,
        onOpenContainer = onOpenContainer, onNewContainer = { onNewContainer(ref) }, onPublishers = onPublishers, onBack = onBack,
        onChangeImage = onChangeImage, news = state.news[ref], checking = state.checkingUpdates, onCheck = onCheck,
        dropping = dropping, onDrop = { name -> dropError = null; onDrop(name) { dropError = it; round++ } }, dropError = dropError)
}
