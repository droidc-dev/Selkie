package io.github.keplersj.selkie

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.IBinder
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import io.github.keplersj.selkie.camera.CameraChoice
import io.github.keplersj.selkie.service.SessionService
import io.github.keplersj.selkie.ui.CameraAskScreen
import io.github.keplersj.selkie.ui.SelkieTheme

/**
 * A container asked for the camera: a Selkie screen of its own with Android's bars showing, never drawn
 * inside a session. Allowing asks Android for the camera too, if it hasn't been granted; a no there is
 * a no here. Leaving without answering is "Don't allow" for this time only.
 */
class CameraAskActivity : ComponentActivity() {
    private var service: SessionService? = null
    private var pending: CameraChoice? = null
    private var answered = false
    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            service = (binder as SessionService.LocalBinder).service.also { it.cameraAskShown() }
        }
        override fun onServiceDisconnected(name: ComponentName?) { service = null }
    }
    private val askAndroid = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        finishWith(if (granted) pending ?: CameraChoice.Deny else CameraChoice.Deny)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        bindService(SessionService.intent(this), conn, Context.BIND_AUTO_CREATE)
        val container = intent.getStringExtra(EXTRA_CONTAINER) ?: run { finish(); return }
        setContent {
            SelkieTheme {
                Surface(Modifier.fillMaxSize().safeDrawingPadding()) {
                    CameraAskScreen(container, image = intent.getStringExtra(EXTRA_IMAGE),
                        sealed = intent.getBooleanExtra(EXTRA_SEALED, false), onAnswer = ::answer)
                }
            }
        }
    }

    private fun answer(c: CameraChoice) {
        val granted = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (c == CameraChoice.Deny || granted) finishWith(c) else { pending = c; askAndroid.launch(Manifest.permission.CAMERA) }
    }

    private fun finishWith(c: CameraChoice) {
        answered = true
        service?.answerCamera(c)
        finish()
    }

    override fun onDestroy() {
        // Dismissed without an answer: nothing is allowed, and the next program to ask raises it again.
        if (!answered && isFinishing) service?.answerCamera(CameraChoice.Deny, remember = false)
        runCatching { unbindService(conn) }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_CONTAINER = "container"
        const val EXTRA_IMAGE = "image"
        const val EXTRA_SEALED = "sealed"
        fun intent(context: Context, container: String, image: String?, sealed: Boolean = false): Intent =
            Intent(context, CameraAskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(EXTRA_CONTAINER, container).putExtra(EXTRA_IMAGE, image)
                .putExtra(EXTRA_SEALED, sealed)
    }
}
