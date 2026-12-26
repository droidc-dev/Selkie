package io.github.keplersj.selkie.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import io.github.keplersj.selkie.files.ContainerDocuments
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.keplersj.selkie.link.AndroidState.Access
import io.github.keplersj.selkie.link.StateAccess
import io.github.keplersj.selkie.service.SessionService
import io.github.keplersj.selkie.trust.Bridge
import io.github.keplersj.selkie.trust.Trust
import io.github.keplersj.selkie.trust.TrustLevel

/** What one container gets from Android, in words (canvas: Phone-AppPerms). */
internal object AccessText {
    /** What each bridge is called, and what it does. */
    fun bridge(b: Bridge): Pair<String, String> = when (b) {
        Bridge.Look -> "Dark theme, colours and text size" to "Linux apps follow Android's look"
        Bridge.Power -> "Battery and power saving" to "The level, charging, and whether to save power"
        Bridge.Network -> "Network state" to "Whether the phone is online, and metered"
        Bridge.DeviceState -> "The device's shape" to "Folded, docked, rotated"
        Bridge.Sensors -> "Light and motion sensors" to "The ones Android gives every app without asking"
        Bridge.StateFiles -> "Android's state as files" to "Read-only files under /run/android"
        Bridge.Sound -> "Sound output" to "Linux apps play through the phone"
        Bridge.Camera -> "Camera" to "Selkie asks each time a program opens it"
        Bridge.KeepAwake -> "Keeping the screen on" to "A video or a presentation can hold the screen awake"
        Bridge.SharedFolders -> "Shared folders" to "The folders of your phone you chose"
        Bridge.Devices -> "USB devices" to "Android asks for each device you plug in"
        Bridge.Gpu -> "Graphics chip" to "For programs started to use it. Experimental"
        Bridge.Notifications -> "Notifications" to "Shown as Selkie's, with the container's name"
        Bridge.MediaControls -> "Media controls" to "Play, pause and skip from Android"
        Bridge.Clipboard -> "Clipboard" to "Copy and paste between Android and Linux apps"
        Bridge.Links -> "Links open in Android" to "Web and mail links from Linux apps"
        Bridge.Files -> "Android's file picker, Share and Open with" to "Files you pick go in as copies"
        Bridge.Printing -> "Printing" to "Android's print screen opens when a Linux app prints"
        Bridge.Passwords -> "Saved passwords and fingerprint" to "Kept encrypted by Selkie; Android asks before they are read"
        Bridge.ScreenShare -> "Screen sharing" to "Android asks every time"
        Bridge.DeviceControls -> "Volume, vibration and brightness" to "For programs that set them"
        Bridge.HomeScreen -> "Home screen icons" to "Linux apps on a long press of Selkie's icon"
    }

    /** The sentence at the top for a container sealed off in root mode (canvas: Phone-AppPerms-Root). */
    fun standingSealed(container: String, level: TrustLevel): String = when (level) {
        TrustLevel.Unsigned -> "$container's image is unsigned, so nothing of Android's is shared with it. It is sealed off " +
            "in root mode, so the other containers keep what they have."
        TrustLevel.Trusted -> "$container is from a trusted publisher and sealed off in root mode. It isn't connected to " +
            "Android, so its Linux apps stay inside Selkie."
        TrustLevel.Connected -> "$container is from a trusted publisher, sealed off in root mode, and connected to Android. " +
            "Its apps behave like Android apps."
    }

    const val SEALED_INTRO = "Access is given to the whole container. Every Linux app in it shares what you allow here. " +
        "Other containers get none of it."

    /** The sentence at the top: where this container stands and why. */
    fun standing(container: String, level: TrustLevel, lowering: List<String>): String = when (level) {
        TrustLevel.Unsigned ->
            if (container in lowering) "$container's image is unsigned, so nothing of Android's is shared with any container."
            else "${TrustText.names(lowering)} is unsigned, so nothing of Android's is shared with any container, $container included."
        TrustLevel.Trusted -> "$container is from a trusted publisher. Selkie isn't connected to Android, so Linux apps stay inside Selkie."
        TrustLevel.Connected -> "$container is from a trusted publisher, and Selkie is connected to Android."
    }

    /** One permission-backed answer with its date: `Allowed`, `Denied on 24 Nov`, `Not asked yet`. */
    fun answer(chosen: Boolean, granted: Boolean, level: TrustLevel, at: String?): String = when {
        chosen -> accessState(true, granted, level).let { if (it == "On") "Allowed" else it }
        at != null -> "Denied on $at"
        else -> "Not asked yet"
    }

    /** `On`, or `Off` with the one thing that would turn it on. */
    fun bridgeState(b: Bridge, level: TrustLevel): String = when {
        level >= b.needs -> "On"
        level == TrustLevel.Unsigned -> "Off while an image is unsigned"
        else -> "Off until Selkie is connected to Android"
    }

    /** One of the permission-backed file groups: off, on, or on in Selkie but not shown to this container. */
    fun accessState(chosen: Boolean, granted: Boolean, level: TrustLevel): String = when {
        !chosen -> "Off"
        !granted -> "Android's permission is off"
        level == TrustLevel.Unsigned -> "On, but not shown while an image is unsigned"
        else -> "On"
    }
}

/**
 * Everything one container gets from Android, and what turns each part on. Without root mode the
 * answer is the same for every container; the screen is per container so it can say why.
 */
@Composable
fun ContainerAccessContent(
    container: String,
    level: TrustLevel,
    /** The containers whose unsigned image lowers everyone. */
    lowering: List<String>,
    chosen: Set<Access>,
    granted: Set<Access>,
    onIntegrations: () -> Unit,
    onPermissions: () -> Unit,
    onStorage: () -> Unit,
    onBack: () -> Unit,
    /** Whether the container is sealed off in root mode, with a level and answers of its own. */
    sealed: Boolean = false,
    /** The parts of being connected the person turned off. */
    off: Set<Bridge> = emptySet(),
    onBridge: (Bridge, Boolean) -> Unit = { _, _ -> },
    /** Connects or disconnects; null while an unsigned image keeps it off. */
    onConnect: ((Boolean) -> Unit)? = null,
    /** Whether the container's home folder is listed in Android's Files app. */
    filesApp: Boolean = true,
    onFilesApp: (Boolean) -> Unit = {},
    /** Whether the container gets the portal overlay, so a program in a terminal can open Android's picker. */
    portalOverlay: Boolean = false,
    onPortalOverlay: (Boolean) -> Unit = {},
    /** The date of each answer given, as shown. */
    answered: Map<Access, String> = emptyMap(),
    /** Whether this build can give the container the device's GPU at all. */
    gpu: Boolean = false,
    onSpecial: () -> Unit = {},
    /** Where the camera stands, in words. */
    camera: String = "Asks when a program opens it · never used",
    /** Who signed the container's image, by the engine's list. */
    signer: String? = null,
) {
    val cs = MaterialTheme.colorScheme
    @Composable
    fun Toggle(title: String, body: String, on: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) = Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)).background(cs.surfaceContainer)
            .toggleable(value = on, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(body, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
        }
        Switch(checked = on, onCheckedChange = null, enabled = enabled)
    }
    Column(Modifier.fillMaxSize().pageScroll().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column(Modifier.widthIn(max = 840.dp).fillMaxWidth().align(Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Android access", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                TextButton(onClick = onBack) { Text("Done") }
            }
            SelkieCard(Modifier.fillMaxWidth(), tone = if (level == TrustLevel.Unsigned) CardTone.Error else CardTone.Default) {
                Text(if (sealed) AccessText.standingSealed(container, level) else AccessText.standing(container, level, lowering))
                if (signer != null) MutedText("Its image is signed by $signer, on Selkie's list of publishers.")
            }
            if (sealed) MutedText(AccessText.SEALED_INTRO, Modifier.padding(horizontal = 4.dp))
            Group {
                Toggle(if (sealed) "Connect $container to Android" else "Connect Selkie to Android",
                    if (level == TrustLevel.Unsigned) "Off while an image is unsigned"
                    else if (sealed) "For this container only" else "One switch for every container",
                    on = level == TrustLevel.Connected, enabled = onConnect != null) { onConnect?.invoke(it) }
                GroupItem("Android integration",
                    supporting = "What each level gets, and why",
                    leading = { Icon(SelkieIcons.Shield, contentDescription = null) },
                    trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) }, onClick = onIntegrations)
            }

            SectionTitle("Shared with a trusted container", Modifier.padding(top = 8.dp))
            Group {
                for (b in Bridge.entries.filter { it.needs == TrustLevel.Trusted && it != Bridge.Camera && it != Bridge.Devices &&
                    (it != Bridge.Gpu || gpu) }) {
                    val (title, what) = AccessText.bridge(b)
                    GroupItem(title, supporting = "$what · ${AccessText.bridgeState(b, level)}",
                        trailing = if (b == Bridge.SharedFolders) ({ Icon(SelkieIcons.Chevron, contentDescription = null) }) else null,
                        onClick = if (b == Bridge.SharedFolders) onStorage else null)
                }
            }

            SectionTitle(if (sealed) "Added when it is connected" else "Added when Selkie is connected", Modifier.padding(top = 8.dp))
            Group {
                val connected = level == TrustLevel.Connected
                for (b in Bridge.entries.filter { it.switchable }) {
                    val (title, what) = AccessText.bridge(b)
                    Toggle(title, if (connected) what else "$what · ${AccessText.bridgeState(b, level)}",
                        on = connected && b !in off, enabled = connected) { onBridge(b, it) }
                }
            }
            if (!sealed) MutedText("Turning one off here turns it off for every container. They share one connection.",
                Modifier.padding(horizontal = 4.dp))

            SectionTitle("Your files", Modifier.padding(top = 8.dp))
            Group {
                Toggle("Show its home folder in Android's Files app", "You, and apps you pick a file for, can open it there. " +
                    "It gives $container nothing.", on = filesApp, enabled = true, onChange = onFilesApp)
            }

            SectionTitle("Overlays", Modifier.padding(top = 8.dp))
            Group {
                Toggle("Android's file picker with no desktop open", "For programs in a terminal. $container's portal service " +
                    "is replaced by a copy that starts without a desktop; its image is not changed. Starts the next " +
                    "time $container does. Experimental", on = portalOverlay, enabled = true, onChange = onPortalOverlay)
            }

            SectionTitle("Asks first", Modifier.padding(top = 8.dp))
            Group {
                GroupItem("Camera", supporting = if (level == TrustLevel.Unsigned) "Off while an image is unsigned" else camera)
                for (a in Access.entries) GroupItem(StateAccessText.title(a),
                    supporting = StateAccessText.files(a) + " · " + AccessText.answer(a in chosen, a in granted, level, answered[a]),
                    trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) }, onClick = onPermissions)
                GroupItem("Text messages and call log", muted = true,
                    supporting = "Not in this build. Google Play allows them only for the default messaging or phone app")
            }

            SectionTitle("Asks every time", Modifier.padding(top = 8.dp))
            Group {
                GroupItem("Sharing the screen", supporting = "Android asks which screen or app")
                GroupItem("A USB device", supporting = "Android asks for each device you plug in")
                GroupItem("Photos and files", supporting = "You pick them in Android's picker, and they go in as copies")
            }

            SectionTitle("Granted in Android's settings", Modifier.padding(top = 8.dp))
            Group {
                GroupItem("Special access", supporting = "Brightness, Do Not Disturb, alarms, other apps' notifications",
                    trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) }, onClick = onSpecial)
            }
            SelkieCard(Modifier.fillMaxWidth(), tone = CardTone.Low) {
                Text("Never offered", style = MaterialTheme.typography.titleMedium)
                MutedText("Location or sensors with Selkie closed, drawing over other apps, installing apps, reading the screen, " +
                    "and anything Android keeps for itself.")
            }
            MutedText(if (sealed) "These answers are $container's alone. If its image is ever signed by someone else, Selkie " +
                    "disconnects it and asks again. The time zone and language are always shared."
                else "Without root mode every container runs as the same Android app, so these answers are the same for " +
                    "all of them. If an image is ever signed by someone else, Selkie disconnects and asks again. The time zone and language are always shared.", Modifier.padding(horizontal = 4.dp))
        }
    }
}

@Composable
fun ContainerAccessScreen(service: SessionService, container: String, onIntegrations: () -> Unit, onPermissions: () -> Unit,
                          onStorage: () -> Unit, onBack: () -> Unit, onSpecial: () -> Unit = {}) {
    val ctx = LocalContext.current
    val state by service.state.collectAsState()
    fun grantedNow() = Access.entries.filter { StateAccess.granted(ctx, it) }.toSet()
    var granted by remember { mutableStateOf(grantedNow()) }
    val sealed = state.trustMembers.any { it.name == container && it.root }
    var chosen by remember(sealed) { mutableStateOf(service.chosenStateAccess(container)) }
    LifecycleResumeEffect(sealed) {
        granted = grantedNow(); chosen = service.chosenStateAccess(container)
        onPauseOrDispose {}
    }
    val member = state.trustMembers.firstOrNull { it.name == container }
    val level = Trust.level(container, state.trustMembers, state.trustChoices)
    var asking by remember { mutableStateOf(false) }
    var filesApp by remember(container) { mutableStateOf(ContainerDocuments.shown(ctx, container)) }
    var portalOverlay by remember(container) { mutableStateOf(service.portalWithoutDesktop(container)) }
    val date = remember { java.text.SimpleDateFormat("d MMM", java.util.Locale.getDefault()) }
    ContainerAccessContent(container,
        level = level,
        lowering = Trust.lowering(state.trustMembers).map { it.name },
        chosen = chosen, granted = granted,
        onIntegrations = onIntegrations, onPermissions = onPermissions, onStorage = onStorage, onBack = onBack, onSpecial = onSpecial, sealed = sealed,
        off = member?.let { state.trustChoices.offFor(it) }.orEmpty(),
        onBridge = { b, on -> service.setBridge(container, b, on) },
        onConnect = if (member == null || level == TrustLevel.Unsigned) null
            else ({ on -> if (on) asking = true else service.setConnected(container, false) }),
        filesApp = filesApp,
        onFilesApp = { ContainerDocuments.setShown(ctx, container, it); filesApp = it },
        portalOverlay = portalOverlay,
        onPortalOverlay = { service.setPortalWithoutDesktop(container, it); portalOverlay = it },
        answered = Access.entries.mapNotNull { a -> service.answeredAt(a, container)?.let { a to date.format(java.util.Date(it)) } }.toMap(),
        gpu = service.gpuOffered && !state.rootMode,
        camera = service.cameraStanding(container).text { date.format(java.util.Date(it)) },
        signer = member?.signer?.takeIf { level != TrustLevel.Unsigned })
    if (asking && member != null) ConnectDialog(
        if (sealed) listOf(container) else Trust.group(state.trustMembers).map { it.name }, root = sealed,
        onConnect = { asking = false; service.setConnected(container, true) }, onDismiss = { asking = false })
}
