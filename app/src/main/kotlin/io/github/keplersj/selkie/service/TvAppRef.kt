package io.github.keplersj.selkie.service

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** A big-screen app of a container that isn't open: enough to show it on the TV home and to find it again. */
@Serializable
data class TvAppRef(
    /** Its desktop ID. */
    val id: String,
    val name: String,
) {
    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        fun encode(apps: List<TvAppRef>): String = json.encodeToString(ListSerializer(serializer()), apps)
        /** Nothing where [text] can't be read: the list is read again when the container is next opened. */
        fun decode(text: String): List<TvAppRef> =
            runCatching { json.decodeFromString(ListSerializer(serializer()), text) }.getOrDefault(emptyList())
    }
}
