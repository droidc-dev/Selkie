package io.github.keplersj.selkie.service

import android.content.Context
import android.os.Build
import android.provider.Settings
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import io.github.keplersj.selkie.watch.WatchContainer
import io.github.keplersj.selkie.watch.WatchProtocol
import io.github.keplersj.selkie.watch.WatchRootRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * The watch remote's phone side, over the Wear Data Layer: publishes what each container runs and takes the
 * watch's requests to stop the desktop or close a container's terminals. Does nothing without Play services.
 */
object WatchLink {
    fun start(
        context: Context,
        state: StateFlow<ServiceState>,
        scope: CoroutineScope,
        onStopDesktop: () -> Unit,
        onCloseTerminals: (String) -> Unit,
        onRefuseRoot: (container: String, id: Long) -> Unit,
    ): AutoCloseable {
        val app = context.applicationContext
        val available = runCatching {
            GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(app) == ConnectionResult.SUCCESS
        }.getOrDefault(false)
        if (!available) return AutoCloseable {}
        val data = Wearable.getDataClient(app)
        val messages = Wearable.getMessageClient(app)
        val device = deviceName(app)
        fun publish(containers: List<WatchContainer>, root: List<WatchRootRequest>) {
            val request = PutDataMapRequest.create(WatchProtocol.STATE_PATH).apply {
                dataMap.putString(WatchProtocol.KEY_DEVICE, device)
                dataMap.putString(WatchProtocol.KEY_CONTAINERS, WatchProtocol.encode(containers))
                dataMap.putString(WatchProtocol.KEY_ROOT, WatchProtocol.encodeRoot(root))
            }.asPutDataRequest().setUrgent()
            // No watch, or no Wear OS app on the phone: the call fails and that's fine.
            runCatching { data.putDataItem(request) }
        }
        val listener = MessageClient.OnMessageReceivedListener { event ->
            when (event.path) {
                WatchProtocol.STOP_DESKTOP_PATH -> onStopDesktop()
                WatchProtocol.CLOSE_TERMINALS_PATH -> onCloseTerminals(String(event.data, Charsets.UTF_8))
                WatchProtocol.REFUSE_ROOT_PATH -> WatchProtocol.readRefusal(event.data)?.let { (c, id) -> onRefuseRoot(c, id) }
            }
        }
        runCatching { messages.addListener(listener) }
        val job = scope.launch {
            state.map { watchContainers(it) to watchRootRequests(it) }.distinctUntilChanged()
                .collect { (containers, root) -> publish(containers, root) }
        }
        return AutoCloseable {
            job.cancel()
            runCatching { messages.removeListener(listener) }
            // Selkie has stopped, so nothing runs: say so rather than leave the watch on the last state.
            publish(watchContainers(state.value).map { WatchContainer(it.name) }, emptyList())
        }
    }

    /** Whether this build can talk to a watch at all. */
    const val SUPPORTED = true

    /**
     * Sends an image address to the watches in reach, for a container on the watch itself. A watch
     * takes it only while its own "Send from phone" screen is waiting. [done] gets how many watches
     * it went to, on the main thread.
     */
    fun sendImage(context: Context, ref: String, done: (Int) -> Unit) {
        val app = context.applicationContext
        runCatching {
            Wearable.getNodeClient(app).connectedNodes
                .addOnSuccessListener { nodes ->
                    val messages = Wearable.getMessageClient(app)
                    nodes.forEach { messages.sendMessage(it.id, WatchProtocol.WATCH_IMAGE_PATH, ref.toByteArray(Charsets.UTF_8)) }
                    done(nodes.size)
                }
                .addOnFailureListener { done(0) }
        }.onFailure { done(0) }
    }

    private fun deviceName(context: Context): String =
        runCatching { Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME) }
            .getOrNull()?.takeIf { it.isNotBlank() } ?: Build.MODEL
}
