package dev.droidc.portal

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import dev.droidc.portal.PortalAsks.Reply
import dev.droidc.portal.PortalAsks.What

/**
 * A portal's question ([PortalAsks]) for an app that has no screen of its own for them. The camera and the location
 * are Android's permission prompt, and so are not asked about again once the person answered there; the wallpaper,
 * which Android lets any app set, and which app opens something are a dialog. An APK that carries one Linux app is
 * what its permissions are given to, so Android's answer is the whole answer.
 */
class AskActivity : Activity() {
    private var token: String? = null
    private var dialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        token = intent.getStringExtra(PortalAsks.EXTRA_TOKEN)
        // Nothing waits any more when the app was started again meanwhile.
        when (val r = PortalAsks.show(token)?.request ?: return finish()) {
            is PortalAsks.Access -> when (r.what) {
                // Made again, Android's prompt is still up and its answer comes here.
                What.Camera, What.Location -> if (savedInstanceState == null) requestPermissions(permissions(r.what), 0)
                What.Wallpaper -> askWallpaper()
                null -> done(Reply.Dismissed)
            }
            is PortalAsks.ChooseApp -> chooseApp(r)
        }
    }

    private fun askWallpaper() = show(AlertDialog.Builder(this)
        .setTitle(getString(R.string.portal_wallpaper_title, applicationInfo.loadLabel(packageManager)))
        .setPositiveButton(R.string.portal_allow) { _, _ -> done(Reply.Allow) }
        .setNegativeButton(R.string.portal_deny) { _, _ -> done(Reply.Deny) })

    private fun chooseApp(r: PortalAsks.ChooseApp) = show(AlertDialog.Builder(this)
        .setTitle(r.opens?.let { getString(R.string.portal_open_this_with, it) } ?: getString(R.string.portal_open_with))
        .setSingleChoiceItems(r.apps.map { it.name }.toTypedArray(), r.apps.indexOfFirst { it.id == r.last }) { _, i ->
            done(Reply.App(r.apps[i].id))
        }
        .setNegativeButton(R.string.portal_cancel) { _, _ -> done(Reply.Dismissed) })

    private fun show(b: AlertDialog.Builder) { dialog = b.setOnCancelListener { done(Reply.Dismissed) }.show() }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        done(when {
            // Android's prompt was interrupted, not answered.
            grantResults.isEmpty() -> Reply.Dismissed
            // An approximate location is a yes too.
            grantResults.any { it == PackageManager.PERMISSION_GRANTED } -> Reply.Allow
            else -> Reply.Deny
        })
    }

    private fun done(reply: Reply) {
        PortalAsks.finish(token, reply)
        finish()
    }

    override fun onDestroy() {
        if (isFinishing) PortalAsks.finish(token, Reply.Dismissed)
        dialog?.dismiss()
        super.onDestroy()
    }

    companion object {
        /** What Android calls it; empty for what Android has no permission prompt for. */
        internal fun permissions(what: What): Array<String> = when (what) {
            What.Camera -> arrayOf(Manifest.permission.CAMERA)
            What.Location -> arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            What.Wallpaper -> emptyArray()
        }

        /** Whether Android has already said yes. */
        fun granted(context: Context, what: What): Boolean =
            permissions(what).any { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

        /**
         * Puts [request] to the person; [answer] runs once. False when another question is up or just was, and then
         * [answer] never runs. From any thread.
         */
        fun ask(context: Context, request: PortalAsks.Request, answer: (Reply) -> Unit): Boolean {
            val token = PortalAsks.begin(PortalAsks.Question(request, context.packageName), SystemClock.elapsedRealtime(), answer)
                ?: return false
            val main = Handler(Looper.getMainLooper())
            main.post {
                runCatching {
                    context.startActivity(Intent(context, AskActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(PortalAsks.EXTRA_TOKEN, token))
                }.onFailure { PortalAsks.finish(token, Reply.Dismissed) }
                // Android may not let it start from the background; the app shouldn't wait forever on that.
                main.postDelayed({ PortalAsks.abandonUnshown(token) }, START_TIMEOUT_MS)
            }
            return true
        }
    }
}
