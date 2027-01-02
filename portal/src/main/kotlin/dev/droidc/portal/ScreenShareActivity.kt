package dev.droidc.portal

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

/**
 * A Linux app asked to share the screen: shows Android's own "share your screen" question, with no
 * window of its own, and hands the answer to whoever called [ask]. A no, or leaving, shares nothing.
 */
class ScreenShareActivity : ComponentActivity() {
    /** Android's yes, as `MediaProjectionManager.getMediaProjection` takes it. */
    class Grant(val resultCode: Int, val data: Intent)

    private val question = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val data = r.data
        answer(if (r.resultCode == Activity.RESULT_OK && data != null) Grant(r.resultCode, data) else null)
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Made again: Android's question is still up, and its answer comes here.
        if (savedInstanceState != null) return
        // Nobody waits any more.
        if (!shown()) return finish()
        val manager = getSystemService(MediaProjectionManager::class.java)
        runCatching { question.launch(manager.createScreenCaptureIntent()) }.onFailure { finish() }
    }

    override fun onDestroy() {
        if (isFinishing) answer(null)
        super.onDestroy()
    }

    private class Waiting(val answer: (Grant?) -> Unit) { var shown = false }

    companion object {
        private val lock = Any()
        private var waiting: Waiting? = null

        private fun shown(): Boolean = synchronized(lock) { waiting?.also { it.shown = true } != null }

        private fun answer(grant: Grant?) {
            synchronized(lock) { waiting.also { waiting = null } }?.answer?.invoke(grant)
        }

        /**
         * Asks the person through Android. [answer] runs once, on the main thread: with Android's yes, or with null for
         * a no, for a question that never showed, and when another one takes its place. Call it on the main thread.
         */
        fun ask(context: Context, answer: (Grant?) -> Unit) {
            val mine = Waiting(answer)
            synchronized(lock) { waiting.also { waiting = mine } }?.answer?.invoke(null)
            val started = runCatching {
                context.startActivity(Intent(context, ScreenShareActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
            }.isSuccess
            if (!started) return answer(null)
            // Android may not let it start from the background.
            Handler(Looper.getMainLooper()).postDelayed({
                if (synchronized(lock) { waiting === mine && !mine.shown }) answer(null)
            }, START_TIMEOUT_MS)
        }
    }
}
