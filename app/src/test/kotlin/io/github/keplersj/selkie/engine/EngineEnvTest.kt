package io.github.keplersj.selkie.engine

import io.github.keplersj.selkie.TestEnv
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineEnvTest {
    @Test
    fun bundledEngineRunsDirectlyFromNativeLibraries() {
        val env = TestEnv.env()

        assertFalse(env.isDownloadedEngine)
        assertPaths(env, "/lib")
        assertEquals(listOf("/lib/libdroidc.so"), env.droidcCommand)
        assertTrue(env.droidcLaunchEnv.isEmpty())
        assertEquals(
            listOf("/lib/libdroidc.so", "--root", "/files/droidc", "--json"),
            DroidcArgs.global(env, json = true),
        )
    }

    @Test
    fun downloadedEngineRunsThroughLinker64() {
        val dir = "/files/engines/test-digest"
        val env = TestEnv.env().copy(engineDir = File(dir))
        val binary = "$dir/libdroidc.so"
        val linker = "/system/bin/linker64"

        assertTrue(env.isDownloadedEngine)
        assertPaths(env, dir)
        assertEquals(listOf(linker, binary), env.droidcCommand)
        assertEquals(
            mapOf("DROIDC_SELF" to binary, "DROIDC_LAUNCHER" to linker),
            env.droidcLaunchEnv,
        )
        assertEquals(
            listOf(linker, binary, "--root", "/files/droidc", "--json"),
            DroidcArgs.global(env, json = true),
        )
    }

    private fun assertPaths(env: EngineEnv, dir: String) {
        assertEquals("$dir/libdroidc.so", env.droidcBin.path)
        assertEquals("$dir/libdroidc-guest.so", env.droidcGuestBin.path)
        assertEquals("$dir/libcgshim.so", env.cgshimLib.path)
        assertEquals("$dir/libifshim.so", env.ifshimLib.path)
        assertEquals("$dir/libusbshim.so", env.usbshimLib.path)
        assertEquals("/lib/libproot.so", env.prootBin.path)
        assertEquals("/lib/libproot-loader.so", env.prootLoader.path)
    }
}
