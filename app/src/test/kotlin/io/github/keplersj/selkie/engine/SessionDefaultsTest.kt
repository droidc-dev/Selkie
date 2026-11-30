package io.github.keplersj.selkie.engine

import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SessionDefaultsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val env get() = EngineEnv(tmp.root, tmp.root, tmp.root, 1, 1)
    private val defaults = Json.parseToJsonElement(PipeWireServices.JSON).jsonArray

    // Captured from the override written before #96, not assembled from today's service scripts.
    private val oldServices = Json.parseToJsonElement(
        """[["sh","-c","for f in /etc/pipewire/pipewire.conf /usr/share/pipewire/pipewire.conf; do [ -r \"${'$'}f\" ] || continue; c=\"${'$'}{XDG_RUNTIME_DIR:-/tmp}/pipewire-selkie.conf\"; sed 's/^\\([[:space:]]*\\)#access\\.socket = .*/\\1access.socket = { pipewire-0 = \"unrestricted\", pipewire-0-manager = \"unrestricted\" }/' \"${'$'}f\" > \"${'$'}c\" && grep -q '^[[:space:]]*access.socket' \"${'$'}c\" && exec pipewire -c \"${'$'}c\"; done; exec pipewire"],["wireplumber"]]"""
    ).jsonArray

    private fun override(services: JsonArray) = Json.parseToJsonElement(
        """{"name":"My desktop","renderer":"screencast","exec":["gnome-shell","--headless","--virtual-monitor","{width}x{height}"],"form_factors":["tablet"],"id":"override","future_field":{"keep":true},"services":$services}"""
    ).jsonObject

    private fun file(env: EngineEnv = this.env): File =
        File(if (env.isDefaultContainer) env.droidcRoot else File(env.droidcRoot, "containers/${env.container}"), "session.json")

    private fun save(value: JsonObject, env: EngineEnv = this.env) = file(env).apply {
        parentFile!!.mkdirs()
        writeText(value.toString())
    }

    @Test fun oldOverrideMigratesOnlyServicesAndIsIdempotent() {
        val original = override(oldServices)
        val file = save(original)
        Files.newInputStream(file.toPath()).use { oldReader ->
            SessionDefaults.refresh(env)
            assertEquals(original.toString(), oldReader.bufferedReader().readText())
        }
        val migrated = Json.parseToJsonElement(file.readText()).jsonObject
        assertEquals(defaults, migrated["services"])
        assertEquals(defaults, migrated["_selkie_services"])
        assertEquals(original - "services", migrated - "services" - "_selkie_services")
        val text = file.readText()
        val modified = file.lastModified()
        SessionDefaults.refresh(env)
        assertEquals(text, file.readText())
        assertEquals(modified, file.lastModified())
        assertEquals(listOf("session.json"), file.parentFile!!.list()!!.toList())
        assertEquals(setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
            Files.getPosixFilePermissions(file.toPath()))
    }

    @Test fun userEditedAndEmptyServicesAreKeptByteForByte() {
        for (services in listOf(
            Json.parseToJsonElement("""[["wireplumber","--config","custom.conf"],["pipewire"]]""").jsonArray,
            JsonArray(emptyList()),
            JsonArray(oldServices + listOf(Json.parseToJsonElement("""["my-helper"]""").jsonArray)),
        )) {
            val file = save(override(services))
            val text = file.readText()
            SessionDefaults.refresh(env)
            assertEquals(text, file.readText())
        }
    }

    @Test fun snapshotFollowsFutureDefaultsButNotAUserEdit() {
        val marked = SessionDefaults.updated(override(defaults))
        assertEquals(defaults, marked["_selkie_services"])
        val future = Json.parseToJsonElement("""[["new-audio-helper"]]""").jsonArray
        val upgraded = SessionDefaults.updated(marked, future)
        assertEquals(future, upgraded["services"])
        assertEquals(future, upgraded["_selkie_services"])
        assertEquals(marked - "services" - "_selkie_services", upgraded - "services" - "_selkie_services")
        val edited = JsonObject(marked + ("services" to JsonArray(emptyList())))
        assertEquals(edited, SessionDefaults.updated(edited, future))
    }

    @Test fun freshInstallDoesNotCreateAnOverrideAndNewDefaultsAreMarked() {
        SessionDefaults.refresh(env)
        assertFalse(env.droidcRoot.exists())
        val file = save(override(defaults))
        SessionDefaults.refresh(env)
        assertEquals(defaults, Json.parseToJsonElement(file.readText()).jsonObject["_selkie_services"])
        file.delete()
        SessionDefaults.refresh(env)
        assertFalse(file.exists())
    }

    @Test fun namedContainerDoesNotChangeAnotherContainersOverride() {
        val other = env.forContainer("other")
        val defaultFile = save(override(oldServices))
        val otherFile = save(override(oldServices), other)
        val before = defaultFile.readText()
        SessionDefaults.refresh(other)
        assertEquals(before, defaultFile.readText())
        assertEquals(defaults, Json.parseToJsonElement(otherFile.readText()).jsonObject["services"])
        assertTrue(otherFile.isFile)
    }

    @Test fun missingServicesAndUnrecognizedMarkerAreKept() {
        val missing = JsonObject(override(oldServices) - "services")
        assertEquals(missing, SessionDefaults.updated(missing))
        val unknown = JsonObject(override(oldServices) +
            ("_selkie_services" to Json.parseToJsonElement("""{"version":2}""")))
        assertEquals(unknown, SessionDefaults.updated(unknown))
    }

    @Test fun rootModeLeavesGeneratedServicesUntouched() {
        val rootEnv = env.copy(rootMode = true, su = "/system/bin/su")
        val file = save(override(oldServices), rootEnv)
        val before = file.readText()
        SessionDefaults.refresh(rootEnv)
        assertEquals(before, file.readText())
        assertEquals(listOf("session.json"), file.parentFile!!.list()!!.toList())
        SessionDefaults.refresh(rootEnv.copy(rootMode = false))
        assertEquals(defaults, Json.parseToJsonElement(file.readText()).jsonObject["services"])
    }
}
