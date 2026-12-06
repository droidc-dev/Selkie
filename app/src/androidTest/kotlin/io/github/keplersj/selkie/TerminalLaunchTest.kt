package io.github.keplersj.selkie

import androidx.test.platform.app.InstrumentationRegistry
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import io.github.keplersj.selkie.proot.Invocation
import io.github.keplersj.selkie.proot.guestCommand
import io.github.keplersj.selkie.service.terminalSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

/** The hand-off from an [Invocation] to Termux's real pty, which the argv unit tests stop short of. */
class TerminalLaunchTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun theTerminalRunsTheWholeInvocation() {
        val inv = Invocation(
            guestCommand(listOf("/system/bin/sh", "-c", "echo \"ran:\$0:\$1:\$(umask)\"", "zero", "one")),
            mapOf("PATH" to "/system/bin"),
        )
        // Every callback is void or nullable, and none matters here.
        val client = Proxy.newProxyInstance(
            TerminalSessionClient::class.java.classLoader, arrayOf(TerminalSessionClient::class.java),
        ) { _, _, _ -> null } as TerminalSessionClient
        lateinit var session: TerminalSession
        instrumentation.runOnMainSync {
            session = terminalSession(inv, instrumentation.targetContext.filesDir.path, 100, client)
            session.updateSize(80, 24, 10, 20) // starts the process
        }
        val expected = Regex("ran:zero:one:0?022")
        var running = true
        var text = ""
        val deadline = System.currentTimeMillis() + 30_000
        // Exit and output arrive on different threads, so the exit can be seen before the last output.
        while ((running || !expected.containsMatchIn(text)) && System.currentTimeMillis() < deadline) {
            Thread.sleep(100)
            instrumentation.runOnMainSync {
                running = session.isRunning
                text = session.emulator.screen.transcriptText
            }
        }
        instrumentation.runOnMainSync { session.finishIfRunning() }
        assertTrue("still running: $text", !running)
        assertTrue(text, expected.containsMatchIn(text))
        assertEquals(text, 0, session.exitStatus)
    }
}
