package dev.droidc.portal

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Links the desktop opened (`xdg-open`, a GNOME app, the OpenURI portal), sent by `droidc host-link` as
 * `open-uri` lines and opened with Android's own apps: the browser for web links, the mail, phone, SMS or
 * maps app for the others. droidc only sends these schemes; they are checked again here, since a link is the
 * guest choosing which Android app to start.
 */
object OpenUri {
    /** `android-app://<package>`: an Android app, started as its icon would. */
    const val APP_SCHEME = "android-app"
    val SCHEMES = setOf("http", "https", "mailto", "tel", "sms", "geo", APP_SCHEME)

    private const val TAG = "PortalLinks"
    private val PACKAGE = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")

    /** The link in an `open-uri` line, if Android should open it. */
    fun uriFrom(body: JsonObject): String? {
        val uri = runCatching { body["uri"]?.jsonPrimitive?.contentOrNull }.getOrNull() ?: return null
        return uri.takeIf { allowed(it) }
    }

    fun validPackage(pkg: String): Boolean = pkg.length <= 255 && PACKAGE.matches(pkg)

    /** The package an `android-app://<package>` link names, or null for anything more than that. */
    fun packageFrom(uri: String): String? {
        val rest = uri.substringAfter("$APP_SCHEME://", "").takeIf { uri.lowercase().startsWith("$APP_SCHEME://") } ?: return null
        return rest.trimEnd('/').takeIf(::validPackage)
    }

    fun allowed(uri: String): Boolean {
        val colon = uri.indexOf(':')
        if (colon <= 0 || colon == uri.length - 1 || uri.length > 8192) return false
        if (uri.any { it.isISOControl() }) return false
        val scheme = uri.substring(0, colon).lowercase()
        // An app link names a package and nothing else: no path, query or fragment to hand the app.
        if (scheme == APP_SCHEME) return packageFrom(uri) != null
        return scheme in SCHEMES
    }

    /** Opens [uri] in a new task. False when no app takes it. */
    fun open(context: Context, uri: String): Boolean {
        packageFrom(uri)?.let { pkg ->
            // The app's own launcher activity, as tapping its icon would start it.
            val launch = context.packageManager.getLaunchIntentForPackage(pkg) ?: run {
                Log.w(TAG, "no app to open for an app link"); return false
            }
            return try { context.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true }
            catch (e: Exception) { Log.w(TAG, "could not open an app: ${e.message}"); false }
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uri))
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(intent)
            Log.i(TAG, "opened a ${uri.substringBefore(':')} link")
            true
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "no app opens ${uri.substringBefore(':')} links")
            false
        } catch (e: SecurityException) {
            Log.w(TAG, "could not open a ${uri.substringBefore(':')} link: ${e.message}")
            false
        }
    }
}
