package io.github.keplersj.selkie.link

import android.content.Context
import android.content.Intent
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * A Linux program asked for a fingerprint (canvas: Perm-Quiet, "Fingerprint and face"). droidc's
 * fprintd stand-in sends `verify-user {id}`; Selkie shows Android's own fingerprint, face or screen
 * lock prompt, naming the container, and answers `user-verified {id, ok}`. Nothing about the
 * fingerprint reaches Linux: only yes or no. One question at a time, at most one every few seconds,
 * and only for a container connected to Android (the caller checks).
 */
object GuestVerify {
    const val EXTRA_ID = "id"
    const val EXTRA_CONTAINER = "container"
    /** What the prompt says is asked for, where it isn't a Linux program's own question. */
    const val EXTRA_REASON = "reason"
    const val TITLE = "Confirm it's you"
    /** The least time between two questions, so a container can't keep the prompt on screen. */
    const val MIN_GAP_MS = 3_000L

    /** The request's id, or null when it isn't one droidc would send. */
    fun parse(body: JsonObject): String? =
        runCatching { body["id"]?.jsonPrimitive?.takeIf { it.isString }?.contentOrNull }.getOrNull()
            ?.takeIf { Regex("[A-Za-z0-9_-]{1,64}").matches(it) }

    fun answerLine(id: String, ok: Boolean): String = buildJsonObject {
        put("kind", "user-verified")
        put("id", id)
        put("ok", ok)
    }.toString()

    fun subtitle(container: String): String = "A Linux program in $container is asking"

    private val lock = Any()
    private var waiting: Pair<String, (Boolean) -> Unit>? = null
    private var lastAsked = 0L

    /**
     * Whether a question may be asked at [now]; if so it is the one waiting, answered through [answer].
     * A second question while one waits, or too soon after the last, is refused.
     */
    fun begin(id: String, now: Long, answer: (Boolean) -> Unit): Boolean = synchronized(lock) {
        if (waiting != null || (lastAsked != 0L && now - lastAsked < MIN_GAP_MS)) return false
        waiting = id to answer
        lastAsked = now
        true
    }

    /** Answers the waiting question [id], once. */
    fun finish(id: String, ok: Boolean) {
        val answer = synchronized(lock) { waiting?.takeIf { it.first == id }?.second.also { if (it != null) waiting = null } }
        answer?.invoke(ok)
    }

    internal fun reset() = synchronized(lock) { waiting = null; lastAsked = 0L }

    fun intent(context: Context, id: String, container: String, reason: String? = null): Intent =
        Intent(context, io.github.keplersj.selkie.VerifyActivity::class.java)
            .putExtra(EXTRA_ID, id).putExtra(EXTRA_CONTAINER, container).putExtra(EXTRA_REASON, reason)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
}
