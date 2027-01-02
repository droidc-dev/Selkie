package io.github.keplersj.selkie

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import io.github.keplersj.selkie.link.AndroidState
import io.github.keplersj.selkie.link.PortalAsks
import io.github.keplersj.selkie.link.StateAccess
import io.github.keplersj.selkie.ui.PortalAskScreen
import io.github.keplersj.selkie.ui.SelkieTheme

/**
 * A portal's question for a Linux app ([PortalAsks]), on a Selkie page of its own with Android's bars
 * showing, never drawn inside a session. Allowing the location asks Android for it too, if it hasn't been
 * granted; a no there is a no here. Leaving without answering allows nothing this time.
 */
class PortalAskActivity : ComponentActivity() {
    private var token: String? = null
    private var pending: PortalAsks.Reply = PortalAsks.Reply.Allow
    private val askAndroid = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        finishWith(if (StateAccess.granted(this, AndroidState.Access.Location)) pending else PortalAsks.Reply.Deny)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        token = intent.getStringExtra(PortalAsks.EXTRA_TOKEN)
        savedInstanceState?.getBoolean(STATE_THIS_TIME)?.let { if (it) pending = PortalAsks.Reply.ThisTime }
        // Nothing waits any more when Selkie was started again meanwhile.
        val question = PortalAsks.show(token) ?: run { finish(); return }
        setContent {
            SelkieTheme {
                Surface(Modifier.fillMaxSize().safeDrawingPadding()) {
                    PortalAskScreen(question, onReply = { answer(question, it) })
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_THIS_TIME, pending == PortalAsks.Reply.ThisTime)
    }

    private fun answer(q: PortalAsks.Question, reply: PortalAsks.Reply) {
        val location = (q.request as? PortalAsks.Access)?.what == PortalAsks.What.Location
        val yes = reply == PortalAsks.Reply.Allow || reply == PortalAsks.Reply.ThisTime
        if (location && yes && !StateAccess.granted(this, AndroidState.Access.Location)) {
            pending = reply
            askAndroid.launch(StateAccess.permissions(AndroidState.Access.Location).toTypedArray())
        } else finishWith(reply)
    }

    private fun finishWith(reply: PortalAsks.Reply) {
        PortalAsks.finish(token, reply)
        finish()
    }

    override fun onDestroy() {
        if (isFinishing) PortalAsks.finish(token, PortalAsks.Reply.Dismissed)
        super.onDestroy()
    }

    companion object {
        private const val STATE_THIS_TIME = "this-time"
        fun intent(context: Context, token: String): Intent =
            Intent(context, PortalAskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(PortalAsks.EXTRA_TOKEN, token)
    }
}
