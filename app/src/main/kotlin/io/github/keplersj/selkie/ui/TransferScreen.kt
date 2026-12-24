package io.github.keplersj.selkie.ui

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

@Composable
fun TransferScreen(service: SessionService, onCreateAgain: (ContainerMemo.Entry) -> Unit, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val state by service.state.collectAsState()
    val use by produceState<List<ContainerUse>?>(null) {
        value = withContext(Dispatchers.IO) {
            val env = engineEnvFrom(ctx, dns = emptyList())
            StorageUsage.measure(env.droidcRoot, null).containers
        }
    }
    TransferContent(state.missingContainers, use, onCreateAgain = onCreateAgain,
        onForget = { service.forgetRemembered(it.name) }, onBack = onBack)
}
