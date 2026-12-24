package io.github.keplersj.selkie.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.keplersj.selkie.service.SessionService
import io.github.keplersj.selkie.trust.Trust
import io.github.keplersj.selkie.trust.TrustLevel

/** What the screens say about trust, kept apart from Compose so it can be tested. */
internal object TrustText {
    fun names(list: List<String>): String = when (list.size) {
        0 -> ""
        1 -> list[0]
        else -> list.dropLast(1).joinToString(", ") + " and " + list.last()
    }

    /** One container's line: `Trusted image`, `Unsigned image`. */
    fun member(m: Trust.Member): String = when (m.trusted) {
        true -> "Trusted image" + signedBy(m)
        false -> "Unsigned image"
        null -> "Selkie couldn't check this image"
    }

    private fun signedBy(m: Trust.Member): String =
        m.signer?.let { " · signed by " + io.github.keplersj.selkie.trust.Publishers.publisherName(it) }.orEmpty()

    /** Asked before a container moves to another listed publisher's image. */
    fun publisherMove(was: String, now: String, connected: Boolean, sealed: String?): String {
        val names = io.github.keplersj.selkie.trust.Publishers
        return "This image is signed by ${names.publisherName(now)}, not ${names.publisherName(was)}. " +
            (if (!connected) "The answers you gave for the camera, microphone and location are forgotten, and each is asked again."
            else "Selkie disconnects ${sealed ?: "every container"} from Android, forgets the answers you gave for the camera, " +
                "microphone and location, and asks you again.")
    }

    /** What the question says after an image's publisher changed. */
    fun signerChanged(c: Trust.SignerChange): String {
        val names = io.github.keplersj.selkie.trust.Publishers
        val now = c.now?.let { "signed by ${names.publisherName(it)}" } ?: "not signed by anyone Selkie trusts"
        return "${c.container}'s image is now $now. It was signed by ${names.publisherName(c.was)}."
    }

    fun signerEffect(c: Trust.SignerChange): String =
        (if (c.sealed) "Selkie disconnected ${c.container} from Android. Other containers keep what they had."
        else "Selkie disconnected from Android for every container.") +
            " Camera, microphone, location and the other answers are forgotten, so each is asked again."

    /** The top card: one switch where every container shares it, each on its own where all are sealed off. */
    fun heroTitle(group: List<Trust.Member>, sealed: List<Trust.Member>): String =
        if (group.isEmpty() && sealed.isNotEmpty()) "Connect a container once, then no more setup" else "One switch for every container"

    fun heroBody(group: List<Trust.Member>, sealed: List<Trust.Member>): String = when {
        group.isEmpty() && sealed.isNotEmpty() -> "In root mode each container is sealed off from the others, so each one " +
            "is trusted and connected on its own."
        sealed.isNotEmpty() -> "Without root mode, every container runs as the same Android app and can reach the others' " +
            "files, so Selkie trusts those as a group: the group is only as trusted as its least trusted image. " +
            "${names(sealed.map { it.name })} ${if (sealed.size == 1) "is" else "are"} sealed off in root mode and stand${if (sealed.size == 1) "s" else ""} alone."
        else -> "Without root mode, every container runs as the same Android app and can reach the others' files. " +
            "So Selkie trusts them as a group: the group is only as trusted as its least trusted image."
    }

    /** A sealed-off container's line: `Isolated · trusted image · connected`. */
    fun sealedMember(m: Trust.Member, connected: Boolean): String = "Isolated · " + when (m.trusted) {
        true -> "trusted image · " + if (connected) "connected: apps, files, notifications and clipboard"
            else "not connected: look, battery, network and sound only"
        false -> "unsigned image · kept apart from Android"
        null -> "Selkie couldn't check this image · kept apart from Android"
    }

    const val SEALED_NOTE = "A sealed-off container is trusted and connected on its own, and an unsigned one can't reach " +
        "the others or lower them. A container you run without root mode isn't sealed off: those form one group with " +
        "one switch."

    /** Under the group's switch. */
    fun groupSwitch(members: List<Trust.Member>, choices: Trust.Choices): String {
        val group = Trust.group(members)
        val lowering = Trust.lowering(members).map { it.name }
        return when {
            group.isEmpty() -> "For the containers you add, while every image is trusted."
            lowering.isNotEmpty() -> "Off while ${names(lowering)} ${if (lowering.size == 1) "has" else "have"} an image Selkie can't vouch for."
            !choices.group -> "Off. Linux apps stay inside Selkie."
            group.size == 1 -> "On. ${group[0].name} is from a trusted publisher."
            group.size == 2 -> "On for every container. Both are from trusted publishers."
            else -> "On for every container. All ${group.size} are from trusted publishers."
        }
    }

    /** The row in Settings. */
    fun summary(members: List<Trust.Member>, choices: Trust.Choices, loaded: Boolean): String = when {
        !loaded -> "Checking your images…"
        Trust.group(members).isEmpty() -> "Not connected"
        else -> when (Trust.groupLevel(members, choices)) {
            TrustLevel.Unsigned -> "Off: ${names(Trust.lowering(members).map { it.name })} is unsigned"
            TrustLevel.Trusted -> "Not connected"
            TrustLevel.Connected -> "Connected"
        }
    }

    /**
     * What an image Selkie can't check costs, for the question asked before it is used. [lowers] is
     * [Trust.lowers]: null when nothing changes for anyone.
     */
    fun unsignedEffect(lowers: List<String>?, sealed: Boolean = false): String? = when {
        // Sealed off in root mode: it costs this container alone.
        sealed -> UNSIGNED_SEALED
        lowers == null -> null
        lowers.isEmpty() -> "While it is installed, nothing but time zone and language is shared with it, and " +
            "Selkie can't be connected to Android."
        else -> "Selkie also disconnects from Android for every container: ${names(lowers)} " +
            "${if (lowers.size == 1) "loses" else "lose"} notifications, the clipboard, sound, shared folders and " +
            "everything else of Android's. It stays that way until this image is removed and you connect again."
    }

    const val UNSIGNED_SEALED = "Terminal and desktop only. Apart from time zone and language, nothing is shared with " +
        "Android, and it can't be connected. It can't reach other containers."
    const val UNSIGNED = "Terminal and desktop only, for every container. Apart from time zone and language, nothing is " +
        "shared with Android, and Selkie can't be connected."
    const val TRUSTED = "Trusted means the image's signature was checked against the publishers on Selkie's list, at " +
        "install and at every update. It is not a check of what is inside. Linux apps follow Android's look, battery, network and " +
        "sensors, play sound, and can use the shared folders and USB devices Android asks you about."
    const val CONNECTED = "Adds notifications, media controls, the clipboard, links that open in Android apps, " +
        "Android's file picker, Linux apps on a long press of Selkie's icon, and volume, vibration and brightness " +
        "for programs that set them."
    const val ASKS = "Camera, microphone, location, shared folders, contacts and calendar. Screen sharing and USB " +
        "devices ask every time."
}

@Composable
fun IntegrationsContent(
    members: List<Trust.Member>,
    choices: Trust.Choices,
    loaded: Boolean,
    onConnect: (container: String, on: Boolean) -> Unit,
    onOpenContainer: (String) -> Unit,
    onBack: () -> Unit,
    onSpecialAccess: () -> Unit = {},
    onPermissions: () -> Unit = {},
    onPublishers: () -> Unit = {},
    /** Names on the engine's list, for the publishers row; empty before it is read. */
    publishers: List<String> = emptyList(),
) {
    val group = Trust.group(members)
    val rooted = members.filter { it.root }
    val lowering = Trust.lowering(members).map { it.name }
    val level = Trust.groupLevel(members, choices)
    /** The container the Connect question is about; the group is asked through its first member. */
    var asking by remember { mutableStateOf<Trust.Member?>(null) }
    val cs = MaterialTheme.colorScheme

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column(Modifier.widthIn(max = 840.dp).fillMaxWidth().align(Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Android integration", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                TextButton(onClick = onBack) { Text("Done") }
            }
            SelkieCard(tone = CardTone.Low) {
                Text(TrustText.heroTitle(group, rooted), style = MaterialTheme.typography.titleLarge)
                Text(TrustText.heroBody(group, rooted))
            }

            if (lowering.isNotEmpty()) SelkieCard(Modifier.fillMaxWidth(), tone = CardTone.Error) {
                Text("Disconnected from Android", style = MaterialTheme.typography.titleMedium)
                Text("${TrustText.names(lowering)} ${if (lowering.size == 1) "has" else "have"} an image Selkie can't vouch " +
                    "for. Nothing but time zone and language is shared with any container until " +
                    "${if (lowering.size == 1) "it is" else "they are"} removed or changed to a trusted image.")
            }

            // Where every container is sealed off there is no group to switch.
            val allSealed = group.isEmpty() && rooted.isNotEmpty()
            if (!allSealed) Group {
                val enabled = loaded && group.isNotEmpty() && lowering.isEmpty()
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)).background(cs.surfaceContainer)
                        .toggleable(value = level == TrustLevel.Connected, enabled = enabled, role = Role.Switch,
                            onValueChange = { on -> if (on) asking = group.first() else onConnect(group.first().name, false) })
                        .heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Connect Selkie to Android", style = MaterialTheme.typography.bodyLarge)
                        Text(if (loaded) TrustText.groupSwitch(members, choices) else "Checking your images…",
                            style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                    }
                    Switch(checked = level == TrustLevel.Connected, onCheckedChange = null, enabled = enabled)
                }
            }

            if (group.isNotEmpty()) {
                SectionTitle("Your containers", Modifier.padding(top = 8.dp))
                Group {
                    for (m in group) GroupItem(m.name, supporting = TrustText.member(m),
                        leading = { ContainerMark(m.name, size = 40.dp) },
                        trailing = {
                            if (m.trusted != true) StatusChip("Lowers the group", tone = ChipTone.Bad)
                            Icon(SelkieIcons.Chevron, contentDescription = null)
                        },
                        onClick = { onOpenContainer(m.name) }, onClickLabel = "Open ${m.name}")
                }
            }

            if (rooted.isNotEmpty()) {
                SectionTitle("Sealed off in root mode", Modifier.padding(top = 8.dp))
                Group {
                    for (m in rooted) {
                        val on = Trust.level(m.name, members, choices) == TrustLevel.Connected
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)).background(cs.surfaceContainer)
                                .toggleable(value = on, enabled = m.trusted == true, role = Role.Switch,
                                    onValueChange = { v -> if (v) asking = m else onConnect(m.name, false) })
                                .heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            ContainerMark(m.name, size = 40.dp)
                            Column(Modifier.weight(1f)) {
                                TextButton(onClick = { onOpenContainer(m.name) }, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                                    Text(m.name, style = MaterialTheme.typography.bodyLarge)
                                }
                                Text(TrustText.sealedMember(m, on),
                                    style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                            }
                            Switch(checked = on, onCheckedChange = null, enabled = m.trusted == true)
                        }
                    }
                }
                MutedText(TrustText.SEALED_NOTE, Modifier.padding(horizontal = 4.dp))
            }

            if (lowering.isEmpty() && !allSealed) SelkieCard(tone = CardTone.Low) {
                Text("An unsigned image lowers every container", style = MaterialTheme.typography.titleMedium)
                Text("Before you add one, Selkie says so and asks. Then it disconnects from Android, and nothing but " +
                    "time zone and language is shared with any container until the unsigned one is removed.")
            }

            SectionTitle(if (allSealed) "What each level gets" else "What the group gets", Modifier.padding(top = 8.dp))
            Group {
                val now = level.takeIf { loaded && group.isNotEmpty() }
                if (allSealed) {
                    LevelItem(SelkieIcons.Block, "Unsigned image", TrustText.UNSIGNED_SEALED, false)
                    LevelItem(SelkieIcons.Shield, "Trusted image", TrustText.TRUSTED, false)
                    LevelItem(SelkieIcons.Open, "Trusted and connected", TrustText.CONNECTED, false)
                    LevelItem(SelkieIcons.Camera, "Asks first, per container", TrustText.ASKS, false)
                } else {
                    LevelItem(SelkieIcons.Block, "Any image unsigned", TrustText.UNSIGNED, now == TrustLevel.Unsigned)
                    LevelItem(SelkieIcons.Shield, "Every image trusted", TrustText.TRUSTED, now == TrustLevel.Trusted)
                    LevelItem(SelkieIcons.Open, "Every image trusted, and connected", TrustText.CONNECTED, now == TrustLevel.Connected)
                    LevelItem(SelkieIcons.Camera, "Asks first, for all containers", TrustText.ASKS + " One answer covers every container.", false)
                }
            }

            Group {
                GroupItem("Android permissions", supporting = "Location, Wi-Fi network names, phone status, steps and heart rate",
                    leading = { Icon(SelkieIcons.Shield, contentDescription = null) },
                    trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) },
                    onClick = onPermissions)
                GroupItem("Special access", supporting = "Screen brightness and your phone's files, on Android's own pages",
                    leading = { Icon(SelkieIcons.Settings, contentDescription = null) },
                    trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) },
                    onClick = onSpecialAccess)
                GroupItem("Trusted publishers", supporting = publishers.distinct().joinToString(", ").ifEmpty { "Who Selkie accepts signatures from" },
                    leading = { Icon(SelkieIcons.Check, contentDescription = null) },
                    trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) },
                    onClick = onPublishers)
            }
            MutedText("Android keeps a few things for itself: calls and texts, Wi-Fi and system settings, other apps' " +
                "notifications unless you give Selkie access.", Modifier.padding(horizontal = 4.dp))

            SectionTitle("Where it shows", Modifier.padding(top = 8.dp))
            Group {
                GroupItem("Home screen icons", supporting = "Add a Linux app like any Android app, from the container's Apps")
                GroupItem("Notifications and media controls", supporting = "In Android's shade")
                GroupItem("Open with", supporting = "Linux apps offered for Android files")
                GroupItem("Share", supporting = "Send files, text and links from Android to a container")
                GroupItem("Windows side by side", supporting = "Linux apps as Android windows on a tablet or a big screen")
            }

            MutedText("Notifications and icons from Linux apps carry Selkie's name and the container's. " +
                "Sound, media controls and shared folders follow a change here when a container next starts.",
                Modifier.padding(horizontal = 4.dp))
        }
    }

    asking?.let { m ->
        ConnectDialog(if (m.root) listOf(m.name) else group.map { it.name }, root = m.root,
            onConnect = { asking = null; onConnect(m.name, true) }, onDismiss = { asking = null })
    }
}

@Composable
private fun LevelItem(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, body: String, now: Boolean) {
    GroupItem(title, supporting = body, highlighted = now,
        leading = { Icon(icon, contentDescription = null) },
        trailing = { if (now) StatusChip("Now", tone = ChipTone.Ok) })
}

/** Asks before Linux apps start acting on Android. [containers] are the ones it turns on for. */
@Composable
fun ConnectDialog(containers: List<String>, root: Boolean, onConnect: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(SelkieIcons.Open, contentDescription = null) },
        title = { Text(if (root) "Connect ${containers.first()} to Android?" else "Connect Selkie to Android?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(when {
                    root -> "Linux apps in ${containers.first()} will be able to act on Android. Its image is from a trusted publisher."
                    containers.size == 1 -> "Linux apps in ${containers.first()} will be able to act on Android. Its image is from a trusted publisher."
                    else -> "Linux apps in every container will be able to act on Android. ${TrustText.names(containers)} are from trusted publishers."
                })
                Text("They get notifications and media controls, the clipboard while a container is on screen, " +
                    "links, Android's file picker, and a place on a long press of Selkie's icon.")
                if (!root) Text("It also applies to containers you add later, while every image is trusted.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Trusted means signed by a publisher droidc lists. It is not a check of what is inside. " +
                    "You can turn this off at any time.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { Button(onClick = onConnect) { Text("Connect") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Not now") } },
    )
}

@Composable
fun IntegrationsScreen(service: SessionService, onOpenContainer: (String) -> Unit, onBack: () -> Unit,
                       onSpecialAccess: () -> Unit = {}, onPermissions: () -> Unit = {}, onPublishers: () -> Unit = {}) {
    val state by service.state.collectAsState()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val publishers by androidx.compose.runtime.produceState(emptyList<String>()) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val p = io.github.keplersj.selkie.trust.Publishers
            p.read(io.github.keplersj.selkie.engine.engineEnvFrom(ctx, dns = emptyList()).droidcRoot).map(p::name)
        }
    }
    IntegrationsContent(state.trustMembers, state.trustChoices, state.trustLoaded,
        onConnect = service::setConnected, onOpenContainer = onOpenContainer, onBack = onBack,
        onSpecialAccess = onSpecialAccess, onPermissions = onPermissions, onPublishers = onPublishers, publishers = publishers)
}

/** Said once after an image's publisher changed; connecting again is its own question. */
@Composable
fun SignerChangedDialog(change: Trust.SignerChange, onReview: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(SelkieIcons.Warn, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
        title = { Text("${change.container}'s publisher changed") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(TrustText.signerChanged(change))
                Text(TrustText.signerEffect(change))
                Text("If you didn't expect this, go back to the previous version from the container's Updates tab.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { Button(onClick = onDismiss) { Text("Leave it disconnected") } },
        dismissButton = { TextButton(onClick = onReview) { Text("Review") } },
    )
}
