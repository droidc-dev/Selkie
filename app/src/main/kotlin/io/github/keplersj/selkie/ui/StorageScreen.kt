package io.github.keplersj.selkie.ui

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
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.keplersj.selkie.engine.Bind
import io.github.keplersj.selkie.service.SessionService
import io.github.keplersj.selkie.storage.AndroidVolume
import io.github.keplersj.selkie.storage.DEFAULT_USER_DIRS
import io.github.keplersj.selkie.storage.SharedStorage
import io.github.keplersj.selkie.storage.StorageAccess
import io.github.keplersj.selkie.storage.StorageSettings
import io.github.keplersj.selkie.storage.XDG_USER_DIRS

/** The XDG user dirs as GNOME names them, and the Android folder each gets when it is turned on. */
internal val USER_DIR_NAMES = mapOf(
    "DESKTOP" to "Desktop", "DOWNLOAD" to "Downloads", "TEMPLATES" to "Templates", "PUBLICSHARE" to "Public",
    "DOCUMENTS" to "Documents", "MUSIC" to "Music", "PICTURES" to "Pictures", "VIDEOS" to "Videos",
)
internal fun suggestedFolder(key: String): String = DEFAULT_USER_DIRS[key] ?: USER_DIR_NAMES[key] ?: key

/**
 * A container's view of Android's shared storage (#112): All files access, the drives under
 * `/run/media`, which Android folders are the Linux user folders, and binds of the user's own. Every
 * change is saved at once and applies when the container's sessions next start.
 */
@Composable
fun StorageContent(
    granted: Boolean,
    /** Whether Android 11's settings page grants access, rather than a prompt. */
    settingsPage: Boolean,
    settings: StorageSettings,
    volumes: List<AndroidVolume>,
    onAllow: () -> Unit,
    onChange: (StorageSettings) -> Unit,
    onBack: () -> Unit,
    /** The containers whose unsigned image keeps shared storage out of every container; see `Trust`. */
    lowering: List<String> = emptyList(),
    /** Opens the container's home in Android's Files app; null where it isn't listed there. */
    onOpenHome: (() -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val layout = SharedStorage.layout(settings, volumes, "selkie", granted = true)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column(Modifier.widthIn(max = 840.dp).fillMaxWidth().align(Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Android files", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                TextButton(onClick = onBack) { Text("Done") }
            }
            if (onOpenHome != null) {
                SectionTitle("From Android into Linux")
                Group {
                    GroupItem("The container's home folder", supporting = "Listed in Android's Files app, where other apps can " +
                        "open and save in it too",
                        leading = { Icon(SelkieIcons.Open, contentDescription = null) },
                        trailing = { TextButton(onClick = onOpenHome) { Text("Open in Files") } })
                    GroupItem("Share and Open with", supporting = "Send a file to Selkie from any Android app. It goes in as a copy.",
                        leading = { Icon(SelkieIcons.Download, contentDescription = null) })
                }
                SectionTitle("From Linux into Android", Modifier.padding(top = 8.dp))
            }
            if (lowering.isNotEmpty()) SelkieCard(Modifier.fillMaxWidth(), tone = CardTone.Error) {
                Text("Not shared with your containers", style = MaterialTheme.typography.titleMedium)
                Text("${TrustText.names(lowering)} ${if (lowering.size == 1) "has" else "have"} an image Selkie can't vouch " +
                    "for, and every container can reach the others. No container sees your phone's files until " +
                    "${if (lowering.size == 1) "it is" else "they are"} removed or changed to a trusted image.")
            }
            MutedText("Linux apps in this container see your phone's files where a Linux desktop keeps them. " +
                "Changes apply the next time the container starts.")

            Group {
                GroupItem(if (granted) "Selkie can use your files" else "Selkie can't see your files",
                    supporting = if (granted) "All files access is on" else if (settingsPage)
                        "Turn on All files access for Selkie in Android's settings" else "Android asks you to allow it",
                    leading = { Icon(if (granted) SelkieIcons.Check else SelkieIcons.Warn, contentDescription = null,
                        tint = if (granted) cs.primary else cs.error) },
                    trailing = { if (!granted) TextButton(onClick = onAllow) { Text("Allow") } })
            }

            SectionTitle("Drives", Modifier.padding(top = 8.dp))
            Group {
                GroupItem("Show drives in /run/media", supporting = "Internal storage and any SD card or USB drive, " +
                    "as Linux mounts a drive",
                    leading = { Icon(SelkieIcons.Storage, contentDescription = null) },
                    trailing = { Switch(settings.volumes, { onChange(settings.copy(volumes = it)) }) })
                if (settings.volumes) for (b in layout.binds.filter { it.guest.startsWith("/run/media/") }) {
                    val v = volumes.firstOrNull { it.path == b.host }
                    GroupItem(v?.label?.ifBlank { null } ?: b.host, supporting = b.guest, muted = true)
                }
            }

            SectionTitle("Linux folders", Modifier.padding(top = 8.dp))
            MutedText("Folders on internal storage that Files and file choosers open as your own.")
            Group {
                for (key in XDG_USER_DIRS) {
                    val folder = settings.userDirs[key]
                    Column {
                        GroupItem(USER_DIR_NAMES[key] ?: key,
                            supporting = folder?.let { "Internal storage › $it" } ?: "Kept in the container",
                            trailing = { Switch(folder != null, { on ->
                                onChange(settings.copy(userDirs = if (on) settings.userDirs + (key to suggestedFolder(key))
                                    else settings.userDirs - key))
                            }, enabled = settings.volumes) })
                        if (folder != null && settings.volumes) FolderField(folder) { f ->
                            onChange(settings.copy(userDirs = settings.userDirs + (key to f)))
                        }
                    }
                }
            }

            SectionTitle("Your own folders", Modifier.padding(top = 8.dp))
            Group {
                for (b in settings.extra) GroupItem(b.guest, supporting = b.host,
                    leading = { Icon(SelkieIcons.Storage, contentDescription = null) },
                    trailing = { TextButton(onClick = { onChange(settings.copy(extra = settings.extra - b)) }) { Text("Remove") } })
                AddBind(volumes) { b -> onChange(settings.copy(extra = settings.extra + b)) }
            }
        }
    }
}

/** The Android folder for one Linux folder, saved while it is a folder Selkie can bind. */
@Composable
private fun FolderField(folder: String, onSave: (String) -> Unit) {
    var text by remember(folder) { mutableStateOf(folder) }
    val ok = SharedStorage.isCleanFolder(text.trim('/'))
    OutlinedTextField(text, { text = it; if (SharedStorage.isCleanFolder(it.trim('/'))) onSave(it.trim('/')) },
        label = { Text("Folder on internal storage") }, singleLine = true, isError = !ok,
        supportingText = if (ok) null else ({ Text("A folder name, like Download or DCIM/Camera") }),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))
}

@Composable
private fun AddBind(volumes: List<AndroidVolume>, onAdd: (Bind) -> Unit) {
    val primary = volumes.firstOrNull { it.primary }?.path ?: "/storage/emulated/0"
    var host by remember { mutableStateOf("$primary/") }
    var guest by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(host, { host = it; error = null }, label = { Text("Android folder") }, singleLine = true,
            modifier = Modifier.fillMaxWidth())
        OutlinedTextField(guest, { guest = it; error = null }, label = { Text("Linux path, like /mnt/projects") },
            singleLine = true, modifier = Modifier.fillMaxWidth())
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button(enabled = guest.isNotBlank(), onClick = {
            val b = Bind(host.trim().trimEnd('/'), guest.trim().trimEnd('/'))
            error = SharedStorage.problem(b, volumes)
            if (error == null) { onAdd(b); guest = "" }
        }) { Text("Add folder") }
    }
}

/** [StorageContent] for [container]. */
@Composable
fun StorageScreen(service: SessionService, container: String, onBack: () -> Unit) {
    val ctx = LocalContext.current
    var granted by remember { mutableStateOf(StorageAccess.granted(ctx)) }
    var volumes by remember { mutableStateOf(StorageAccess.volumes(ctx)) }
    var settings by remember(container) { mutableStateOf(service.storageSettings(container)) }
    LifecycleResumeEffect(Unit) {
        granted = StorageAccess.granted(ctx)
        volumes = StorageAccess.volumes(ctx)
        onPauseOrDispose {}
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        granted = StorageAccess.granted(ctx)
    }
    val state by service.state.collectAsState()
    StorageContent(granted, StorageAccess.usesSettingsPage, settings, volumes,
        lowering = io.github.keplersj.selkie.trust.Trust.lowering(state.trustMembers).map { it.name },
        onAllow = { if (!StorageAccess.openSettings(ctx)) ask.launch(StorageAccess.LEGACY_PERMISSIONS) },
        onChange = { s -> settings = s; service.setStorage(container, s) },
        onOpenHome = if (io.github.keplersj.selkie.files.ContainerDocuments.shown(ctx, container))
            ({ io.github.keplersj.selkie.files.ContainerDocuments.open(ctx, container) }) else null,
        onBack = onBack)
}
