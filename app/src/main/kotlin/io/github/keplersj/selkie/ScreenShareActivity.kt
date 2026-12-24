package io.github.keplersj.selkie

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.os.IBinder
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import io.github.keplersj.selkie.service.SessionService

/**
 * A Linux app asked to share the screen: shows Android's own "share your screen" question, with no
 * window of its own, and hands the answer to the service. A no, or leaving, shares nothing.
 */
class ScreenShareActivity : ComponentActivity() {
    private var service: SessionService? = null
    private var answer: Pair<Int, Intent>? = null
    private var done = false
    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            service = (binder as SessionService.LocalBinder).service
            deliver()
        }
        override fun onServiceDisconnected(name: ComponentName?) { service = null }
    }
    private val ask = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val data = r.data
        if (r.resultCode == Activity.RESULT_OK && data != null) { answer = r.resultCode to data; deliver() }
        else { done = true; service?.refuseScreenShare(); finish() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        bindService(SessionService.intent(this), conn, Context.BIND_AUTO_CREATE)
        if (savedInstanceState != null) return
        val manager = getSystemService(MediaProjectionManager::class.java)
        runCatching { ask.launch(manager.createScreenCaptureIntent()) }.onFailure { finish() }
    }

    /** Hands the yes over once both it and the service are here. */
    private fun deliver() {
        val (code, data) = answer ?: return
        val s = service ?: return
        answer = null
        done = true
        s.startScreenShare(code, data)
        finish()
    }

    override fun onDestroy() {
        if (!done) service?.refuseScreenShare()
        runCatching { unbindService(conn) }
        super.onDestroy()
    }

    companion object {
        fun intent(context: Context): Intent = Intent(context, ScreenShareActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
    }
}
