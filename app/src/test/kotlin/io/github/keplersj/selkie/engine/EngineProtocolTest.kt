package io.github.keplersj.selkie.engine

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EngineProtocolTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun parsesFullVersion() {
        assertEquals(
            EngineVersion("0.4.2", "abc123", 1),
            parseEngineVersion("""{"version":"0.4.2","git_rev":"abc123","host_link_protocol":1}"""),
        )
    }

    @Test
    fun missingProtocolIsUnknown() {
        assertEquals(
            EngineVersion("0.4.2", null, null),
            parseEngineVersion("""{"version":"0.4.2"}"""),
        )
    }

    @Test
    fun nonIntegerProtocolIsUnknown() {
        for (protocol in listOf("\"1\"", "1.5", "true", "null", "{}", "2147483648")) {
            assertEquals(
                EngineVersion("0.4.2", null, null),
                parseEngineVersion("""{"version":"0.4.2","host_link_protocol":$protocol}"""),
            )
        }
    }

    @Test
    fun requiresObjectWithStringVersion() {
        for (json in
            listOf(
                "[]",
                "null",
                "\"version\"",
                "{}",
                """{"version":1}""",
                """{"version":null}""",
                "{",
            )) {
            assertNull(parseEngineVersion(json))
        }
    }

    @Test
    fun checksSupportedRange() {
        assertFalse(isSupported(null))
        assertFalse(isSupported(0))
        assertTrue(isSupported(1))
        assertFalse(isSupported(2))
    }

    @Test
    fun versionInfoRunsJsonVersion() = runBlocking {
        val dir = tmp.root
        val env = EngineEnv(dir, dir, dir, 1, 1)
        env.droidcBin.writeText(
            """
            |#!/bin/sh
            |if [ "${'$'}1" = "--json" ] && [ "${'$'}2" = "version" ]; then
            |  echo '{"event":"result","ok":true,"data":{"version":"0.4.2","git_rev":"abc123","host_link_protocol":1}}'
            |fi
            |"""
                .trimMargin()
        )
        assertTrue(env.droidcBin.setExecutable(true))
        assertEquals(EngineVersion("0.4.2", "abc123", 1), DroidcClient(env).versionInfo())
    }

    @Test
    fun versionInfoRejectsFailedResult() = runBlocking {
        val dir = tmp.root
        val env = EngineEnv(dir, dir, dir, 1, 1)
        env.droidcBin.writeText(
            """#!/bin/sh
            |echo '{"event":"result","ok":false,"error":{"kind":"internal","message":"failed"}}'
            |""".trimMargin()
        )
        assertTrue(env.droidcBin.setExecutable(true))
        assertNull(DroidcClient(env).versionInfo())
    }
}
