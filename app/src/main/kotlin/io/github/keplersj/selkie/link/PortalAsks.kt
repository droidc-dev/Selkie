package io.github.keplersj.selkie.link

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * The questions xdg-desktop-portal asks for a Linux app, in an image with no desktop's own to draw them:
 * "may this app use the camera, the location, the wallpaper?" (`access`) and "which app opens this?"
 * (`choose-app`). droidc serves the portal's two interfaces and passes each question on here
 * (droidc's docs/android-integration.md).
 *
 * The portal keeps a yes or a no for good. A yes is only the portal's: what the person allowed in Selkie
 * is what counts. A no is Selkie's to remember, until the container stops, so the guest hears
 * only that nobody answered. What an app is called is the container's word, and the text it would like to
 * see asked is not shown at all.
 *
 * One question at a time, and not too often, so a container can't keep a question on screen.
 */
object PortalAsks {
    /** What `droidc host-link` is told Selkie answers; it serves neither without. */
    const val ANSWERS = "access,choose-app"

    const val EXTRA_TOKEN = "token"
    /** The least time between two questions. */
    const val MIN_GAP_MS = 2_000L
    private const val MAX_APPS = 100
    private const val MAX_TEXT = 200

    enum class What(val key: String) { Camera("camera"), Location("location"), Wallpaper("wallpaper") }

    data class AppChoice(val id: String, val name: String)

    sealed interface Request {
        val id: String
        /** The asking app's id, as the container has it. */
        val app: String?
        fun errorLine(why: String): String
    }

    /** [what] is null for something Selkie has no question for. */
    data class Access(override val id: String, override val app: String?, val what: What?) : Request {
        /** A yes is kept by the portal. Anything else is "nobody answered", which it asks again. */
        fun answerLine(allowed: Boolean): String = line(ACCESS_RESULT, id) {
            if (allowed) put("allowed", true) else put("cancelled", true)
        }
        override fun errorLine(why: String): String = line(ACCESS_RESULT, id) { put("error", why) }
    }

    /** [last] is the app used last time, or the default; [opens] the link or the file's name. */
    data class ChooseApp(override val id: String, override val app: String?, val apps: List<AppChoice>,
                         val last: String?, val opens: String?) : Request {
        /** [chosen] null: the person chose none. */
        fun answerLine(chosen: String?): String = line(CHOOSE_APP_RESULT, id) {
            if (chosen != null) put("app", chosen) else put("cancelled", true)
        }
        override fun errorLine(why: String): String = line(CHOOSE_APP_RESULT, id) { put("error", why) }
    }

    private const val ACCESS_RESULT = "access-result"
    private const val CHOOSE_APP_RESULT = "choose-app-result"

    private fun line(kind: String, id: String, answer: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): String =
        buildJsonObject { put("kind", kind); put("id", id); answer() }.toString()

    private fun JsonObject.text(key: String): String? =
        runCatching { this[key]?.jsonPrimitive?.takeIf { it.isString }?.contentOrNull }.getOrNull()

    /** Guest text as one short line: no line breaks, and nothing that turns the text around. */
    private fun clean(s: String?): String? =
        s?.filterNot { it.isISOControl() || it.category == CharCategory.FORMAT }?.trim()?.take(MAX_TEXT)?.ifEmpty { null }

    private fun id(body: JsonObject): String? = body.text("id")?.takeIf { Regex("[A-Za-z0-9_-]{1,64}").matches(it) }

    fun parseAccess(body: JsonObject): Access? = id(body)?.let { id ->
        Access(id, clean(body.text("app_id")), What.entries.firstOrNull { it.key == body.text("what") })
    }

    fun parseChooseApp(body: JsonObject): ChooseApp? {
        val id = id(body) ?: return null
        val apps = (body["apps"] as? JsonArray).orEmpty().mapNotNull { a ->
            val app = a as? JsonObject ?: return@mapNotNull null
            // The id goes back as it came, so it is not cleaned; only the name is shown.
            app.text("id")?.takeIf { it.isNotEmpty() }?.let { AppChoice(it, clean(app.text("name")) ?: clean(it) ?: return@mapNotNull null) }
        }.distinctBy { it.id }.take(MAX_APPS)
        if (apps.isEmpty()) return null
        return ChooseApp(id, clean(body.text("app_id")), apps, body.text("last"), clean(body.text("opens")))
    }

    /** What the person answered. Leaving is [Dismissed]: nothing is allowed, and nothing remembered. */
    sealed interface Reply {
        data object Allow : Reply
        /** Until everything stops. */
        data object ThisTime : Reply
        data object Deny : Reply
        data object Dismissed : Reply
        data class App(val id: String) : Reply
    }

    /** [request] as the person sees it. [sealed]: the answer is this container's alone. */
    data class Question(val request: Request, val container: String, val image: String? = null, val sealed: Boolean = false)

    private class Waiting(val token: String, val question: Question, val answer: (Reply) -> Unit) { var shown = false }

    private val lock = Any()
    private var waiting: Waiting? = null
    private var lastAsked = 0L
    private var count = 0L
    private val refused = mutableSetOf<Pair<String, What>>()

    /**
     * Makes [question] the one waiting, answered through [answer], and returns the token its page is
     * started with. Null while another waits, or too soon after the last.
     */
    fun begin(question: Question, now: Long, answer: (Reply) -> Unit): String? = synchronized(lock) {
        if (waiting != null || (lastAsked != 0L && now - lastAsked < MIN_GAP_MS)) return null
        lastAsked = now
        "ask-${++count}".also { waiting = Waiting(it, question, answer) }
    }

    /** The question the page was started for, if it still waits. */
    fun show(token: String?): Question? = synchronized(lock) { waiting?.takeIf { it.token == token }?.also { it.shown = true }?.question }

    /** Answers the question [token], once. */
    fun finish(token: String?, reply: Reply) {
        val w = synchronized(lock) { waiting?.takeIf { it.token == token }?.also { waiting = null } } ?: return
        val what = (w.question.request as? Access)?.what
        if (reply == Reply.Deny && what != null) synchronized(lock) { refused += w.question.container to what }
        w.answer(reply)
    }

    /** Dismisses a question whose page never showed: Android may not let one start from the background. */
    fun abandonUnshown(token: String) {
        if (synchronized(lock) { waiting?.takeIf { it.token == token }?.shown == false }) finish(token, Reply.Dismissed)
    }

    /** Whether the person said no to this since [container] started. */
    fun isRefused(container: String, what: What): Boolean = synchronized(lock) { container to what in refused }

    /** [container] stopped: it is asked about again. */
    fun forget(container: String) { synchronized(lock) { refused.removeAll { it.first == container } } }

    internal fun reset() = synchronized(lock) { waiting = null; lastAsked = 0L; refused.clear() }
}
