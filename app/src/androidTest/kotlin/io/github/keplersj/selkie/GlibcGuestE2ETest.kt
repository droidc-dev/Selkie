package io.github.keplersj.selkie

import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import io.github.keplersj.selkie.engine.*
import io.github.keplersj.selkie.proot.GuestFiles
import io.github.keplersj.selkie.proot.Invocation
import io.github.keplersj.selkie.proot.ProotCommandBuilder
import io.github.keplersj.selkie.ui.PinnipedOs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.TimeUnit

/**
 * A guest with glibc 2.43 (Pinniped OS Monk 45, Fedora-based) under the real proot: GNU tar extracts
 * (Selkie #195, openat2 with RESOLVE_BENEATH) and openat2 itself answers as the kernel does.
 * Needs network (ghcr.io). Starts from an empty droidc root, so run it after EngineE2ETest and root
 * mode, which use the CentOS deployment.
 */
class GlibcGuestE2ETest {
    private val tag = "SelkieE2E"
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val env = engineEnvFrom(ctx)
    private val client = DroidcClient(env)
    private val ref = "${PinnipedOs.REGISTRY}/monk:45-droidc"

    private fun log(s: String) { Log.i(tag, s); println(s) }

    private fun inGuest(inv: Invocation, timeoutSec: Long = 300): Pair<Int, String> {
        val pb = ProcessBuilder(inv.argv).redirectErrorStream(true)
        pb.environment().apply { clear(); putAll(inv.env) }
        val p = pb.start()
        val text = StringBuilder()
        val t = Thread { text.append(p.inputStream.bufferedReader().readText()) }.also { it.start() }
        if (!p.waitFor(timeoutSec, TimeUnit.SECONDS)) { p.destroyForcibly(); fail("timeout: ${inv.argv.takeLast(3)}") }
        t.join(5000)
        return p.exitValue() to text.toString()
    }

    @Test fun tarAndOpenat2InGlibc243Guest() = runBlocking {
        env.droidcRoot.deleteRecursively()
        log("glibc guest: switching to $ref")
        var lastPhase = ""
        val out = client.run(DroidcArgs.switch(ref, insecure = true)) { ev ->
            if (ev is DroidcEvent.Progress && ev.phase != lastPhase) { lastPhase = ev.phase; log("phase=${ev.phase}") }
        }
        if (out is DroidcOutcome.Failure) fail("switch $ref failed: ${out.error} ${out.stderrTail}")

        val spec = (client.shellSpec() as DroidcOutcome.Success).shellSpec()
        val b = ProotCommandBuilder(env, spec, GuestFiles.prepare(env, spec),
            overlays = GuestFiles.prepareIdentity(env, spec) + GuestFiles.prepareSelinuxHiding(env))

        val (tarExit, tar) = inGuest(b.command(listOf("/bin/sh", "-c", GuestRepros.TAR)))
        log("glibc guest: tar repro exit=$tarExit\n$tar")
        val glibc = Regex("""glibc=\S*\s*(\d+)\.(\d+)""").find(tar)?.destructured
            ?.let { (major, minor) -> major.toInt() * 1000 + minor.toInt() }
        assertTrue("$ref should have glibc >= 2.43: $tar", glibc != null && glibc >= 2043)
        assertEquals("tar repro output: $tar", 0, tarExit)
        assertTrue("tar repro output: $tar", tar.contains("TAR-REPRO-OK"))

        val (oa2Exit, oa2) = inGuest(b.command(listOf("/bin/sh", "-c", GuestRepros.OPENAT2)))
        log("glibc guest: openat2 exit=$oa2Exit\n$oa2")
        if (!oa2.contains("PYTHON-MISSING")) {
            assertTrue("openat2 output: $oa2", oa2.contains("openat2 ok") && oa2.contains("openat2 exdev ok"))
        }
        log("glibc guest OK")
    }
}
