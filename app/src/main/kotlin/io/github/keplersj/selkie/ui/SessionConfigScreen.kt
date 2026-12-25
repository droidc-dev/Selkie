package io.github.keplersj.selkie.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import io.github.keplersj.selkie.engine.GraphicalSession
import io.github.keplersj.selkie.engine.PipeWireServices

/** One filled-in example of the `containers.droidc.session.*` keys, as editable text. */
private data class Example(val label: String, val name: String, val renderer: String, val exec: String, val services: String)

/**
 * `sh -c` because the Vulkan driver files are named for the machine (`lvp_icd.aarch64.json`) and the socket
 * comes from the environment.
 *
 * Steam's client is an x86 program. On arm64 it starts under FEX, as in Pinniped Leopard's own session script
 * (`FEXBash -c "steam ..."`), and then loads the x86 Vulkan drivers of FEX's root file system. FEX mounts
 * that file system through FUSE, which an Android app doesn't have, so the first start unpacks it into the
 * home directory (a few gigabytes) and points FEX at the copy. The empty `etc/ld.so.preload` in it keeps the
 * x86 loader from reading the guest's list of arm64 shims.
 *
 * Steam brings its own bubblewrap, which hangs without user namespaces. The two BWRAP variables name droidc's
 * stand-in instead; with them Steam's own check of its requirements passes (seen on x86_64, not on arm64).
 */
internal val GAME_MODE_EXEC = "[\"sh\",\"-c\",\"" +
    "m=\$(uname -m); d=/usr/share/vulkan/icd.d; v=\$d/virtio_icd.\$m.json; set -- steam -gamepadui -steamos3; " +
    "if [ \$m = aarch64 ]; then f=\$HOME/.fex-emu; r=\$f/RootFS/Fedora; " +
    "[ -e \$f/Config.json ] || { mkdir -p \$f/RootFS && " +
    "fsck.erofs --extract=\$r /usr/share/fex-emu/RootFS/default.erofs && : > \$r/etc/ld.so.preload && " +
    "echo '{\\\"Config\\\":{\\\"RootFS\\\":\\\"Fedora\\\"}}' > \$f/Config.json; }; " +
    "v=\$d/virtio_icd.x86_64.json:\$d/virtio_icd.i686.json; set -- FEXBash -c 'steam -gamepadui -steamos3'; fi; " +
    "VK_DRIVER_FILES=\$d/lvp_icd.\$m.json exec gamescope --backend wayland -W {width} -H {height} -f --steam -- " +
    "env DISABLE_GAMESCOPE_WSI=1 MESA_VK_WSI_DEBUG=sw VN_DEBUG=vtest VTEST_SOCKET_NAME=\$SELKIE_VENUS_SOCKET " +
    "PRESSURE_VESSEL_BWRAP=/usr/bin/bwrap BWRAP=/usr/bin/bwrap " +
    "VK_DRIVER_FILES=\$v \\\"\$@\\\"" +
    "\"]"

private val EXAMPLES = listOf(
    Example("GNOME (headless)", "GNOME", "screencast",
        """["gnome-shell","--headless"]""", PipeWireServices.JSON),
    Example("Nested compositor", "", "wayland", """["weston","--backend=wayland","--fullscreen"]""", ""),
    // gamescope draws its own output on software Vulkan (Venus has no way to hand it frames); what it runs
    // draws on the device's GPU through Selkie's render server and presents to gamescope's Xwayland as pixels.
    // See "GPU" in docs/architecture.md.
    Example("Game mode (GPU)", "gamescope", "wayland", GAME_MODE_EXEC, ""),
)

/** The device shapes a droidc session can say it suits that Selkie starts sessions on. */
private val SESSION_DEVICES = listOf("phone" to "Phone", "tablet" to "Tablet", "desktop" to "Desktop", "tv" to "TV", "xr" to "Headset")

/**
 * Sets the graphical session for images that don't declare one with `containers.droidc.session.*`
 * labels (`droidc session set`). The image's own labels are used when there is no override.
 */
@Composable
fun SessionConfigScreen(
    current: GraphicalSession?,
    onSave: (renderer: String, exec: String, services: String?, name: String?, devices: List<String>, onDone: (String?) -> Unit) -> Unit,
    onClear: () -> Unit,
    onBack: () -> Unit,
    /** The devices the session in use says it suits. */
    currentDevices: List<String> = emptyList(),
) {
    var devices by remember { mutableStateOf(currentDevices.toSet()) }
    var name by remember { mutableStateOf(current?.name.orEmpty()) }
    var renderer by remember { mutableStateOf(current?.renderer ?: "screencast") }
    var exec by remember { mutableStateOf(current?.exec?.let { list -> list.joinToString(",", "[", "]") { "\"" + it.replace("\"", "\\\"") + "\"" } }.orEmpty()) }
    var services by remember { mutableStateOf(current?.services?.takeIf { it.isNotEmpty() }?.joinToString(",", "[", "]") { cmd ->
        cmd.joinToString(",", "[", "]") { "\"" + it.replace("\"", "\\\"") + "\"" } }.orEmpty()) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val mono = TextStyle(fontFamily = FontFamily.Monospace)

    Column(Modifier.fillMaxSize().pageScroll().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Desktop session", style = MaterialTheme.typography.headlineSmall)
        Text(when (current?.source) {
            "label" -> "This image declares its session with labels. Saving here overrides them."
            "override" -> "Using your settings below."
            else -> "This image doesn't declare a graphical session. Describe how to start it."
        }, style = MaterialTheme.typography.bodyMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (e in EXAMPLES) AssistChip(onClick = {
                name = e.name; renderer = e.renderer; exec = e.exec; services = e.services
            }, label = { Text(e.label) })
        }
        OutlinedTextField(name, { name = it }, label = { Text("Name (XDG_CURRENT_DESKTOP)") }, singleLine = true,
            modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(renderer == "wayland", { renderer = "wayland" }, label = { Text("wayland: nested") })
            FilterChip(renderer == "screencast", { renderer = "screencast" }, label = { Text("screencast: headless") })
        }
        OutlinedTextField(exec, { exec = it }, label = { Text("Command (JSON array; {width} {height} {scale} {wayland_display})") },
            textStyle = mono, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(services, { services = it }, label = { Text("Services started first (JSON array of arrays, optional)") },
            textStyle = mono, modifier = Modifier.fillMaxWidth())
        Text("Made for", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((id, label) in SESSION_DEVICES) FilterChip(id in devices,
                { devices = if (id in devices) devices - id else devices + id }, label = { Text(label) })
        }
        Text(if (devices.isEmpty()) "Any device. Choose some to have Selkie prefer this session there."
            else "Selkie prefers this session on these, and another where the image has one for other devices.",
            style = MaterialTheme.typography.bodySmall)
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = !saving && exec.isNotBlank(), onClick = {
                saving = true; error = null
                onSave(renderer, exec.trim(), services.trim().ifBlank { null }, name.trim().ifBlank { null },
                    SESSION_DEVICES.map { it.first }.filter { it in devices }) { e ->
                    saving = false
                    if (e == null) onBack() else error = e
                }
            }) { Text("Save") }
            if (current?.source == "override") OutlinedButton(onClick = { onClear(); onBack() }) { Text("Use the image's labels") }
            TextButton(onClick = onBack) { Text("Cancel") }
        }
    }
}
