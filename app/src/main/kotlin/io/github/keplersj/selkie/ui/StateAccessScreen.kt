package io.github.keplersj.selkie.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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

/** How each access is worded: what it is called, the files it opens, and what a person is agreeing to. */
internal object StateAccessText {
    fun title(a: Access): String = when (a) {
        Access.Location -> "Location"
        Access.WifiDetails -> "Wi-Fi network names"
        Access.PhoneStatus -> "Phone status"
        Access.BodySensors -> "Steps and heart rate"
        Access.Contacts -> "Contacts"
        Access.Calendar -> "Calendar"
        Access.Bluetooth -> "Bluetooth devices"
        Access.Microphone -> "Microphone"
        Access.LocalNetwork -> "Local network"
    }

    /** `location/latitude, longitude, accuracy` */
    fun files(a: Access): String = if (a == Access.LocalNetwork) "Printers, file servers and other devices on your Wi-Fi"
        else if (a.files.isEmpty()) "A microphone for programs in a desktop" else a.files.first().substringBefore('/') + "/" + a.files.joinToString(", ") { it.substringAfter('/') }

    fun ask(a: Access): String = when (a) {
        Access.Location -> "Let Linux read where this phone is?"
        Access.WifiDetails -> "Let Linux read the names of your Wi-Fi network and those nearby?"
        Access.PhoneStatus -> "Let Linux read your mobile network and whether you are on a call?"
        Access.BodySensors -> "Let Linux read your steps and heart rate?"
        Access.Contacts -> "Let Linux read your contacts?"
        Access.Calendar -> "Let Linux read your calendar?"
        Access.Bluetooth -> "Let Linux read which Bluetooth devices this phone is paired with?"
        Access.Microphone -> "Let Linux programs use this phone's microphone?"
        Access.LocalNetwork -> "Let Linux reach devices on your Wi-Fi network?"
    }

    fun detail(a: Access): String = when (a) {
        Access.Location -> "Every program in every container can read the phone's position while a container runs, " +
            "including while Selkie is off screen with something still running."
        Access.WifiDetails -> "A network's name often says where you are, so Android asks for precise location " +
            "before giving it. Linux gets the name of your network, and the names, strength and open or secured of " +
            "the networks Android last heard nearby. Selkie never scans itself, and joining one stays in Android."
        Access.PhoneStatus -> "Linux gets the operator's name, signal strength from 0 to 4, and idle, ringing or " +
            "offhook. Never a phone number."
        Access.BodySensors -> "Linux gets the step count since the phone started and, on a device that measures it, " +
            "your heart rate."
        Access.Contacts -> "Every program in every container can read the name, phone numbers and email addresses of " +
            "everyone in your contacts, as one vCard file. Linux can't change them."
        Access.Calendar -> "Every program in every container can read the title, time and place of your events for the " +
            "next ${io.github.keplersj.selkie.link.AndroidState.CALENDAR_DAYS} days, as one iCalendar file. Linux can't change them."
        Access.Bluetooth -> "Linux gets whether Bluetooth is on, and the name, kind and address of each paired device. " +
            "It can't connect to them, pair or scan: headphones and speakers stay Android's."
        Access.LocalNetwork -> "Every program in every container can connect to printers, file servers and other " +
            "devices on this network, and find them by name. The internet works without this. Android gives this to " +
            "all of Selkie at once: to take it back, turn it off in Android's settings. Before Android 17 the local " +
            "network is always reachable."
        Access.Microphone -> "While a desktop or Linux app is open and Selkie is on screen, every program in that " +
            "container can listen. Android's microphone indicator stays on the whole time, whether or not a program " +
            "is listening. Takes effect the next time a desktop starts."
    }

    /** The question for one sealed-off container (canvas: Phone-Permission-Root). */
    fun askSealed(a: Access, container: String): String =
        ask(a).replace("Let Linux programs ", "Let the container \"$container\" ").replace("Let Linux ", "Let the container \"$container\" ")

    /** [detail], said of one sealed-off container: the others get none of it. */
    fun detailSealed(a: Access, container: String): String =
        detail(a).replace("Every program in every container", "Everything running in $container")
            .replace("every program in that container", "everything running in $container") +
            " Other containers will not get it."

    /** What the row says under its title. [chosen] is Selkie's switch; [granted] is Android's answer. */
    fun status(a: Access, chosen: Boolean, granted: Boolean): String = files(a) + when {
        chosen && !granted -> " · Android's permission is off"
        else -> ""
    }
}

/**
 * What a person can let Linux read as files under `/run/android`: each off until they turn it on here
 * and Android grants it. One answer covers every container.
 */
@Composable
fun StateAccessContent(
    chosen: Set<Access>,
    granted: Set<Access>,
    /** Whether any image is unsigned, in which case no container sees these files at all. */
    lowered: Boolean,
    /** The person's answer; the last argument is "until everything stops". */
    onChange: (Access, Boolean, Boolean) -> Unit,
    onBack: () -> Unit,
    /** The sealed-off container these answers are for; null for the group's one answer. */
    sealed: String? = null,
) {
    var asking by remember { mutableStateOf<Access?>(null) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column(Modifier.widthIn(max = 840.dp).fillMaxWidth().align(Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (sealed == null) "Android permissions" else "Android permissions for $sealed",
                    style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                TextButton(onClick = onBack) { Text("Done") }
            }
            MutedText("Each of these adds a few read-only files under /run/android. All are off until you turn them on, " +
                "and a container runs the same without them.", Modifier.padding(horizontal = 4.dp))

            Group {
                for (a in Access.entries) {
                    val on = a in chosen
                    GroupItem(StateAccessText.title(a),
                        supporting = StateAccessText.status(a, on, a in granted),
                        leading = { Icon(SelkieIcons.Device, contentDescription = null) },
                        trailing = { Switch(checked = on, onCheckedChange = null) },
                        onClick = { if (on) onChange(a, false, false) else asking = a },
                        onClickLabel = if (on) "Turn off" else "Turn on")
                }
            }
            MutedText(if (sealed != null) "These answers are for $sealed alone. It is sealed off in root mode, so what you " +
                    "allow here goes to everything running in it and to no other container."
                else if (lowered) "While any image is unsigned, no container is shown these files, whatever is on here."
                else "One answer covers every container: without root mode they run as the same Android app, " +
                    "so Selkie can't give a file to one and keep it from another.",
                Modifier.padding(horizontal = 4.dp))
            MutedText("The camera is not here: Selkie asks about it on its own screen, each time a Linux program " +
                "first reaches for it.", Modifier.padding(horizontal = 4.dp))
        }
    }
    asking?.let { a ->
        AlertDialog(
            onDismissRequest = { asking = null },
            title = { Text(if (sealed == null) StateAccessText.ask(a) else StateAccessText.askSealed(a, sealed)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(if (sealed == null) StateAccessText.detail(a) else StateAccessText.detailSealed(a, sealed))
                    Text((if (a.files.isEmpty()) "" else "Files: ${StateAccessText.files(a)}. ") +
                        "Android asks next; you can turn this off here at any time.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(onClick = { asking = null; onChange(a, true, false) }) { Text("Allow") }
                    // Android gives the local network to all of Selkie, and the microphone waits for the next desktop.
                    if (a != Access.LocalNetwork && a != Access.Microphone)
                        TextButton(onClick = { asking = null; onChange(a, true, true) }) { Text("Only until everything stops") }
                    TextButton(onClick = { asking = null; onChange(a, false, false) }) { Text("Don't allow") }
                }
            },
        )
    }
}

@Composable
fun StateAccessScreen(service: SessionService, lowered: Boolean, onBack: () -> Unit, container: String? = null) {
    val ctx = LocalContext.current
    val sealed = service.sealedName(container)
    var chosen by remember { mutableStateOf(service.chosenStateAccess(sealed)) }
    fun grantedNow() = Access.entries.filter { StateAccess.granted(ctx, it) }.toSet()
    var granted by remember { mutableStateOf(grantedNow()) }
    var denied by remember { mutableStateOf<Access?>(null) }
    var pending by remember { mutableStateOf<Access?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        granted = grantedNow()
        // Android may answer without showing anything once it has been refused twice: say where to go.
        pending?.let { if (it !in granted) denied = it }
        pending = null
        service.stateAccessChanged()
    }
    LifecycleResumeEffect(Unit) {
        granted = grantedNow()
        service.stateAccessChanged()
        onPauseOrDispose {}
    }
    StateAccessContent(chosen, granted, lowered,
        onChange = { a, on, thisTime ->
            service.setStateAccess(a, on, sealed, thisTime)
            chosen = service.chosenStateAccess(sealed)
            if (on && a !in granted) {
                pending = a
                launcher.launch(StateAccess.permissions(a).toTypedArray())
            }
        },
        onBack = onBack, sealed = sealed)
    denied?.let { a ->
        AlertDialog(
            onDismissRequest = { denied = null },
            title = { Text("Android's permission is off") },
            text = { Text("${StateAccessText.title(a)} stays unreadable in Linux until Android allows it for Selkie. " +
                "You can allow it in Android's settings for Selkie, under Permissions.") },
            confirmButton = {
                TextButton(onClick = {
                    denied = null
                    runCatching {
                        ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", ctx.packageName, null)))
                    }
                }) { Text("Open Android's settings") }
            },
            dismissButton = { TextButton(onClick = { denied = null }) { Text("Not now") } },
        )
    }
}
