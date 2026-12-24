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
) {
    var asking by remember { mutableStateOf(false) }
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
                GroupItem("Screen brightness",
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
        }
    }
    if (asking) AlertDialog(
        onDismissRequest = { asking = false },
        title = { Text("Let Linux change the screen brightness?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("A Linux program that writes /run/android/display/brightness will move the phone's real " +
                    "backlight. Adaptive brightness turns off when one does.")
                Text("Android calls this \"Modify system settings\". Selkie uses it for brightness only.",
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
    LifecycleResumeEffect(Unit) {
        fullScreen = canFullScreen()
        dnd = notifications.isNotificationPolicyAccessGranted
        brightness = Settings.System.canWrite(ctx)
        files = StorageAccess.granted(ctx)
        // Back from Android's page: running containers get or lose the writable file now.
        service.updateStateWrites()
        onPauseOrDispose {}
    }
    SpecialAccessContent(brightness, files, connected, dnd = dnd, fullScreen = fullScreen,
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
