package io.github.keplersj.selkie.ui

import android.bluetooth.BluetoothAdapter
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import io.github.keplersj.selkie.platform.HidReports
import io.github.keplersj.selkie.platform.PhoneHid

/** What the trackpad does with fingers and keys. */
class TrackpadActions(
    val onMove: (dx: Int, dy: Int) -> Unit = { _, _ -> },
    val onScroll: (Int) -> Unit = {},
    val onClick: (Int) -> Unit = {},
    val onKey: (usage: Int, modifiers: Int) -> Unit = { _, _ -> },
    val onType: (String) -> Unit = {},
)

/** This phone as a trackpad and keyboard for a TV or a computer (canvas: TV-Session). */
@Composable
fun TrackpadContent(
    /** Null until Android allows Bluetooth. */
    state: PhoneHid.State?,
    onAllow: () -> Unit,
    onFindable: () -> Unit,
    onConnect: (PhoneHid.Host) -> Unit,
    onDisconnect: () -> Unit,
    onBack: () -> Unit,
    actions: TrackpadActions = TrackpadActions(),
) {
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Trackpad and keyboard", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            TextButton(onClick = onBack) { Text("Done") }
        }
        if (state is PhoneHid.State.Connected) Pad(state.name, onDisconnect, actions, Modifier.weight(1f))
        else Column(Modifier.weight(1f).widthIn(max = 840.dp).fillMaxWidth().align(Alignment.CenterHorizontally)
            .verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            MutedText("This device acts as a Bluetooth mouse and keyboard for a TV or a computer nearby. The other side needs " +
                "nothing installed.", Modifier.padding(horizontal = 4.dp))
            when (state) {
                null -> {
                    MutedText("Android asks whether Selkie may use nearby devices.", Modifier.padding(horizontal = 4.dp))
                    Button(onClick = onAllow, modifier = Modifier.fillMaxWidth()) { Text("Continue") }
                }
                is PhoneHid.State.Starting -> LinearProgressIndicator(Modifier.fillMaxWidth())
                is PhoneHid.State.Unavailable -> SelkieCard(Modifier.fillMaxWidth(), tone = CardTone.Error) { Text(state.why) }
                is PhoneHid.State.Connecting -> SelkieCard(Modifier.fillMaxWidth()) {
                    Text("Connecting to ${state.name}")
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 12.dp))
                }
                is PhoneHid.State.Waiting -> {
                    SectionTitle("The first time", Modifier.padding(top = 8.dp))
                    Group {
                        GroupItem("Let the TV find this phone", supporting = "Android asks, and makes it visible for two minutes. " +
                            "Then pair with it in the TV's Bluetooth settings, keeping this screen open",
                            leading = { Icon(SelkieIcons.Search, contentDescription = null) },
                            trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) }, onClick = onFindable)
                    }
                    if (state.paired.isNotEmpty()) {
                        SectionTitle("Already paired", Modifier.padding(top = 8.dp))
                        Group { for (h in state.paired) GroupItem(h.name, leading = { Icon(SelkieIcons.Device, contentDescription = null) },
                            trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) }, onClick = { onConnect(h) }, onClickLabel = "Connect") }
                        MutedText("If one paired before doesn't connect, remove the pairing on both and pair again from here.",
                            Modifier.padding(horizontal = 4.dp))
                    }
                }
                is PhoneHid.State.Connected -> {}
            }
            MutedText("While this screen is open, Bluetooth keyboards and mice connected to this device stop working. " +
                "Leaving it disconnects.", Modifier.padding(horizontal = 4.dp))
        }
    }
}

@Composable
private fun Pad(name: String, onDisconnect: () -> Unit, actions: TrackpadActions, modifier: Modifier) {
    var typed by remember { mutableStateOf("") }
    val act by rememberUpdatedState(actions)
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusChip("Connected to $name", tone = ChipTone.Ok)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onDisconnect) { Text("Disconnect") }
        }
        Surface(Modifier.weight(1f).fillMaxWidth().semantics { contentDescription = "Trackpad" }.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown()
                var fingers = 1
                var far = 0f
                var restX = 0f; var restY = 0f
                while (true) {
                    val e = awaitPointerEvent()
                    val on = e.changes.filter { it.pressed }
                    if (on.isEmpty()) {
                        val quick = e.changes.first().uptimeMillis - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis
                        if (far < viewConfiguration.touchSlop && quick) act.onClick(if (fingers >= 2) HidReports.RIGHT else HidReports.LEFT)
                        break
                    }
                    fingers = maxOf(fingers, on.size)
                    var by = Offset.Zero
                    for (c in on) { by += c.positionChange(); c.consume() }
                    by /= on.size.toFloat()
                    far += by.getDistance()
                    // Fractions of a step are kept, so a slow finger still moves the pointer.
                    if (far >= viewConfiguration.touchSlop) {
                        val scroll = fingers >= 2
                        val unit = if (scroll) 24.dp.toPx() else 1.dp.toPx() * 0.7f
                        restX += by.x / unit; restY += by.y / unit
                        val x = restX.toInt(); val y = restY.toInt()
                        restX -= x; restY -= y
                        if (scroll) { if (y != 0) act.onScroll(y) } else if (x != 0 || y != 0) act.onMove(x, y)
                    }
                }
            }
        }, shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Box(contentAlignment = Alignment.Center) {
                MutedText("Slide to move, tap to click.\nTwo fingers scroll, or tap for a right click.", Modifier.padding(24.dp))
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = { act.onClick(HidReports.LEFT) }, Modifier.weight(1f)) { Text("Left") }
            FilledTonalButton(onClick = { act.onClick(HidReports.RIGHT) }, Modifier.weight(1f)) { Text("Right") }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            @Composable fun Key(label: String, usage: Int, mods: Int = 0) = OutlinedButton(onClick = { act.onKey(usage, mods) }) { Text(label) }
            Key("Esc", HidReports.ESCAPE); Key("Tab", HidReports.TAB); Key("Super", 0, HidReports.SUPER)
            Key("Left", HidReports.ARROW_LEFT); Key("Up", HidReports.ARROW_UP); Key("Down", HidReports.ARROW_DOWN); Key("Right", HidReports.ARROW_RIGHT)
        }
        OutlinedTextField(typed, { now ->
            val (gone, new) = HidReports.edit(typed, now)
            repeat(gone) { act.onKey(HidReports.BACKSPACE, 0) }
            act.onType(new)
            typed = now
        }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Type here") },
            supportingText = { Text("Sent as you type, as a US keyboard. Not for passwords you wouldn't type on a Bluetooth keyboard") },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { act.onKey(HidReports.ENTER, 0); typed = "" }))
    }
}

@Composable
fun TrackpadScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    var allowed by remember { mutableStateOf(PhoneHid.allowed(ctx)) }
    var state by remember { mutableStateOf<PhoneHid.State>(PhoneHid.State.Starting) }
    var hid by remember { mutableStateOf<PhoneHid?>(null) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { allowed = PhoneHid.allowed(ctx) }
    val findable = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {}
    LifecycleStartEffect(allowed) {
        if (allowed) hid = PhoneHid(ctx) { state = it }.also { state = PhoneHid.State.Starting; it.open() }
        onStopOrDispose { hid?.close(); hid = null }
    }
    TrackpadContent(state.takeIf { allowed },
        onAllow = { ask.launch(PhoneHid.PERMISSIONS) },
        onFindable = { runCatching { findable.launch(Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)) } },
        onConnect = { hid?.connect(it) }, onDisconnect = { hid?.disconnect() }, onBack = onBack,
        actions = TrackpadActions(
            onMove = { x, y -> hid?.mouse(0, x, y) }, onScroll = { hid?.mouse(0, 0, 0, it) }, onClick = { hid?.click(it) },
            onKey = { u, m -> hid?.press(u, m) }, onType = { hid?.type(it) }))
}
