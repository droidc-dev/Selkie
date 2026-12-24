package io.github.keplersj.selkie.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import io.github.keplersj.selkie.engine.rootModeEnabled
import io.github.keplersj.selkie.files.HomeFiles
import io.github.keplersj.selkie.transfer.ContainerBackup
import kotlinx.coroutines.launch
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.keplersj.selkie.engine.engineEnvFrom
import io.github.keplersj.selkie.service.SessionService
import io.github.keplersj.selkie.storage.ContainerUse
import io.github.keplersj.selkie.storage.StorageUsage
import io.github.keplersj.selkie.transfer.ContainerMemo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** `default 9.8 GB, work 6.1 GB. Android's backup holds 25 MB per app.` */
internal fun notCarriedText(use: List<ContainerUse>?): String = when {
    use == null -> "Measuring… Android's backup holds 25 MB per app."
    use.isEmpty() -> "Android's backup holds 25 MB per app, and a container is gigabytes."
    else -> use.joinToString(", ") { "${it.name} ${formatBytes(it.total)}" } + ". Android's backup holds 25 MB per app."
}

/** One container on the backup list: whether a backup can be made now, and why not. */
data class BackupRow(val name: String, val note: String, val enabled: Boolean)

/** Why a container can't be backed up or restored into right now, or null when it can. */
internal fun backupBlocked(running: Boolean): String? =
    if (running) "Running. Stop it first, so the files don't change while they are copied." else null

/**
 * Saves [name]'s backup to [out]. A root-mode container's files belong to its own users, so root makes
 * that one, with the container's own tar ([RootBackup]).
 */
internal suspend fun saveBackup(service: SessionService, root: java.io.File, name: String, note: ContainerBackup.Note,
                                out: java.io.OutputStream, system: Boolean): ContainerBackup.Saved =
    if (rootModeEnabled(service, name)) {
        service.rootOneOff(name, io.github.keplersj.selkie.transfer.RootBackup.saveCommand(system)) { p ->
            io.github.keplersj.selkie.transfer.RootBackup.save(note.copy(system = system), p, out)
        }
    } else ContainerBackup.save(HomeFiles.homeDir(root, name), note, out, system = if (system) HomeFiles.varDir(root, name) else null)

/**
 * Restores the backup in [input] into [note]'s container, with `/var` when [system] asks and the backup
 * has it. In root mode the container's own tar unpacks it inside the container; system changes are
 * only restored there from a backup that kept the files' owners.
 */
internal suspend fun restoreBackup(service: SessionService, root: java.io.File, note: ContainerBackup.Note,
                                   input: java.io.InputStream, system: Boolean): ContainerBackup.Restored =
    if (rootModeEnabled(service, note.container)) {
        val sys = system && note.system && note.owners
        service.rootOneOff(note.container, io.github.keplersj.selkie.transfer.RootBackup.restoreCommand(note.owners, sys)) { p ->
            io.github.keplersj.selkie.transfer.RootBackup.restore(input, p, leftOut = if (note.system && !sys) 1 else 0)
        }
    } else ContainerBackup.restore(input, HomeFiles.homeDir(root, note.container),
        system = if (system && note.system) HomeFiles.varDir(root, note.container) else null)

/** `Saved work's files`, with what was left out. */
internal fun backupResult(container: String, saved: ContainerBackup.Saved): String =
    (if (saved.files < 0) "Saved $container's files, as root" else "Saved ${saved.files} files from $container") + if (saved.skipped > 0) ". ${saved.skipped} couldn't be read and were left out." else ""

/** The choice to also restore `/var`, and what it risks: more when the container's image isn't the backup's. */
internal fun systemRestoreWarning(backupImage: String, installedImage: String?): String =
    "Also restore system changes (/var). " + if (installedImage == backupImage) "They replace what this container has there."
    else "This backup is from ${imageTitle(backupImage)}, not this container's image, so the container may stop working."

/** Selkie can't tell when this is about to happen, so the card always shows where there is something to lose. */
internal const val REPLACED_NOTE = "Moving to a differently signed build of Selkie means uninstalling this one, and " +
    "Android then deletes every container. Uninstalling Selkie does the same. Back them up first."

internal fun backupAllTitle(rows: List<BackupRow>): String = "Back up all ${rows.count { it.enabled }}"

/** Where they go, and which containers are left out and why they would be. */
internal fun backupAllNote(rows: List<BackupRow>): String {
    val out = rows.filter { !it.enabled }.map { it.name }
    return "One file each, in a folder you choose" + when (out.size) {
        0 -> ""
        1 -> ". Not ${out[0]}: it is running."
        else -> ". Not ${out.dropLast(1).joinToString(", ")} or ${out.last()}: they are running."
    }
}

/** What "Back up all" did: [done] by container, [failed] the ones that couldn't be written. */
internal fun backupAllResult(done: Map<String, ContainerBackup.Saved>, failed: List<String>): String {
    val files = done.values.sumOf { maxOf(0, it.files) }
    val counted = done.values.all { it.files >= 0 }
    val skipped = done.values.sumOf { it.skipped }
    return listOfNotNull(
        if (done.isEmpty()) null else "Saved ${done.size} ${if (done.size == 1) "backup" else "backups"}" +
            if (counted) ", $files files in all" else "",
        if (skipped > 0) "$skipped couldn't be read and were left out" else null,
        if (failed.isEmpty()) null else "Couldn't save ${failed.joinToString(", ")}",
    ).joinToString(". ").ifEmpty { "Nothing to back up" }
}

/** What Selkie asks when a backup file is shared to it. */
internal data class BackupAsk(val title: String, val body: String, val canRestore: Boolean)

internal fun backupArrived(container: String, image: String, here: Boolean, blocked: String?): BackupAsk = when {
    !here -> BackupAsk("$container isn't on this device",
        "This is a Selkie backup of $container, made from $image. Create $container in Selkie first, then share the " +
            "backup again or use Restore from a backup file. You can also keep it as a file in a container.", false)
    blocked != null -> BackupAsk("Can't restore into $container now", blocked, false)
    else -> BackupAsk("Restore $container's files?",
        "This is a Selkie backup of $container. Its files replace files with the same name in $container's home folder; " +
            "files that are only in the container stay. System changes in the backup are left out here: restore from " +
            "Selkie's Moving to a new phone screen to choose them.", true)
}

internal fun restoreResult(container: String, r: ContainerBackup.Restored): String =
    listOfNotNull(if (r.files < 0) "Restored the backup into $container, as root" else "Restored ${r.files} files into $container",
        if (r.refused > 0) "${r.refused} entries were refused" else null,
        if (r.leftOut > 0) "The backup's system changes were left out" else null).joinToString(". ") +
        if (r.refused > 0 || r.leftOut > 0) "." else ""

/**
 * What Android's backup takes to a new phone, what it leaves, and the containers it brought the names
 * of. [missing] are those not on this phone; [use] is what the installed ones take, or null while measured.
 */
@Composable
fun TransferContent(
    missing: List<ContainerMemo.Entry>,
    use: List<ContainerUse>?,
    onCreateAgain: (ContainerMemo.Entry) -> Unit,
    onForget: (ContainerMemo.Entry) -> Unit,
    onBack: () -> Unit,
    backups: List<BackupRow> = emptyList(),
    /** What is being copied now, such as `Saving work…`, or null. */
    busy: String? = null,
    result: String? = null,
    onBackup: (String) -> Unit = {},
    onRestore: () -> Unit = {},
    /** Saves a backup of every container that can be backed up now, into a folder the person picks. */
    onBackupAll: () -> Unit = {},
    /** Whether backups made now also take the container's `/var`. */
    system: Boolean = false,
    onSystem: (Boolean) -> Unit = {},
) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column(Modifier.widthIn(max = 840.dp).fillMaxWidth().align(Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Moving to a new phone", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                TextButton(onClick = onBack) { Text("Done") }
            }
            MutedText("Android's backup is small, so it carries the list of your containers but not what is in them.",
                Modifier.padding(horizontal = 4.dp))

            if (missing.isNotEmpty()) {
                SectionTitle("Not on this phone yet", Modifier.padding(top = 8.dp))
                Group {
                    for (m in missing) GroupItem(m.name, supporting = imageTitle(m.imageRef),
                        leading = { ContainerMark(m.name, size = 40.dp) },
                        trailing = {
                            TextButton(onClick = { onForget(m) }) { Text("Forget") }
                            TextButton(onClick = { onCreateAgain(m) }) { Text("Create again") }
                        })
                }
                MutedText("Create again downloads the same image, checks its signature, and starts with an empty home folder.",
                    Modifier.padding(horizontal = 4.dp))
            }

            SectionTitle("Keep a container's files yourself", Modifier.padding(top = 8.dp))
            if (busy != null) Row(Modifier.padding(4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
                Text(busy)
            }
            if (result != null && busy == null) SelkieCard(Modifier.fillMaxWidth()) { Text(result) }
            Group {
                for (b in backups) GroupItem(b.name, supporting = b.note,
                    leading = { ContainerMark(b.name, size = 40.dp) },
                    trailing = { TextButton(onClick = { onBackup(b.name) }, enabled = b.enabled && busy == null) { Text("Save a backup") } })
                if (backups.count { it.enabled } > 1) GroupItem(backupAllTitle(backups),
                    supporting = backupAllNote(backups),
                    leading = { Icon(SelkieIcons.Download, contentDescription = null) },
                    trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) },
                    onClick = if (busy == null) onBackupAll else null)
                GroupItem("Restore from a backup file",
                    supporting = "Puts a backup's files into its container. Files with the same name are replaced.",
                    leading = { Icon(SelkieIcons.Rollback, contentDescription = null) },
                    trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) },
                    onClick = if (busy == null) onRestore else null)
            }
            if (backups.isNotEmpty()) SelkieCard(Modifier.fillMaxWidth(), tone = CardTone.Low) {
                Text("Before Selkie is replaced", style = MaterialTheme.typography.titleMedium)
                MutedText(REPLACED_NOTE)
            }
            Group {
                GroupItem("Include system changes",
                    supporting = "Also saves /var: what was installed or changed outside the home folder. Bigger, and " +
                        "only safe to restore into the same image.",
                    trailing = { androidx.compose.material3.Switch(checked = system, onCheckedChange = onSystem, enabled = busy == null) })
            }
            MutedText("A backup is one file you keep outside Selkie: the container's home folder, and its name and image. " +
                "Not the image, which is downloaded and checked again" +
                (if (system) "." else ", and not changes to the system outside the home folder."),
                Modifier.padding(horizontal = 4.dp))

            SectionTitle("Comes with Android's backup", Modifier.padding(top = 8.dp))
            Group {
                GroupItem("The list of containers", supporting = "Each one's name and the image it was made from",
                    leading = { Icon(SelkieIcons.Check, contentDescription = null) })
            }

            SectionTitle("Does not come", Modifier.padding(top = 8.dp))
            Group {
                GroupItem("What is inside each container", supporting = notCarriedText(use),
                    leading = { Icon(SelkieIcons.Storage, contentDescription = null) })
                GroupItem("Selkie's settings and what you allowed",
                    supporting = "Android integration, root mode, shared folders and Android's permissions are asked again on the new phone",
                    leading = { Icon(SelkieIcons.Shield, contentDescription = null) })
            }
        }
    }
}

internal const val SEND_NOTE = "A folder can be internal storage, an SD card, a USB drive or a cloud folder. " +
    "Another device goes through Android's share sheet, such as Quick Share to a device nearby: Selkie first makes " +
    "the backup in its own space, so it needs that much room free, and removes it the next time you send one. " +
    "On the other device, choosing Selkie offers to restore it."

/** A backup written into Selkie's cache to be handed to Android's share sheet. */
internal object BackupShare {
    const val DIR = "backup-share"

    /** The share folder, emptied: one backup is kept there at a time. */
    fun freshDir(cache: java.io.File): java.io.File {
        val dir = java.io.File(cache, DIR)
        dir.listFiles()?.forEach { if (it.isFile) it.delete() }
        dir.mkdirs()
        return dir
    }

    fun intent(ctx: android.content.Context, file: java.io.File): android.content.Intent {
        val uri = androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".backups", file)
        val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("application/x-tar")
            .putExtra(android.content.Intent.EXTRA_STREAM, uri)
            .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = android.content.ClipData.newRawUri(file.name, uri)
        return android.content.Intent.createChooser(send, "Send ${file.name}")
    }
}

@Composable
fun TransferScreen(service: SessionService, onCreateAgain: (ContainerMemo.Entry) -> Unit, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val state by service.state.collectAsState()
    val scope = rememberCoroutineScope()
    val root = remember { engineEnvFrom(ctx, dns = emptyList()).droidcRoot }
    var busy by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf<String?>(null) }
    /** The container whose backup is waiting for "where to". */
    var saveTo by remember { mutableStateOf<String?>(null) }
    var system by remember { mutableStateOf(false) }
    /** Asked for at restore, for a backup that holds the system's changes. Off each time. */
    var restoreSystem by remember { mutableStateOf(false) }
    /** A backup that was chosen and read, waiting for the person's answer. */
    var chosen by remember { mutableStateOf<Pair<Uri, ContainerBackup.Note>?>(null) }
    val use by produceState<List<ContainerUse>?>(null, busy) {
        value = withContext(Dispatchers.IO) { StorageUsage.measure(root, null).containers }
    }
    val installed = summaries(state)
    fun blocked(name: String): String? = backupBlocked(
        running = installed.firstOrNull { it.name == name }?.running == true || state.desktopContainer == name)

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/x-tar")) { uri ->
        val name = saving
        saving = null
        if (uri == null || name == null) return@rememberLauncherForActivityResult
        val image = installed.firstOrNull { it.name == name }?.imageRef.orEmpty()
        busy = "Saving $name…"
        scope.launch {
            result = withContext(Dispatchers.IO) {
                runCatching {
                    val note = ContainerBackup.Note(container = name, image = image, created = java.time.Instant.now().toString())
                    ctx.contentResolver.openOutputStream(uri, "wt")!!.buffered().use { out ->
                        backupResult(name, saveBackup(service, root, name, note, out, system))
                    }
                }.getOrElse { "Couldn't save the backup: ${it.message ?: it.javaClass.simpleName}" }
            }
            busy = null
        }
    }
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree == null) return@rememberLauncherForActivityResult
        val names = installed.map { it.name }.filter { blocked(it) == null }
        val images = installed.associate { it.name to it.imageRef.orEmpty() }
        scope.launch {
            val done = LinkedHashMap<String, ContainerBackup.Saved>()
            val failed = ArrayList<String>()
            val dir = android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, android.provider.DocumentsContract.getTreeDocumentId(tree))
            for (name in names) {
                busy = "Saving $name…"
                val saved = withContext(Dispatchers.IO) {
                    runCatching {
                        val file = android.provider.DocumentsContract.createDocument(ctx.contentResolver, dir, "application/x-tar",
                            ContainerBackup.fileName(name))!!
                        val note = ContainerBackup.Note(container = name, image = images[name].orEmpty(), created = java.time.Instant.now().toString())
                        ctx.contentResolver.openOutputStream(file, "wt")!!.buffered().use { out ->
                            saveBackup(service, root, name, note, out, system)
                        }
                    }.getOrNull()
                }
                if (saved == null) failed.add(name) else done[name] = saved
            }
            result = backupAllResult(done, failed)
            busy = null
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val note = withContext(Dispatchers.IO) {
                runCatching { ctx.contentResolver.openInputStream(uri)?.buffered()?.use(ContainerBackup::readNote) }.getOrNull()
            }
            restoreSystem = false
            if (note == null) result = "That file isn't a Selkie backup." else chosen = uri to note
        }
    }

    TransferContent(state.missingContainers, use, onCreateAgain = onCreateAgain,
        onForget = { service.forgetRemembered(it.name) }, onBack = onBack,
        backups = installed.map { c ->
            val why = blocked(c.name)
            BackupRow(c.name, why ?: use?.firstOrNull { it.name == c.name }?.let { "Your files: ${formatBytes(it.yourFiles)}" } ?: "Measuring…",
                enabled = why == null)
        },
        busy = busy, result = result,
        onBackup = { name -> result = null; saveTo = name },
        onRestore = { result = null; open.launch(arrayOf("*/*")) },
        onBackupAll = { result = null; folder.launch(null) },
        system = system, onSystem = { system = it })

    saveTo?.let { name ->
        AlertDialog(
            onDismissRequest = { saveTo = null },
            title = { Text("Save $name's backup to") },
            text = { Text(SEND_NOTE) },
            confirmButton = { TextButton(onClick = { saveTo = null; saving = name; save.launch(ContainerBackup.fileName(name)) }) {
                Text("A folder you choose") } },
            dismissButton = { TextButton(onClick = {
                saveTo = null
                val image = installed.firstOrNull { it.name == name }?.imageRef.orEmpty()
                busy = "Saving $name…"
                scope.launch {
                    val file = withContext(Dispatchers.IO) {
                        runCatching {
                            val dir = BackupShare.freshDir(ctx.cacheDir)
                            val f = java.io.File(dir, ContainerBackup.fileName(name))
                            val note = ContainerBackup.Note(container = name, image = image, created = java.time.Instant.now().toString())
                            f.outputStream().buffered().use { out ->
                                saveBackup(service, root, name, note, out, system)
                            }
                            f
                        }.onFailure { BackupShare.freshDir(ctx.cacheDir) }
                    }
                    busy = null
                    file.fold(
                        onSuccess = { f ->
                            result = "$name's backup is ready to send. On the other device, choose Selkie to restore it, or save the file and use Restore from a backup file."
                            runCatching { ctx.startActivity(BackupShare.intent(ctx, f)) }
                                .onFailure { result = "No app on this phone can send the backup." }
                        },
                        onFailure = { result = "Couldn't make the backup: ${it.message ?: it.javaClass.simpleName}" })
                }
            }) { Text("Another device") } },
        )
    }

    chosen?.let { (uri, note) ->
        val here = installed.any { it.name == note.container }
        val why = if (here) blocked(note.container) else null
        AlertDialog(
            onDismissRequest = { chosen = null },
            title = { Text(if (here) "Restore ${note.container}'s files?" else "${note.container} isn't on this phone") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(when {
                    !here -> "This backup is of ${note.container}, made from ${imageTitle(note.image)}. Create ${note.container} " +
                        "first, then restore the backup into it."
                    why != null -> why
                    else -> "Files in the backup replace files with the same name in ${note.container}'s home folder. " +
                        "Files that are only in the container stay."
                })
                if (here && why == null && note.system) Row(verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.Checkbox(checked = restoreSystem, onCheckedChange = { restoreSystem = it })
                    Text(systemRestoreWarning(note.image, installed.firstOrNull { it.name == note.container }?.imageRef))
                }
            } },
            confirmButton = {
                when {
                    !here -> TextButton(onClick = { chosen = null; onCreateAgain(ContainerMemo.Entry(note.container, note.image)) }) {
                        Text("Create ${note.container}")
                    }
                    why != null -> TextButton(onClick = { chosen = null }) { Text("OK") }
                    else -> TextButton(onClick = {
                        chosen = null
                        busy = "Restoring ${note.container}…"
                        scope.launch {
                            result = withContext(Dispatchers.IO) {
                                runCatching {
                                    ctx.contentResolver.openInputStream(uri)!!.buffered().use { input ->
                                        restoreResult(note.container, restoreBackup(service, root, note, input, restoreSystem))
                                    }
                                }.getOrElse { "Couldn't restore the backup: ${it.message ?: it.javaClass.simpleName}" }
                            }
                            busy = null
                        }
                    }) { Text("Restore") }
                }
            },
            dismissButton = { if (!here || why == null) TextButton(onClick = { chosen = null }) { Text("Cancel") } },
        )
    }
}
