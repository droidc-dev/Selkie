package io.github.keplersj.selkie.wear

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import io.github.keplersj.selkie.engine.DroidcEvent
import io.github.keplersj.selkie.watch.WatchImages
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * What the watch is doing with its own container, for as long as the app's process lives: the
 * download under way, the terminal that is open and the screen of an image that has one. [WatchRunService] keeps the process in the
 * foreground while either is, so turning the wrist away doesn't end them.
 */
object WatchWork {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null

    private val _create = MutableStateFlow<WatchCreate?>(null)
    /** The image being fetched, or the one that failed; null when nothing is. */
    val create: StateFlow<WatchCreate?> = _create

    private val _image = MutableStateFlow<String?>(null)
    /** The image of the watch's container, once [refresh] has read it. */
    val image: StateFlow<String?> = _image

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running

    private val _bytes = MutableStateFlow(0L)
    /** What [image] takes on the watch. */
    val bytes: StateFlow<Long> = _bytes

    fun refresh(engine: WatchEngine) {
        scope.launch { read(engine) }
    }

    private val _session = MutableStateFlow<String?>(null)
    /** The name of the screen [image] brings (a watch shell), when it has one this watch can show. */
    val session: StateFlow<String?> = _session

    private suspend fun read(engine: WatchEngine) {
        val installed = engine.installed()
        _bytes.value = installed?.second ?: 0
        _image.value = installed?.first
        _session.value = if (installed != null) runCatching { engine.sessionName() }.getOrNull() else null
    }

    /**
     * The container's screen: the one that is open, or a new session at [width] by [height] pixels.
     * Throws with the reason when it can't start.
     */
    suspend fun desktop(context: Context, engine: WatchEngine, width: Int, height: Int, round: Boolean): io.github.keplersj.selkie.display.NativeCompositor {
        WatchDesktop.compositor?.takeIf { WatchDesktop.running }?.let { return it }
        val start = engine.session(width, height, round)
        val app = context.applicationContext
        WatchDesktop.start(start.socket, width, height, start.invocation.argv, start.invocation.env, start.log) {
            scope.launch { ended(app) }
        }
        _running.value = true
        WatchRunService.show(context, "${_image.value?.let(WatchImages::nameOf) ?: "A container"} is running")
        return WatchDesktop.compositor ?: error("The screen couldn't start.")
    }

    /** The session ended by itself: the terminal, if one is open, goes on. */
    private fun ended(context: Context) {
        _running.value = WatchTerminal.running
        if (!_running.value && job?.isActive != true) WatchRunService.hide(context)
    }

    /** Fetches [ref] and makes it the watch's container, ending the terminal of the one it replaces. */
    fun start(context: Context, engine: WatchEngine, ref: String) {
        if (job?.isActive == true) return
        stop(context)
        _create.value = WatchCreate(ref)
        WatchRunService.show(context, "Getting ${WatchImages.nameOf(ref)}")
        job = scope.launch {
            var failure: String? = "The engine stopped before it finished."
            try {
                engine.create(ref).collect { event ->
                    when (event) {
                        is DroidcEvent.Progress -> _create.value = WatchCreate(ref, WatchCreate.phase(event.phase),
                            WatchCreate.fraction(event.phase, event.current, event.total))
                        is DroidcEvent.Result -> failure = if (event.ok) null else event.error?.message?.takeIf { it.isNotBlank() }
                            ?: "The image couldn't be installed."
                        else -> {}
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = e.message ?: "The image couldn't be installed."
            } finally {
                WatchRunService.hide(context)
            }
            _create.value = failure?.let { WatchCreate(ref, error = it) }
            if (failure == null) read(engine)
        }
    }

    /** Stops the download, or puts a failure away. What was already downloaded is kept for the next try. */
    fun dismiss(context: Context) {
        job?.cancel()
        job = null
        _create.value = null
        if (!_running.value) WatchRunService.hide(context)
    }

    /** The container's terminal: the open one, or a new one. Throws with the reason when it can't start. */
    suspend fun terminal(context: Context, engine: WatchEngine, client: WatchSessionClient): com.termux.terminal.TerminalSession {
        WatchTerminal.session?.takeIf { it.isRunning }?.let { return it }
        val session = engine.terminal(engine.shell(), client)
        WatchTerminal.set(session)
        _running.value = true
        WatchRunService.show(context, "${_image.value?.let(WatchImages::nameOf) ?: "A container"} is running")
        return session
    }

    /** Ends the terminal and the screen, and everything started from them. */
    fun stop(context: Context) {
        WatchTerminal.stop()
        WatchDesktop.stop()
        _running.value = false
        if (job?.isActive != true) WatchRunService.hide(context)
    }

    /** Whole minutes the container has been running: since its terminal or its screen opened, whichever was first. */
    fun minutes(now: Long = SystemClock.elapsedRealtime()): Long {
        val since = listOfNotNull(WatchTerminal.since.takeIf { WatchTerminal.running }, WatchDesktop.since.takeIf { WatchDesktop.running }).minOrNull()
        return if (_running.value && since != null) ((now - since) / 60_000).coerceAtLeast(0) else 0
    }
}

/** Holds the app in the foreground, with a notification saying why, while [WatchWork] has something going. */
class WatchRunService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val text = intent?.getStringExtra(EXTRA_TEXT) ?: "Selkie is working"
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "On this watch", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, WatchActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_fg)
            .setContentTitle("Selkie")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(ID, notification)
        }
        return START_NOT_STICKY
    }

    companion object {
        private const val CHANNEL = "local"
        private const val ID = 1
        private const val EXTRA_TEXT = "text"

        /** Android refuses this while the app isn't on screen; the work then goes on without the guarantee. */
        fun show(context: Context, text: String) {
            val app = context.applicationContext
            runCatching { app.startForegroundService(Intent(app, WatchRunService::class.java).putExtra(EXTRA_TEXT, text)) }
        }

        fun hide(context: Context) {
            val app = context.applicationContext
            runCatching { app.stopService(Intent(app, WatchRunService::class.java)) }
        }
    }
}
