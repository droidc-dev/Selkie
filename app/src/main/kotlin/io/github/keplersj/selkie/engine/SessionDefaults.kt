package io.github.keplersj.selkie.engine

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

/** Updates only Selkie's helper services, never the user's session command or picker choice. */
object SessionDefaults {
    private const val GENERATED_SERVICES = "_selkie_services"
    private val current = Json.parseToJsonElement(PipeWireServices.JSON).jsonArray

    // The exact pre-#96 default. Keep this frozen even if the current PipeWire wrapper changes.
    private const val LEGACY_PIPEWIRE =
        "for f in /etc/pipewire/pipewire.conf /usr/share/pipewire/pipewire.conf; do " +
        "[ -r \"\$f\" ] || continue; c=\"\${XDG_RUNTIME_DIR:-/tmp}/pipewire-selkie.conf\"; " +
        "sed 's/^\\([[:space:]]*\\)#access\\.socket = .*/\\1access.socket = { pipewire-0 = \"unrestricted\", pipewire-0-manager = \"unrestricted\" }/' " +
        "\"\$f\" > \"\$c\" " +
        "&& grep -q '^[[:space:]]*access.socket' \"\$c\" && exec pipewire -c \"\$c\"; done; exec pipewire"
    private val legacy = JsonArray(listOf(
        JsonArray(listOf("sh", "-c", LEGACY_PIPEWIRE).map(::JsonPrimitive)),
        JsonArray(listOf(JsonPrimitive("wireplumber"))),
    ))

    /**
     * The snapshot is an extra field droidc ignores. A services edit invalidates it, so future
     * builds leave custom services alone. Unmarked files are adopted only on an exact default match.
     */
    internal fun updated(override: JsonObject, defaults: JsonArray = current): JsonObject {
        val services = override["services"] as? JsonArray ?: return override
        val generated = override[GENERATED_SERVICES]
        val managed = if (generated != null) generated == services else services == legacy || services == current
        if (!managed) return override
        return JsonObject(override + mapOf("services" to defaults, GENERATED_SERVICES to defaults))
    }

    /** Call before shell-spec, so the keeper, desktop and standalone apps see the updated definition. */
    @Synchronized
    fun refresh(env: EngineEnv) {
        if (env.useRoot) return
        val root = if (env.isDefaultContainer) env.droidcRoot else File(env.droidcRoot, "containers/${env.container}")
        val file = File(root, "session.json")
        if (!file.isFile) return
        val original = Json.parseToJsonElement(file.readText()).jsonObject
        val updated = updated(original)
        if (updated == original) return
        val temp = Files.createTempFile(root.toPath(), ".selkie-session-", ".json")
        try {
            Files.write(temp, updated.toString().toByteArray(Charsets.UTF_8))
            Files.move(temp, file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temp)
        }
    }
}
