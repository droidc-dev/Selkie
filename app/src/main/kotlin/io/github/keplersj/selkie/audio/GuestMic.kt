package io.github.keplersj.selkie.audio

import dev.droidc.portal.RestartPolicy
import dev.droidc.portal.endNow
import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import io.github.keplersj.selkie.proot.Invocation
import java.io.File

/**
 * Android's microphone for the guest: records with [AudioRecord] and writes raw S16LE mono to
 * `droidc audio-in` in the container, which is the guest's default PipeWire source while it runs.
 * Started with the desktop only when the person allowed the microphone and Android granted it, and
 * stopped with the desktop or when either answer is taken back. Stopping closes the command's
 * input, which removes the source: the guest then has no microphone at all.
 *
 * Android gives a service that is not a microphone service silence once the app leaves the screen, so
 * this hears nothing in the background. If `audio-in` keeps dying right away (an image or droidc
 * without it), it gives up and the desktop carries on without a microphone.
 */
class GuestMic(private val inv: Invocation, private val log: File) {
    @Volatile private var stopped = false
    /** Bytes read from the microphone and written to `audio-in`, for diagnostics. */
    @Volatile var sent = 0L
        private set
    @Volatile private var process: Process? = null
    private var thread: Thread? = null

    fun start() {
        thread = Thread({ loop() }, "selkie-guest-mic").apply { isDaemon = true; start() }
    }

    fun stop() {
        stopped = true
        process?.let { p ->
            runCatching { p.outputStream.close() }
            Thread { if (!p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) p.endNow() }.start()
        }
        thread?.interrupt()
        thread = null
    }

    private fun loop() {
        val policy = RestartPolicy()
        while (!stopped) {
            val began = SystemClock.elapsedRealtime()
            val code = runOnce()
            if (stopped) break
            val ran = SystemClock.elapsedRealtime() - began
            android.util.Log.i(TAG, "audio-in exited with $code after ${ran}ms")
            val wait = policy.next(ran) ?: run {
                android.util.Log.w(TAG, "audio-in keeps failing; the desktop has no microphone (see ${log.name})")
                return
            }
            try { Thread.sleep(wait) } catch (_: InterruptedException) { break }
        }
    }

    private fun runOnce(): Int {
        // The recorder first: with no microphone to read there is nothing to start in the guest.
        val record = try { newRecord() } catch (e: Exception) {
            android.util.Log.w(TAG, "no microphone", e); return -1
        }
        try {
            val p = try {
                ProcessBuilder(inv.argv).redirectError(ProcessBuilder.Redirect.appendTo(log))
                    .redirectOutput(ProcessBuilder.Redirect.appendTo(log))
                    .apply { environment().apply { clear(); putAll(inv.env) } }
                    .start()
            } catch (e: Exception) {
                android.util.Log.w(TAG, "audio-in failed to start", e); return -1
            }
            process = p
            if (stopped) { runCatching { p.outputStream.close() }; return p.waitFor() }
            try {
                record.startRecording()
                val buf = ByteArray(BUFFER_BYTES)
                val out = p.outputStream
                while (!stopped) {
                    val n = record.read(buf, 0, buf.size)
                    if (n < 0) error("AudioRecord.read returned $n")
                    val whole = wholeFrames(n, FRAME_BYTES)
                    if (whole == 0) continue
                    out.write(buf, 0, whole)
                    out.flush()
                    sent += whole
                }
            } catch (e: Exception) {
                if (!stopped) android.util.Log.w(TAG, "microphone stream ended", e)
            }
            runCatching { p.outputStream.close() }
            return try { p.waitFor() } catch (_: InterruptedException) { -1 }
        } finally {
            runCatching { record.stop() }
            record.release()
        }
    }

    @SuppressLint("MissingPermission") // Started only after RECORD_AUDIO was granted; a revoke fails here and is logged.
    private fun newRecord(): AudioRecord {
        val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val record = AudioRecord.Builder()
            .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(maxOf(min, BUFFER_BYTES * 2))
            .build()
        if (record.state != AudioRecord.STATE_INITIALIZED) { record.release(); error("AudioRecord did not initialize") }
        return record
    }

    companion object {
        private const val TAG = "SelkieMic"
        /** What `droidc audio-in` reads by default: 48 kHz, mono, 16-bit little-endian. */
        const val RATE = 48_000
        const val CHANNELS = 1
        const val FRAME_BYTES = CHANNELS * 2
        /** About 20 ms a write: speech keeps up with the screen. */
        const val BUFFER_BYTES = RATE * FRAME_BYTES * 20 / 1000

        /** The bytes of [n] that are whole frames: a sample is never split between two writes. */
        fun wholeFrames(n: Int, frameBytes: Int): Int = if (n <= 0) 0 else n - n % frameBytes
    }
}
