package io.github.keplersj.selkie.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.keplersj.selkie.engine.EngineBlocker
import io.github.keplersj.selkie.engine.EngineStatus
import io.github.keplersj.selkie.engine.EngineStore.CheckKind

/** One row of Settings' Engine group. [warn] marks one that needs a look. */
data class EngineRow(val title: String, val supporting: String, val warn: Boolean = false, val good: Boolean = false)

private fun shortRevision(revision: String?) = revision?.take(7)

/** `sha256:` and the first 12 hex digits of an index digest. */
private fun shortDigest(digest: String) = digest.take("sha256:".length + 12)

private fun engineName(version: String?) = if (version == null) "droidc" else "droidc $version"

private fun blockerText(blocker: EngineBlocker) = when (blocker) {
    EngineBlocker.TERMINALS -> "terminals"
    EngineBlocker.DESKTOP -> "the desktop"
    EngineBlocker.SERVICES -> "container services"
    EngineBlocker.OPERATION -> "a container operation"
}

/** "a", "a and b", "a, b and c". */
private fun joinWords(items: List<String>) =
    if (items.size < 2) items.joinToString() else items.dropLast(1).joinToString(", ") + " and " + items.last()

/**
 * The rows of Settings' Engine group, in order: the running engine; then either why this build never
 * updates, or the pending engine, the last check and the engines marked bad. [formatTime] turns a check's
 * epoch milliseconds into text, so previews and tests can fix it.
 */
fun engineRows(status: EngineStatus, formatTime: (Long) -> String): List<EngineRow> {
    val rows = mutableListOf<EngineRow>()
    val running = status.running
    val revision = shortRevision(running.revision)?.let { "Revision $it" } ?: "Revision unknown"
    rows += if (running.bundled) {
        EngineRow(
            if (running.version == null) "droidc, bundled with Selkie" else "droidc ${running.version}, bundled with Selkie",
            if (running.version == null) "$revision. This revision has no release version." else revision,
        )
    } else {
        EngineRow("${engineName(running.version)}, downloaded", "$revision · index ${shortDigest(running.digest!!)}")
    }

    when (val updates = status.updates) {
        is EngineStatus.Updates.Off -> {
            rows += when (updates.why) {
                EngineStatus.Why.PLAY_BUILD -> EngineRow("Engine updates are off",
                    "This build never downloads code, so it always runs the engine bundled in the app.")
                EngineStatus.Why.NO_BUNDLED_VERSION -> EngineRow("Engine updates are off",
                    "The bundled engine is a droidc revision with no release version, so Selkie can't tell whether " +
                        "a download is newer. This build never checks and always runs the bundled engine.")
            }
            return rows
        }
        EngineStatus.Updates.On -> {}
    }

    status.pending?.let { pending ->
        val name = engineName(pending.version)
        val rev = shortRevision(pending.revision)?.let { "Revision $it" }
        rows += if (pending.blockers.isEmpty()) {
            EngineRow("$name is ready", listOfNotNull(rev, "Nothing is using the engine, so it takes over in a moment").joinToString(" · "))
        } else {
            val waiting = joinWords(pending.blockers.sortedBy { it.ordinal }.map(::blockerText))
            EngineRow("$name is waiting", listOfNotNull(rev, "It takes over once $waiting have stopped").joinToString(" · "))
        }
    }

    val check = status.lastCheck
    rows += if (check == null) {
        EngineRow("Not checked yet", "Selkie checks when it starts, at most once a day.")
    } else {
        val at = "Checked ${formatTime(check.at)}"
        fun with(detail: String) = if (detail.isBlank()) at else "$at. $detail"
        when (check.kind) {
            CheckKind.UP_TO_DATE -> EngineRow("Up to date", with("No newer droidc release."), good = true)
            CheckKind.STAGED -> EngineRow("Found droidc ${check.detail}", with("Downloaded and verified."), good = true)
            CheckKind.REJECTED -> EngineRow("Newest release rejected", with(check.detail), warn = true)
            CheckKind.FAILED -> EngineRow("Check failed", with(check.detail), warn = true)
        }
    }

    status.bad.forEach { bad ->
        val title = if (bad.version == null) "An engine is marked bad" else "droidc ${bad.version} is marked bad"
        rows += EngineRow(title, "${bad.reason ?: "No reason was recorded"} · ${shortDigest(bad.digest)} · Never used again", warn = true)
    }
    return rows
}

/** [engineRows] as a titled group of Settings. */
@Composable
fun EngineSection(status: EngineStatus, formatTime: (Long) -> String) {
    val cs = MaterialTheme.colorScheme
    SectionTitle("Engine", Modifier.padding(top = 8.dp))
    Group {
        engineRows(status, formatTime).forEach { row ->
            GroupItem(row.title, supporting = row.supporting,
                leading = {
                    Icon(if (row.warn) SelkieIcons.Warn else if (row.good) SelkieIcons.Check else SelkieIcons.Info,
                        contentDescription = null, tint = if (row.warn) cs.error else if (row.good) cs.primary else cs.onSurfaceVariant)
                })
        }
    }
}
