package io.github.keplersj.selkie

import android.app.Activity
import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import io.github.keplersj.selkie.service.DesktopState
import io.github.keplersj.selkie.service.SessionService
import io.github.keplersj.selkie.ui.DesktopScreen
import io.github.keplersj.selkie.ui.LocalFold
import io.github.keplersj.selkie.ui.SelkieTheme
import io.github.keplersj.selkie.ui.rememberFold

/**
 * The desktop in an Android window of its own (canvas: Desktop-Window), for desktop windowing, split
 * screen and connected displays: it moves, snaps and resizes like any Android window and has its own
 * entry in Recents, beside Selkie's. The desktop keeps running when the window is closed. There is one
 * desktop at a time, so there is one such window.
 */
class DesktopWindowActivity : ComponentActivity() {
    private val serviceState = mutableStateOf<SessionService?>(null)
    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            serviceState.value = (binder as SessionService.LocalBinder).service
        }
        override fun onServiceDisconnected(name: ComponentName?) { serviceState.value = null }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        bindService(SessionService.intent(this), conn, Context.BIND_AUTO_CREATE)
        setContent {
            val fold by rememberFold(this)
            SelkieTheme {
                CompositionLocalProvider(LocalFold provides fold) {
                    Surface(Modifier.fillMaxSize()) {
                        val service = serviceState.value ?: return@Surface
                        val state by service.state.collectAsState()
                        LaunchedEffect(state.desktopContainer) {
                            val label = windowTitle(state.desktopContainer)
                            setTitle(label)
                            setTaskDescription(
                                if (android.os.Build.VERSION.SDK_INT >= 33) ActivityManager.TaskDescription.Builder().setLabel(label).build()
                                else @Suppress("DEPRECATION") ActivityManager.TaskDescription(label))
                        }
                        // A desktop that was here and is now stopped (Stop, or its ended session dismissed
                        // from Selkie's own window) leaves nothing to show. The wait lets a restart,
                        // which passes through stopped, keep the window.
                        var wasActive by remember { mutableStateOf(false) }
                        LaunchedEffect(state.desktop) {
                            if (leavesWindowEmpty(wasActive, state.desktop)) {
                                kotlinx.coroutines.delay(RESTART_GRACE_MS)
                                finishAndRemoveTask()
                            }
                            if (state.desktop !is DesktopState.Stopped) wasActive = true
                        }
                        // Android's own bars stay: in a window there is nothing to hide them from.
                        DesktopScreen(service, immersive = false,
                            onTerminal = ::openSelkie, onSessions = ::openSelkie, onLogs = ::openLogs,
                            onBack = { finishAndRemoveTask() })
                    }
                }
            }
        }
    }

    /** Terminals, the session chooser and logs live in Selkie's own window. */
    private fun openSelkie() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT))
    }

    private fun openLogs(container: String) {
        startActivity(Intent(this, MainActivity::class.java).setAction(MainActivity.ACTION_LOGS)
            .putExtra(MainActivity.EXTRA_CONTAINER, container)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT))
    }

    override fun onDestroy() {
        runCatching { unbindService(conn) }
        super.onDestroy()
    }

    internal companion object {
        /** `Desktop · default`, as Android's window bar and Recents show it. */
        fun windowTitle(container: String?): String =
            listOfNotNull("Desktop", container?.takeIf { it.isNotBlank() }).joinToString(" · ")

        /** Only where Android is showing windows side by side already; on a full screen it opens in place. */
        fun wanted(activity: Activity): Boolean = activity.isInMultiWindowMode

        /** Whether Android lets Selkie open the desktop on the connected display [id]. */
        fun allowedOn(context: Context, id: Int): Boolean = runCatching {
            context.getSystemService(ActivityManager::class.java)
                .isActivityStartAllowedOnDisplay(context, id, Intent(context, DesktopWindowActivity::class.java))
        }.getOrDefault(false)

        /** Moves the desktop to the connected display [id]; whether Android took it. */
        fun openOn(activity: Activity, id: Int): Boolean = runCatching {
            activity.startActivity(Intent(activity, DesktopWindowActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                android.app.ActivityOptions.makeBasic().setLaunchDisplayId(id).toBundle())
        }.isSuccess

        fun open(activity: Activity) {
            activity.startActivity(Intent(activity, DesktopWindowActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT))
        }
    }
}

/** How long a stopped desktop may stay stopped before its window closes: a restart is back sooner. */
private const val RESTART_GRACE_MS = 600L

/** Whether the desktop window has nothing left to show: its desktop ran or ended here and is now stopped. */
internal fun leavesWindowEmpty(wasActive: Boolean, desktop: DesktopState): Boolean =
    wasActive && desktop is DesktopState.Stopped
