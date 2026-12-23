package io.github.keplersj.selkie.service

import io.github.keplersj.selkie.engine.EngineEnv
import java.io.File

/**
 * The logs Selkie keeps for one container, grouped the way the log screen shows them. Each file is
 * written again when what it records next starts, so a log is of the last run only.
 */
object ContainerLogs {
    enum class Tab(val label: String) {
        Session("Session"),
        Services("Services"),
        Engine("Install and updates"),
    }

    data class Source(val tab: Tab, val title: String, val file: File)

    /** How much of a log the screen shows and shares: its end, where the reason usually is. */
    const val MAX_LINES = 400

    fun sources(env: EngineEnv): List<Source> = listOf(
        Source(Tab.Session, "Desktop session", env.desktopLog),
        Source(Tab.Services, "User services", env.userServicesLog),
        Source(Tab.Services, "Link to Android", env.hostLinkLog),
        Source(Tab.Services, "Sound", env.audioLog),
        Source(Tab.Services, "Media controls", env.mediaLog),
        Source(Tab.Engine, "droidc", env.droidcLog),
    )

    /** The last [max] lines of [file]; empty when it isn't there or can't be read. */
    fun tail(file: File, max: Int = MAX_LINES): List<String> = try {
        val kept = ArrayDeque<String>()
        file.useLines { lines ->
            for (line in lines) {
                if (kept.size == max) kept.removeFirst()
                kept.addLast(line)
            }
        }
        kept.toList()
    } catch (_: Exception) { emptyList() }

    /**
     * One tab's text. With more than one log that has anything in it, each goes under its title;
     * empty logs are left out.
     */
    fun text(sources: List<Source>, tab: Tab, max: Int = MAX_LINES): String {
        val parts = sources.filter { it.tab == tab }.map { it.title to tail(it.file, max) }.filter { it.second.isNotEmpty() }
        return when (parts.size) {
            0 -> ""
            1 -> parts[0].second.joinToString("\n")
            else -> parts.joinToString("\n\n") { (title, lines) -> "== $title ==\n" + lines.joinToString("\n") }
        }
    }

    /** What sharing a tab sends: the text, under a line that says what it is. */
    fun shared(container: String, tab: Tab, text: String): String = "Selkie log · $container · ${tab.label}\n\n$text"
}
