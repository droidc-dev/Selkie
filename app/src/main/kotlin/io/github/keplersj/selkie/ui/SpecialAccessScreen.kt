package io.github.keplersj.selkie.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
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
import io.github.keplersj.selkie.service.SessionService
import io.github.keplersj.selkie.storage.StorageAccess

/**
 * The accesses Android grants only on its own settings pages. Selkie says what each does for Linux,
 * then opens the page. Only what Selkie uses is listed.
 */
@Composable
fun SpecialAccessContent(
    /** "Modify system settings" is allowed for Selkie. */
    brightness: Boolean,
    /** All files access (or, before Android 11, the storage permission) is allowed. */
    files: Boolean,
    /** Linux can't use the brightness access until Selkie is connected to Android. */
    connected: Boolean,
    onBrightness: () -> Unit,
    onFiles: () -> Unit,
    onBack: () -> Unit,
    /** "Do Not Disturb access" is allowed for Selkie. */
    dnd: Boolean = false,
    onDnd: () -> Unit = {},
    /** Android lets Selkie's notifications take the screen. */
    fullScreen: Boolean = false,
    onFullScreen: () -> Unit = {},
    /** The sealed-off, connected containers that may be given Android's notifications. */
    eligible: List<String> = emptyList(),
    /** The one given them, if any. */
    notified: String? = null,
    /** Android's "Notification access" is on for Selkie. */
    notificationAccess: Boolean = false,
    onNotified: (String?) -> Unit = {},
    onNotificationAccess: () -> Unit = {},
    /** Android lets Selkie ring alarms on the second ("Alarms and reminders"). */
    exactAlarms: Boolean = true,
    onExactAlarms: () -> Unit = {},
    /** Android leaves Selkie's battery use unrestricted. */
    unrestricted: Boolean = false,
    onBattery: () -> Unit = {},
) {
    var asking by remember { mutableStateOf(false) }
    var askingNotified by remember { mutableStateOf(false) }
    var askingDnd by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column(Modifier.widthIn(max = 840.dp).fillMaxWidth().align(Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Special access", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                TextButton(onClick = onBack) { Text("Done") }
            }
            MutedText("Android grants these on its own settings pages. Selkie says what each does for Linux, then opens the page.",
                Modifier.padding(horizontal = 4.dp))

            SectionTitle("For every container", Modifier.padding(top = 8.dp))
            Group {
                GroupItem("Screen brightness and timeout",
                    supporting = "Modify system settings · " + when {
                        !brightness -> "Off"
                        connected -> "Allowed"
                        else -> "Allowed, and waiting for Selkie to be connected to Android"
                    },
                    leading = { Icon(SelkieIcons.Device, contentDescription = null) },
                    trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) },
                    onClick = { if (brightness) onBrightness() else asking = true })
                GroupItem("Change Do Not Disturb",
                    supporting = "Do Not Disturb access · " + when {
                        !dnd -> "Off"
                        connected -> "Allowed"
                        else -> "Allowed, and waiting for Selkie to be connected to Android"
                    },
                    leading = { Icon(SelkieIcons.Device, contentDescription = null) },
                    trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) },
                    onClick = { if (dnd) onDnd() else askingDnd = true })
                GroupItem("Alarms and timers on time",
                    supporting = "Alarms and reminders · " + (if (exactAlarms) "Allowed" else "Off") +
                        ". A Linux timer that asks to wake the system wakes the phone" +
                        (if (exactAlarms) "." else ", up to several minutes late without this."),
                    leading = { Icon(SelkieIcons.Device, contentDescription = null) },
                    trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) },
                    onClick = onExactAlarms)
                GroupItem("Never stop in the background",
                    supporting = "Battery use · " + (if (unrestricted) "Unrestricted" else "Optimised") +
                        ". A long build or server keeps its full speed while Selkie is off screen" +
                        (if (unrestricted) ", and uses more battery." else " once this is Unrestricted. It uses more battery."),
                    leading = { Icon(SelkieIcons.Device, contentDescription = null) },
                    trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) },
                    onClick = onBattery)
                GroupItem("Full-screen alarms and calls",
                    supporting = "Full-screen notifications · " + (if (fullScreen) "Allowed" else "Off") +
                        ". An urgent alarm or incoming call from a Linux app lights the screen, as Android's own do.",
                    leading = { Icon(SelkieIcons.Device, contentDescription = null) },
                    trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) },
                    onClick = onFullScreen)
                GroupItem("Your phone's files",
                    supporting = "All files access · " + if (files) "Allowed" else "Off",
                    leading = { Icon(SelkieIcons.Storage, contentDescription = null) },
                    trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) },
                    onClick = onFiles)
            }
            MutedText("One answer covers every container: without root mode they run as the same Android app. " +
                "While any image is unsigned, no container gets any of them.", Modifier.padding(horizontal = 4.dp))

            SectionTitle("Root mode only, one container at a time", Modifier.padding(top = 8.dp))
            Group {
                GroupItem("Show Android notifications in Linux",
                    supporting = SpecialAccessText.notifications(eligible, notified, notificationAccess),
                    leading = { Icon(SelkieIcons.Device, contentDescription = null) },
                    trailing = {
                        if (eligible.isEmpty()) StatusChip("Needs root mode", tone = ChipTone.Neutral)
                        else Icon(SelkieIcons.Chevron, contentDescription = null)
                    },
                    onClick = if (eligible.isEmpty()) null else ({ askingNotified = true }))
                GroupItem("VPN from a container",
                    supporting = SpecialAccessText.VPN,
                    leading = { Icon(SelkieIcons.Device, contentDescription = null) },
                    trailing = { StatusChip("Not offered", tone = ChipTone.Neutral) })
            }
            MutedText("Not offered at all: drawing over other apps, installing apps, accessibility, autofill and " +
                "keyboard services.", Modifier.padding(horizontal = 4.dp))
        }
    }
    if (askingNotified) AlertDialog(
        onDismissRequest = { askingNotified = false },
        title = { Text("Show Android's notifications in a container?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(SpecialAccessText.NOTIFICATIONS_ASK, Modifier.padding(bottom = 8.dp))
                for (name in eligible) TextButton(onClick = {
                    askingNotified = false; onNotified(name)
                    if (!notificationAccess) onNotificationAccess()
                }) { Text(if (name == notified) "$name (now)" else name) }
                if (notified != null) TextButton(onClick = { askingNotified = false; onNotified(null) }) { Text("No container") }
                if (notified != null && !notificationAccess)
                    TextButton(onClick = { askingNotified = false; onNotificationAccess() }) { Text("Open Android's setting") }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = { askingNotified = false }) { Text("Not now") } },
    )
    if (asking) AlertDialog(
        onDismissRequest = { asking = false },
        title = { Text("Let Linux change the screen brightness and timeout?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("A Linux program that writes /run/android/display/brightness will move the phone's real " +
                    "backlight. Adaptive brightness turns off when one does. Writing seconds to display/timeout sets how " +
                    "long the screen stays on when nobody touches it.")
                Text("Android calls this \"Modify system settings\". Selkie uses it for these two only.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(onClick = { asking = false; onBrightness() }) { Text("Open Android's setting") } },
        dismissButton = { TextButton(onClick = { asking = false }) { Text("Not now") } },
    )
    if (askingDnd) AlertDialog(
        onDismissRequest = { askingDnd = false },
        title = { Text(DND_ASK_TITLE) },
        text = { Text(DND_ASK_BODY) },
        confirmButton = { TextButton(onClick = { askingDnd = false; onDnd() }) { Text("Open Android's setting") } },
        dismissButton = { TextButton(onClick = { askingDnd = false }) { Text("Not now") } },
    )
}

internal object SpecialAccessText {
    /** Under "Show Android notifications in Linux". */
    fun notifications(eligible: List<String>, notified: String?, access: Boolean): String = when {
        eligible.isEmpty() -> "Without root mode every container could read your messages, so this is not offered. " +
            "It takes a container that is sealed off in root mode and connected to Android."
        notified == null -> "Notification access · Off. One sealed-off container can list them, as files under " +
            "/run/android/notifications."
        !access -> "For $notified · Android's notification access is off"
        else -> "For $notified · Allowed"
    }

    const val NOTIFICATIONS_ASK = "Everything running in the container you pick can read the app, title and text of " +
        "every notification on this phone, messages included, as files under /run/android/notifications. " +
        "No other container gets them. Android asks next, on its \"Notification access\" page."

    const val VPN = "WireGuard or Tailscale in Linux would carry the whole phone's traffic, so it would see all of " +
        "it. Selkie doesn't offer this: Android gives a VPN's tunnel to an app, not to a container."
}

internal const val DND_ASK_TITLE = "Let Linux turn Do Not Disturb on and off?"
internal const val DND_ASK_BODY = "A Linux program that writes off, priority, alarms or silent to " +
    "/run/android/dnd/mode will set the phone's Do Not Disturb. A desktop's own Do Not Disturb switch doesn't do this yet."

@Composable
fun SpecialAccessScreen(service: SessionService, connected: Boolean, onBack: () -> Unit) {
    val ctx = LocalContext.current
    var brightness by remember { mutableStateOf(Settings.System.canWrite(ctx)) }
    var files by remember { mutableStateOf(StorageAccess.granted(ctx)) }
    val notifications = remember { ctx.getSystemService(android.app.NotificationManager::class.java) }
    var dnd by remember { mutableStateOf(notifications.isNotificationPolicyAccessGranted) }
    fun canFullScreen() = android.os.Build.VERSION.SDK_INT < 34 || notifications.canUseFullScreenIntent()
    var fullScreen by remember { mutableStateOf(canFullScreen()) }
    val state by service.state.collectAsState()
    val eligible = io.github.keplersj.selkie.link.AndroidNotifications.eligible(state.trustMembers, state.trustChoices)
    var notified by remember(eligible) { mutableStateOf(service.notificationsChoice()) }
    var notificationAccess by remember { mutableStateOf(io.github.keplersj.selkie.platform.NotificationRelay.granted(ctx)) }
    var exactAlarms by remember { mutableStateOf(io.github.keplersj.selkie.platform.TimerAlarms.exact(ctx)) }
    val power = remember { ctx.getSystemService(android.os.PowerManager::class.java) }
    var unrestricted by remember { mutableStateOf(power.isIgnoringBatteryOptimizations(ctx.packageName)) }
    LifecycleResumeEffect(Unit) {
        unrestricted = power.isIgnoringBatteryOptimizations(ctx.packageName)
        exactAlarms = io.github.keplersj.selkie.platform.TimerAlarms.exact(ctx)
        notificationAccess = io.github.keplersj.selkie.platform.NotificationRelay.granted(ctx)
        service.notificationAccessChanged()
        fullScreen = canFullScreen()
        dnd = notifications.isNotificationPolicyAccessGranted
        brightness = Settings.System.canWrite(ctx)
        files = StorageAccess.granted(ctx)
        // Back from Android's page: running containers get or lose the writable file now.
        service.updateStateWrites()
        onPauseOrDispose {}
    }
    SpecialAccessContent(brightness, files, connected, dnd = dnd, fullScreen = fullScreen,
        eligible = eligible, notified = notified, notificationAccess = notificationAccess,
        exactAlarms = exactAlarms, unrestricted = unrestricted,
        onBattery = {
            // Android's list, where the person picks: asking for it outright takes a permission of its own.
            runCatching { ctx.startActivity(android.content.Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        },
        onExactAlarms = {
            runCatching {
                ctx.startActivity(if (android.os.Build.VERSION.SDK_INT >= 31)
                    Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.fromParts("package", ctx.packageName, null))
                else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", ctx.packageName, null)))
            }
        },
        onNotified = { service.setNotificationsContainer(it); notified = service.notificationsChoice() },
        onNotificationAccess = { runCatching { ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) } },
        onFullScreen = {
            runCatching {
                ctx.startActivity(if (android.os.Build.VERSION.SDK_INT >= 34)
                    Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, android.net.Uri.parse("package:" + ctx.packageName))
                else Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName))
            }
        },
        onDnd = { runCatching { ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) } },
        onBrightness = {
            runCatching {
                ctx.startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.fromParts("package", ctx.packageName, null)))
            }.onFailure { runCatching { ctx.startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS)) } }
        },
        onFiles = {
            if (!StorageAccess.openSettings(ctx)) runCatching {
                ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", ctx.packageName, null)))
            }
        },
        onBack = onBack)
}
