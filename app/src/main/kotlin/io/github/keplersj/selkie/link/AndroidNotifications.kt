package io.github.keplersj.selkie.link

import android.content.SharedPreferences
import io.github.keplersj.selkie.trust.Trust
import io.github.keplersj.selkie.trust.TrustLevel

/**
 * Android's notifications as files for one container (canvas: Perm-Special, "Other apps'
 * notifications"). They hold other people's messages, so they go to one container the person names,
 * and only one that is sealed off in root mode: without that every container could read them.
 */
object AndroidNotifications {
    const val KEY = "notifications.container"
    const val DIR = "notifications"
    const val COUNT = "$DIR/count"
    const val LIST = "$DIR/list"
    /** The most notifications [LIST] holds: the newest. */
    const val MOST = 50

    /** One notification as Android shows it. [app] is the app's name as its icon is labelled. */
    data class Note(val app: String, val title: String?, val text: String?, val time: Long)

    /** A field of [LIST]: one line, no tabs, at most [most] characters. */
    internal fun field(v: String?, most: Int): String =
        v.orEmpty().map { if (it < ' ' || it == '\u007f') ' ' else it }.joinToString("").trim().take(most)

    /**
     * The files: how many there are, and a line each, newest first, as
     * `seconds since 1970<TAB>app<TAB>title<TAB>text`.
     */
    fun files(notes: List<Note>): Map<String, String> {
        val shown = notes.sortedByDescending { it.time }.take(MOST)
        return mapOf(
            COUNT to notes.size.toString(),
            LIST to shown.joinToString("\n") { n ->
                listOf((n.time / 1000).toString(), field(n.app, 64), field(n.title, 128), field(n.text, 512)).joinToString("\t")
            },
        )
    }

    /** The containers that may be given them: sealed off, from a trusted publisher, and connected. */
    fun eligible(members: List<Trust.Member>, choices: Trust.Choices): List<String> =
        members.filter { it.root && Trust.level(it.name, members, choices) == TrustLevel.Connected }.map { it.name }

    /** The container the person named, while it is still [eligible]; null gives them to nobody. */
    fun chosen(prefs: SharedPreferences, members: List<Trust.Member>, choices: Trust.Choices): String? =
        prefs.getString(KEY, null)?.takeIf { it in eligible(members, choices) }

    fun choose(prefs: SharedPreferences, container: String?) {
        prefs.edit().apply { if (container == null) remove(KEY) else putString(KEY, container) }.apply()
    }
}
