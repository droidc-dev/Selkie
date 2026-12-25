package io.github.keplersj.selkie.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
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
import io.github.keplersj.selkie.service.ServiceState
import io.github.keplersj.selkie.trust.Publishers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** `used by default and work`, or `not in use`. [users] maps an image address to the containers on it. */
internal fun publisherUse(row: Publishers.Row, users: Map<String, List<String>>): String {
    val names = row.images.flatMap { users[it].orEmpty() }.distinct()
    return when {
        names.isEmpty() -> "Not in use"
        else -> "Used by " + names.joinToString(", ")
    }
}

/**
 * Who Selkie accepts image signatures from, as the engine's list stands, and the installed images
 * nobody on it signed. [view] is null while the list is read.
 */
@Composable
fun PublishersContent(
    view: Publishers.View?,
    /** The containers on each installed image address. */
    users: Map<String, List<String>>,
    onIntegrations: () -> Unit,
    onBack: () -> Unit,
) {
    Column(Modifier.fillMaxSize().pageScroll().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column(Modifier.widthIn(max = 840.dp).fillMaxWidth().align(Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Trusted publishers", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                TextButton(onClick = onBack) { Text("Done") }
            }
            MutedText("Selkie checks every image's signature against this list, at install and at every update. " +
                "Trusted says who made an image. It is not a check of what is inside.", Modifier.padding(horizontal = 4.dp))

            if (view != null && view.listed.isEmpty()) SelkieCard(Modifier.fillMaxWidth(), tone = CardTone.Outlined) {
                Text("No list yet", style = MaterialTheme.typography.titleMedium)
                MutedText("The engine writes its list when the first container is installed.")
            }
            if (view != null && view.listed.isNotEmpty()) {
                SectionTitle("On the list", Modifier.padding(top = 8.dp))
                Group {
                    for (row in view.listed) GroupItem(Publishers.name(row.entry),
                        supporting = Publishers.scope(row.entry) + " · " + Publishers.check(row.entry) + " · " + publisherUse(row, users) +
                            if (row.images.isEmpty()) "" else " · ${row.images.size} image" + if (row.images.size == 1) "" else "s",
                        leading = { ContainerMark(Publishers.name(row.entry), size = 40.dp) },
                        trailing = { if (row.images.isNotEmpty()) StatusChip("In use", tone = ChipTone.Ok, icon = SelkieIcons.Shield) })
                }
            }
            // The unsigned images Selkie offers belong here too: their publishers sign nothing Selkie can check.
            val offered = ImageCatalog.listed.filter { !it.signed && view != null && it.ref !in view.unlisted }
                .groupBy { if (it.ref.startsWith(TunaOs.REGISTRY)) "TunaOS" else it.title }
            if (view != null && (view.unlisted.isNotEmpty() || view.listed.isNotEmpty())) {
                SectionTitle("Not on the list", Modifier.padding(top = 8.dp))
                Group {
                    for ((name, images) in offered) GroupItem(name,
                        supporting = "Selkie can't check a signature on ${if (images.size == 1) "it" else "its ${images.size} images here"}, " +
                            "and asks before you use one",
                        leading = { ContainerMark(name, size = 40.dp) },
                        trailing = { StatusChip("Unsigned", tone = ChipTone.Bad, icon = SelkieIcons.Warn) })
                    for (ref in view.unlisted) GroupItem(imageTitle(ref),
                        supporting = Publishers.repository(ref) + " · Used by " + users[ref].orEmpty().joinToString(", "),
                        leading = { ContainerMark(imageTitle(ref), size = 40.dp) },
                        trailing = { StatusChip("Unsigned", tone = ChipTone.Bad, icon = SelkieIcons.Warn) })
                }
                MutedText("While an unsigned image is installed, no container is shared anything from Android.",
                    Modifier.padding(horizontal = 4.dp))
            }

            SectionTitle("The list comes with Selkie", Modifier.padding(top = 8.dp))
            Group {
                GroupItem("You can't add a publisher here",
                    supporting = "An image from anyone else counts as unsigned, and Selkie asks before you add one. The " +
                        "list changes only when Selkie is updated.")
                GroupItem("Selkie puts the list back before every download",
                    supporting = "Without root mode a container can reach Selkie's files, this list among them. " +
                        "A change made from inside one is undone before the next image is checked. Only install " +
                        "images you trust: root mode is what seals a container off.")
                GroupItem("What an unsigned image changes",
                    supporting = "It lowers every container, unless it is sealed off in root mode")
                GroupItem("An update signed by someone else is refused",
                    supporting = "Selkie checks the signature again at every update, against the same list.")
                GroupItem("When you move to another publisher's image",
                    supporting = "Selkie disconnects from Android, forgets the answers you gave, and asks again")
                GroupItem("Android integration", supporting = "What trusted containers get",
                    trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) }, onClick = onIntegrations)
            }
        }
    }
}

@Composable
fun PublishersScreen(state: ServiceState, onIntegrations: () -> Unit, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val users = summaries(state).filter { it.imageRef != null }.groupBy({ it.imageRef!! }, { it.name })
    val view by produceState<Publishers.View?>(null, users.keys) {
        value = withContext(Dispatchers.IO) {
            Publishers.view(Publishers.read(engineEnvFrom(ctx, dns = emptyList()).droidcRoot), users.keys.toList())
        }
    }
    PublishersContent(view, users, onIntegrations, onBack)
}
