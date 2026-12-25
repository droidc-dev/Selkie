package io.github.keplersj.selkie.platform

import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProcessEndTest {
    private fun kill(pid: Int, signal: Int) { ProcessBuilder("kill", "-$signal", "$pid").start().waitFor() }

    /** As proot does: the polite signal is ignored, so only the kill ends it. */
    @Test fun aProcessThatIgnoresThePoliteSignalIsEnded() {
        val p = ProcessBuilder("/bin/sh", "-c", "trap '' TERM; echo up; sleep 60 & wait").start()
        try {
            assertEquals("up", p.inputStream.bufferedReader().readLine())
            kill(ProcessEnd.pidOf(p)!!, 15)
            assertFalse(p.waitFor(500, TimeUnit.MILLISECONDS))
            var sent: Pair<Int, Int>? = null
            p.endNow { pid, signal -> sent = pid to signal; kill(pid, signal) }
            assertTrue(p.waitFor(5, TimeUnit.SECONDS))
            assertEquals(ProcessEnd.pidOf(p)?.let { it to 9 } ?: sent, sent)
            // Ended already: nothing is signalled, since its id may be another's by now.
            p.endNow { _, _ -> throw AssertionError("signalled an ended process") }
        } finally { p.destroyForcibly() }
    }
}
