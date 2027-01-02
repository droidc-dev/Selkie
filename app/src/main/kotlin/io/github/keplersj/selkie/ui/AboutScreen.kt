package io.github.keplersj.selkie.ui

import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import io.github.keplersj.selkie.BuildConfig
import io.github.keplersj.selkie.engine.DroidcClient
import io.github.keplersj.selkie.engine.DroidcOutcome
import io.github.keplersj.selkie.engine.engineEnvFrom
import io.github.keplersj.selkie.engine.SelkieJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun AboutScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val uri = LocalUriHandler.current
    var droidc by remember { mutableStateOf("…") }
    var protocol by remember { mutableStateOf<Int?>(null) }
    var downloaded by remember { mutableStateOf(false) }
    var proot by remember { mutableStateOf("…") }
    var platform by remember { mutableStateOf("…") }
    LaunchedEffect(Unit) {
        val env = engineEnvFrom(ctx)
        downloaded = env.isDownloadedEngine
        val c = DroidcClient(env)
        droidc = c.version(); protocol = c.versionInfo()?.hostLinkProtocol; proot = c.prootVersion()
        platform = withContext(Dispatchers.IO) {
            when (val o = c.platform()) {
                is DroidcOutcome.Success -> o.data?.let { SelkieJson.encodeToString(
                    kotlinx.serialization.json.JsonElement.serializer(), it) } ?: "?"
                is DroidcOutcome.Failure -> "unavailable (${o.error.message})"
            }
        }
    }
    AboutContent(BuildConfig.VERSION_NAME, BuildConfig.SELKIE_COMMIT, BuildConfig.DROIDC_REF,
        droidc, proot, platform, onOpenSource = { uri.openUri(BuildConfig.PROOT_SOURCE_URL) },
        onBack = onBack, protocol = protocol, downloaded = downloaded)
}

@Composable
fun AboutContent(
    version: String, selkieCommit: String, droidcRef: String, droidc: String, proot: String, platform: String,
    onOpenSource: () -> Unit, onBack: () -> Unit, protocol: Int? = null, downloaded: Boolean = false,
) {
    Column(Modifier.fillMaxSize().pageScroll().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("About Selkie", style = MaterialTheme.typography.headlineMedium)
        Text("Selkie manages Linux containers on Android, as Podman Desktop does for Podman. Cloud native on Android.")
        Text("Containers: droidc, the engine, as Podman is on a PC.")
        Text("Services: rookery, which runs each container's systemd units.")
        Text("Recommended images: Pinniped OS, built for this.")
        Text("Selkie $version ($selkieCommit) (MIT license)")
        Text("Bundled droidc revision $droidcRef")
        Text("droidc: $droidc (${if (downloaded) "downloaded" else "bundled"}, host-link protocol ${protocol ?: "unknown"})")
        Text("proot: $proot")
        HorizontalDivider()
        Text("Device", style = MaterialTheme.typography.titleMedium)
        Text("Model: ${Build.MANUFACTURER} ${Build.MODEL}")
        if (Build.VERSION.SDK_INT >= 31) Text("SoC: ${Build.SOC_MODEL}")
        Text("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ABIs ${Build.SUPPORTED_ABIS.joinToString()}")
        Text("droidc platform: $platform", style = MaterialTheme.typography.bodySmall)
        HorizontalDivider()
        Text("Licenses", style = MaterialTheme.typography.titleMedium)
        Text("Selkie: MIT.")
        Text("Termux terminal-view / terminal-emulator: Apache-2.0 (Termux terminal library exception).")
        Text("proot: GPL-2.0-or-later. Corresponding source is attached to the Selkie GitHub release.")
        TextButton(onClick = onOpenSource) { Text("proot source (GPL-2, on this release)") }
        Text("Desktop portal for images without one: xdg-desktop-portal, GLib and the libraries they need, mostly LGPL-2.1-or-later. The licenses and where to get the sources are in the bundle, in the container under ~/.cache/droidc/portal once an app has used it.")
        Text("GPU render server (in builds that have it): virglrenderer, MIT license, copyright Red Hat and the virglrenderer authors; libepoxy, MIT license, copyright Intel Corporation and others.")
        Text("Terminal font: JetBrains Mono Nerd Font Mono (no ligatures), SIL Open Font License 1.1. Copyright 2020 The JetBrains Mono Project Authors; patched by Nerd Fonts.")
        Text("kotlinx.serialization, kotlinx.coroutines, AndroidX, Jetpack Compose: Apache-2.0.")
        Spacer(Modifier.height(8.dp))
        Button(onClick = onBack) { Text("Back") }
    }
}
