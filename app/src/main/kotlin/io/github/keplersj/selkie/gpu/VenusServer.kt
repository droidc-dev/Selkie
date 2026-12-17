package io.github.keplersj.selkie.gpu

import android.util.Log
import io.github.keplersj.selkie.engine.EngineEnv
import java.io.File

/**
 * Runs virglrenderer's vtest server, which carries the guest's Vulkan calls to the device's GPU driver:
 * the guest's Mesa has a driver (Venus) that sends Vulkan over a socket, and this is the other end. One
 * per process, for every container; a build without the render server (third_party/virglrenderer) runs
 * nothing.
 *
 * Experimental. The guest uses it only where a session asks: the socket is the guest's
 * `SELKIE_VENUS_SOCKET`, and a program renders on the GPU when started with `VN_DEBUG=vtest`,
 * `VTEST_SOCKET_NAME=$SELKIE_VENUS_SOCKET` and Mesa's virtio driver as its Vulkan driver. See "GPU" in
 * docs/architecture.md for why it is not everyone's Vulkan.
 */
class VenusServer(private val env: EngineEnv) {
    @Volatile private var stopped = false
    @Volatile private var process: Process? = null
    private var thread: Thread? = null

    fun start() {
        if (!env.hasVenus || thread != null) return
        thread = Thread({ supervise() }, "venus-server").apply { isDaemon = true; start() }
    }

    fun stop() {
        stopped = true
        process?.destroy()
        thread?.interrupt()
        env.venusSocket.delete()
    }

    /** Keeps one server running: a GPU driver that takes the server down must not take the GPU away for good. */
    private fun supervise() {
        var quickExits = 0
        while (!stopped) {
            val started = System.nanoTime()
            val code = try {
                prepare(env)
                ProcessBuilder(command(env)).apply {
                    environment().clear()
                    environment().putAll(environment(env))
                    redirectErrorStream(true)
                    redirectOutput(ProcessBuilder.Redirect.appendTo(env.venusLog))
                }.start().also { process = it }.waitFor()
            } catch (_: InterruptedException) {
                break
            } catch (e: Exception) {
                Log.w(TAG, "could not start the GPU render server", e)
                -1
            }
            if (stopped) break
            Log.w(TAG, "GPU render server exited ($code)")
            quickExits = if (System.nanoTime() - started < QUICK_EXIT_NS) quickExits + 1 else 0
            // A server that cannot stay up on this device is left down, not restarted for ever.
            if (quickExits >= MAX_QUICK_EXITS) break
            try { Thread.sleep(RESTART_DELAY_MS) } catch (_: InterruptedException) { break }
        }
        process?.destroy()
    }

    companion object {
        private const val TAG = "VenusServer"
        private const val QUICK_EXIT_NS = 10_000_000_000L
        private const val MAX_QUICK_EXITS = 3
        private const val RESTART_DELAY_MS = 1_000L
        /** The log starts again past this, so a session that logs every frame cannot fill the storage. */
        const val MAX_LOG_BYTES = 1L shl 20

        /** What has to be there before the server starts: its directory, no socket of a server that died. */
        fun prepare(env: EngineEnv) {
            env.gpuDir.mkdirs()
            env.gpuDir.setReadable(false, false); env.gpuDir.setWritable(false, false); env.gpuDir.setExecutable(false, false)
            env.gpuDir.setReadable(true, true); env.gpuDir.setWritable(true, true); env.gpuDir.setExecutable(true, true)
            env.venusSocket.delete()
            if (env.venusLog.length() > MAX_LOG_BYTES) env.venusLog.delete()
            // Says where this server's lines begin: the log is kept across starts.
            env.venusLog.appendText("--- render server started ---\n")
        }

        /**
         * Vulkan only (no OpenGL renderer: the guest's GL goes through Zink or software). `--no-fork` with
         * `--multi-clients` serves every guest program from this one process; each still gets its own render
         * process, so one program's GPU crash is its own. The clients "must trust each other", and they do:
         * they are all the one guest user.
         */
        fun command(env: EngineEnv): List<String> = listOf(
            env.venusTestServer.path, "--venus", "--no-virgl", "--no-fork", "--multi-clients",
            "--socket-path", env.venusSocket.path,
        )

        fun environment(env: EngineEnv): Map<String, String> = mapOf(
            // Its build-time path is a Linux install prefix; this is where Android unpacked it.
            "RENDER_SERVER_EXEC_PATH" to env.venusRenderServer.path,
            // An experiment's knob, read by patch 0003: a number in this file replaces the AHardwareBuffer usage
            // flags that memory the guest maps is allocated with. The guest can write it (/run/selkie-gpu/ahb-usage).
            "SELKIE_AHB_USAGE_FILE" to File(env.gpuDir, "ahb-usage").path,
            // The other knob, patch 0004: a "1" in this file has the renderer sync CPU caches with the GPU around
            // each submit and wait (/run/selkie-gpu/cache-sync in the guest).
            "SELKIE_VENUS_SYNC_FILE" to File(env.gpuDir, "cache-sync").path,
            "PATH" to "/system/bin",
            "TMPDIR" to env.cacheDir.path,
            "HOME" to env.filesDir.path,
        )
    }
}
