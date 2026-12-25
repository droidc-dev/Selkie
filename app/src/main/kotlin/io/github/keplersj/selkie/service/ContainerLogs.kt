package io.github.keplersj.selkie.service

import io.github.keplersj.selkie.engine.EngineEnv
import java.io.File

/**
 * The logs Selkie keeps for one container, grouped the way the log screen shows them. When what a file
 * records starts again, [begin] puts the earlier run aside; it is kept for [KEEP_DAYS] days.
 */
object ContainerLogs {
    enum class Tab(val label: String) {
        Session("Session"),
        Terminals("Terminals"),
        Services("Services"),
        Engine("Install and updates"),
    }

    data class Source(val tab: Tab, val title: String, val file: File)

    /** How much of a log the screen shows and shares: its end, where the reason usually is. */
    const val MAX_LINES = 400

    fun sources(env: EngineEnv): List<Source> = listOf(
        Source(Tab.Session, "Desktop session", env.desktopLog),
        Source(Tab.Terminals, "Terminals", env.terminalsLog),
        Source(Tab.Services, "User services", env.userServicesLog),
        Source(Tab.Services, "Link to Android", env.hostLinkLog),
        Source(Tab.Services, "Sound", env.audioLog),
        Source(Tab.Services, "Media controls", env.mediaLog),
        Source(Tab.Engine, "droidc", env.droidcLog),
    )

    const val KEEP_DAYS = 7
    private const val KEEP_MS = KEEP_DAYS * 24L * 60 * 60 * 1000
    /** The most earlier runs kept of one log, and the most of one that is worth keeping. */
    private const val KEEP_RUNS = 5
    private const val KEEP_BYTES = 1L shl 20

    /** [file]'s earlier runs, newest first, with when each ended. */
    fun earlier(file: File): List<Pair<Long, File>> = file.parentFile?.listFiles().orEmpty().mapNotNull { f ->
        if (!f.name.startsWith(file.name + ".")) return@mapNotNull null
        f.name.removePrefix(file.name + ".").toLongOrNull()?.let { it to f }
    }.sortedByDescending { it.first }

    /** Call before what [files] record starts again: what they hold becomes an earlier run. */
    fun begin(files: List<File>, now: Long = System.currentTimeMillis()) {
        for (f in files) {
            val ended = f.lastModified()
            if (f.length() in 1..KEEP_BYTES && now - ended < KEEP_MS) f.renameTo(File(f.parentFile, "${f.name}.$ended"))
            else f.delete()
            prune(f, now)
        }
    }

    /** Drops the runs of [file] that are too old, or past the [KEEP_RUNS] newest. */
    fun prune(file: File, now: Long = System.currentTimeMillis()) {
        earlier(file).forEachIndexed { i, (at, f) -> if (i >= KEEP_RUNS || now - at >= KEEP_MS) f.delete() }
    }

    /** Adds one line about a terminal to [file], and drops the lines older than [KEEP_DAYS] days. */
    fun note(file: File, text: String, now: java.time.Instant = java.time.Instant.now()) {
        runCatching {
            val from = now.minusMillis(KEEP_MS)
            val kept = tail(file).filter { l ->
                runCatching { java.time.Instant.parse(l.substringBefore(' ')) }.getOrNull()?.isAfter(from) == true
            }
            file.writeText((kept + "${now.truncatedTo(java.time.temporal.ChronoUnit.SECONDS)} ${text.filterNot { it.isISOControl() }}")
                .joinToString("\n", postfix = "\n"))
        }
    }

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
     * empty logs are left out. Earlier runs follow, each under when it ended.
     */
    fun text(sources: List<Source>, tab: Tab, max: Int = MAX_LINES, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String {
        val mine = sources.filter { it.tab == tab }
        val day = java.time.format.DateTimeFormatter.ofPattern("d MMM HH:mm", java.util.Locale.ROOT).withZone(zone)
        val parts = (mine.map { it.title to tail(it.file, max) } + mine.flatMap { s ->
            earlier(s.file).map { (at, f) -> "${s.title}, until ${day.format(java.time.Instant.ofEpochMilli(at))}" to tail(f, max) }
        }).filter { it.second.isNotEmpty() }
        return when (parts.size) {
            0 -> ""
            1 -> parts[0].second.joinToString("\n")
            else -> parts.joinToString("\n\n") { (title, lines) -> "== $title ==\n" + lines.joinToString("\n") }
        }
    }

    /** What sharing a tab sends: the text, under a line that says what it is. */
    fun shared(container: String, tab: Tab, text: String): String = "Selkie log · $container · ${tab.label}\n\n$text"
}
