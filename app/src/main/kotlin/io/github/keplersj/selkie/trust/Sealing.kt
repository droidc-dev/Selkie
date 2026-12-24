package io.github.keplersj.selkie.trust

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * Whether a root-mode container is sealed off from the others (canvas: Phone-Integrations-Root).
 *
 * droidc's `enter --seal` runs the container in a user namespace with ids of its own, so its root is
 * root only inside it. Selkie counts a container as sealed, with a trust level of its own instead of
 * the group's ([Trust.Member.root]), only when all of this holds: root mode is on for it, there is a
 * `su` to run it with, the engine has the feature, and the engine's own check passed on this device
 * (the kernel needs user namespaces and id-mapped mounts on the filesystem holding the container).
 * Anything less and the container is started as before and stays in the group.
 */
object Sealing {
    /** The name of `enter --seal` in the engine's `version`. */
    const val FEATURE = "enter-seal"

    /** The name of `enter --join` in the engine's `version`: a whole session in one root-mode container. */
    const val JOIN = "enter-join"

    /** Whether to ask the engine at all: its check runs as root, which may ask the person. */
    fun mayAsk(rootMode: Boolean, su: Boolean, features: Set<String>): Boolean =
        rootMode && su && FEATURE in features

    /** `seal-check`'s answer. Only a plain `"sealed": true` counts. */
    fun answer(data: JsonElement?): Boolean =
        ((data as? JsonObject)?.get("sealed") as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull == true
}
