package io.github.keplersj.selkie.transfer

import android.content.SharedPreferences
import io.github.keplersj.selkie.engine.SessionChoice
import io.github.keplersj.selkie.engine.ShapeChange
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * What a person chose about a container that is safe to carry to another phone: which session starts on
 * each shape of device. It travels in Android's backup ([ContainerMemo]) and in a backup file
 * ([ContainerBackup.Note]). Trust, root answers and what Android allowed never do; they are asked again.
 */
@Serializable
data class ContainerChoices(
    /** Whether the session follows the device's shape. */
    val byDevice: Boolean = true,
    /** Session ids by device shape, or `any`. */
    val sessions: Map<String, String> = emptyMap(),
    /** Keeps the running session when the device changes shape. */
    val keepShape: Boolean = false,
) {
    /** Only what Selkie could have written itself: this came from a file or a backup. */
    fun valid(): Boolean = sessions.size <= 16 && sessions.all { (shape, id) -> shape.matches(WORD) && id.matches(ID) }

    fun encode(): String = json.encodeToString(serializer(), this)

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        private val WORD = Regex("[a-z]{1,16}")
        private val ID = Regex("[A-Za-z0-9._@+-]{1,128}")

        fun decode(s: String): ContainerChoices? = runCatching { json.decodeFromString<ContainerChoices>(s) }.getOrNull()?.takeIf { it.valid() }

        /** [container]'s choices, or null when nothing was chosen. */
        fun read(prefs: SharedPreferences, container: String): ContainerChoices? =
            ContainerChoices(SessionChoice.byDevice(prefs, container), SessionChoice.all(prefs, container),
                container in ShapeChange.keptContainers(prefs)).takeIf { it != ContainerChoices() && it.valid() }

        /** Gives [container] these choices, unless something was already chosen for it here. */
        fun apply(prefs: SharedPreferences, container: String, choices: ContainerChoices) {
            if (!choices.valid() || read(prefs, container) != null) return
            SessionChoice.writeByDevice(prefs, container, choices.byDevice)
            SessionChoice.writeAll(prefs, container, choices.sessions)
            if (choices.keepShape) ShapeChange.keep(prefs, container)
        }
    }
}
