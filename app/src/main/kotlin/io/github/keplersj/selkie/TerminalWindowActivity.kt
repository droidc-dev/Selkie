package io.github.keplersj.selkie

import android.app.Activity
import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import io.github.keplersj.selkie.service.SessionService
import io.github.keplersj.selkie.ui.LocalFold
import io.github.keplersj.selkie.ui.SelkieTheme
import io.github.keplersj.selkie.ui.TerminalScreen
import io.github.keplersj.selkie.ui.rememberFold

/**
 * One terminal in an Android window of its own (canvas: Desktop-Window), for desktop windowing,
 * split screen and connected displays: it moves, snaps and resizes like any Android window, and
 * has its own entry in Recents. The terminal keeps running in Selkie when the window is closed.
 */
class TerminalWindowActivity : ComponentActivity() {
    private val serviceState = mutableStateOf<SessionService?>(null)
    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            serviceState.value = (binder as SessionService.LocalBinder).service
        }
        override fun onServiceDisconnected(name: ComponentName?) { serviceState.value = null }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = sessionId(intent?.data)
        bindService(SessionService.intent(this), conn, Context.BIND_AUTO_CREATE)
        setContent {
            val fold by rememberFold(this)
            SelkieTheme {
                CompositionLocalProvider(LocalFold provides fold) {
                    Surface(Modifier.fillMaxSize()) {
                        val service = serviceState.value
                        if (service != null) {
                            val state by service.state.collectAsState()
                            val info = state.sessions.firstOrNull { it.id == id }
                            // The terminal is gone (it exited, or Selkie was restarted): so is its window.
                            if (id == null || service.terminalSession(id) == null) LaunchedEffect(Unit) { finishAndRemoveTask() }
                            else {
                                LaunchedEffect(info?.title, info?.container) {
                                    val label = windowTitle(info?.title, info?.container)
                                    setTitle(label)
                                    setTaskDescription(
                                        if (android.os.Build.VERSION.SDK_INT >= 33) ActivityManager.TaskDescription.Builder().setLabel(label).build()
                                        else @Suppress("DEPRECATION") ActivityManager.TaskDescription(label))
                                }
                                TerminalScreen(service, onBack = { finishAndRemoveTask() }, initialSession = id)
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        runCatching { unbindService(conn) }
        super.onDestroy()
    }

    internal companion object {
        const val SCHEME = "selkie-terminal"

        /** The intent's data: one document, and so one window, per terminal. */
        fun uri(sessionId: String): Uri = Uri.fromParts(SCHEME, sessionId, null)

        fun sessionId(data: Uri?): String? = data?.takeIf { it.scheme == SCHEME }?.schemeSpecificPart?.takeIf { it.isNotEmpty() }

        /** `bash · default`, as Android's window bar and Recents show it. */
        fun windowTitle(title: String?, container: String?): String =
            listOfNotNull(title?.takeIf { it.isNotBlank() } ?: "Terminal", container?.takeIf { it.isNotBlank() }).joinToString(" · ")

        /**
         * Whether a terminal opened from [activity] should get a window of its own: only where Android
         * is showing windows side by side already. On a phone's full screen it opens in place.
         */
        fun wanted(activity: Activity): Boolean = activity.isInMultiWindowMode

        /** Opens [sessionId] in its window, beside the one it was opened from where Android allows. */
        fun open(activity: Activity, sessionId: String) {
            activity.startActivity(Intent(activity, TerminalWindowActivity::class.java).setData(uri(sessionId))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT))
        }
    }
}
