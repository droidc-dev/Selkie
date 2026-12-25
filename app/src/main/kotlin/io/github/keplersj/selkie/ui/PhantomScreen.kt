package io.github.keplersj.selkie.ui

import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/** Where Build number is: Samsung keeps it one level deeper than Android does. */
internal fun buildNumberPath(manufacturer: String, tablet: Boolean): String {
    val about = if (tablet) "About tablet" else "About phone"
    return if (manufacturer.equals("samsung", ignoreCase = true)) "Settings › $about › Software information › tap Build number 7 times"
    else "Settings › $about › tap Build number 7 times"
}

/** First-run screen: Android kills proot's children unless child process restrictions are off (canvas: Phone-FirstRun). */
@Composable
fun PhantomScreen(
    stillRestricted: Boolean,
    unverified: Boolean = false,
    onRecheck: () -> Unit,
    onContinueAnyway: () -> Unit,
    /** Set where an su binary exists: turns the setting off with root instead. */
    onFixWithRoot: (() -> Unit)? = null,
    /** Whether Developer options are already on, which is the first step. */
    developer: Boolean = developerOptions(LocalContext.current),
    manufacturer: String = Build.MANUFACTURER,
) {
    val ctx = LocalContext.current
    val tablet = currentDeviceClass() != DeviceClass.Phone
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 24.dp)) {
        Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().align(Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(if (stillRestricted) "One setting to change first" else "Nothing to change", style = MaterialTheme.typography.headlineMedium)
            Text(if (stillRestricted) "Android stops the extra processes a Linux container starts. Turn that off once, in Developer options."
                else "Android's limit on extra processes is off, so it leaves your containers alone.",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Group {
                Step(1, developer, "Turn on Developer options", buildNumberPath(manufacturer, tablet) + ". Enter your PIN if asked")
                Step(2, !stillRestricted, "Turn on \"Disable child process restrictions\"", "In Developer options, near the bottom")
                Step(3, !stillRestricted, "Come back here", "Selkie checks again by itself")
            }
            if (stillRestricted) SelkieCard(Modifier.fillMaxWidth(), tone = CardTone.Error) {
                Text(if (unverified) "Selkie can't read this setting on this device. If you already turned it on, continue anyway."
                    else "Still restricted. Terminals and the desktop would be closed without warning, often within minutes.")
            }
            if (stillRestricted) Button(modifier = Modifier.fillMaxWidth(), onClick = {
                ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }) { Text("Open Developer options") }
            if (stillRestricted && onFixWithRoot != null) {
                FilledTonalButton(onClick = onFixWithRoot, modifier = Modifier.fillMaxWidth()) { Text("Turn it off with root") }
                MutedText("This device is rooted, so Selkie can change the setting itself. Your root manager asks first.")
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                if (stillRestricted) TextButton(onClick = onRecheck) { Text("Check again") }
                TextButton(onClick = onContinueAnyway) { Text(if (stillRestricted) "Continue anyway" else "Done") }
            }
        }
    }
}

@Composable
private fun Step(n: Int, done: Boolean, title: String, body: String) = GroupItem(title, supporting = body, leading = {
    Surface(Modifier.size(32.dp), shape = androidx.compose.foundation.shape.CircleShape,
        color = if (done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondaryContainer) {
        Box(contentAlignment = Alignment.Center) {
            if (done) Icon(SelkieIcons.Check, contentDescription = "Done", Modifier.size(18.dp))
            else Text("$n", style = MaterialTheme.typography.labelLarge)
        }
    }
})

private fun developerOptions(ctx: android.content.Context): Boolean =
    runCatching { Settings.Global.getInt(ctx.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1 }.getOrDefault(false)
