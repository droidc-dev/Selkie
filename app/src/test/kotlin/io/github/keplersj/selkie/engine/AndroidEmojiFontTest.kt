package io.github.keplersj.selkie.engine

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AndroidEmojiFontTest {
    @get:Rule val tmp = TemporaryFolder()

    private val old = File("/data/fonts/files/~~old/NotoColorEmoji.ttf")
    private val current = File("/data/fonts/files/~~current/NotoColorEmoji.ttf")

    @Test fun skipsNonUpdateFontsAndRejectedFiles() {
        val files = sequenceOf(
            null,
            File("/system/fonts/NotoColorEmoji.ttf"),
            File("data/fonts/files/~~current/NotoColorEmoji.ttf"),
            File("/data/fonts/files/~~current/Roboto-Regular.ttf"),
            File("/data/fonts/files-extra/~~current/NotoColorEmoji.ttf"),
            File("/data/fonts/files/~~bad:name/NotoColorEmoji.ttf"),
            old,
            current,
        )
        val checked = mutableListOf<File>()
        assertEquals(current, selectUpdatedEmojiFont(files) {
            checked += it
            it.takeUnless { file -> file == old }
        })
        assertEquals(listOf(old, current), checked)
    }

    @Test fun ignoresCanonicalTargetsOutsideTheUpdateDirectory() {
        assertNull(selectUpdatedEmojiFont(sequenceOf(current)) { File("/system/fonts/NotoColorEmoji.ttf") })
    }

    @Test fun shellSpecRefreshesTheChildEnvironment() = runBlocking {
        val dir = tmp.root
        val env = EngineEnv(dir, dir, dir, 1, 1)
        env.droidcBin.writeText(
            """
            |#!/bin/sh
            |printf '{"event":"result","ok":true,"data":{"font":"%s"}}\n' "${'$'}{DROIDC_ANDROID_FONT-unset}"
            |""".trimMargin()
        )
        assertTrue(env.droidcBin.setExecutable(true))
        var selected: File? = old
        val client = DroidcClient(env) { selected }
        fun font(outcome: DroidcOutcome) =
            (outcome as DroidcOutcome.Success).data?.jsonObject?.get("font")?.jsonPrimitive?.content

        assertEquals(old.path, font(client.shellSpec()))
        assertEquals("unset", font(client.status()))
        selected = current
        assertEquals(current.path, font(client.shellSpec()))
        selected = null
        assertEquals("unset", font(client.shellSpec()))
        val rootClient = DroidcClient(env.copy(rootMode = true, su = "/system/bin/su")) { error("root lookup") }
        assertEquals("unset", font(rootClient.shellSpec()))
    }
}
