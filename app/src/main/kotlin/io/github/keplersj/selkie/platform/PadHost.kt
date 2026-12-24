package io.github.keplersj.selkie.platform

import android.net.LocalServerSocket
import android.net.LocalSocket
import android.os.Process
import android.util.Log
import java.io.File
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Game controllers for a container without root (see [Gamepads]): keeps a placeholder per
 * controller in [dir], the container's `/dev/input`, and serves the programs that open one.
 *
 * A placeholder carries a token made here, and a program must send it back first, so only what can
 * read this container's `/dev/input` is given the controller's input.
 */
class PadHost(private val socketName: String, private val dir: File, private val onReply: (Gamepads.Reply) -> Unit) {
    private class Pad(val node: File, val token: ByteArray) { val programs = CopyOnWriteArrayList<LocalSocket>() }

    private val pads = ConcurrentHashMap<Int, Pad>()
    @Volatile private var server: LocalServerSocket? = null

    fun start(): Boolean {
        val s = try { LocalServerSocket(socketName) } catch (e: Exception) {
            Log.w(TAG, "can't listen on $socketName: ${e.message}"); return false
        }
        server = s
        dir.mkdirs()
        sweep()
        kotlin.concurrent.thread(isDaemon = true, name = "pad-host") {
            while (server === s) {
                val c = try { s.accept() } catch (_: Exception) { break }
                kotlin.concurrent.thread(isDaemon = true, name = "pad-program") { serve(c) }
            }
        }
        return true
    }

    private fun sweep() {
        dir.listFiles { f -> f.isFile && f.name.matches(NODE) }?.forEach { it.delete() }
    }

    private fun read(c: LocalSocket): Gamepads.Record? {
        val buf = ByteArray(Gamepads.EVENT)
        var n = 0
        while (n < buf.size) {
            val r = c.inputStream.read(buf, n, buf.size - n)
            if (r <= 0) return null
            n += r
        }
        return Gamepads.record(buf)
    }

    private fun serve(c: LocalSocket) {
        var mine: Pair<Int, Pad>? = null
        try {
            if (c.peerCredentials.uid != Process.myUid()) return
            val hello = read(c) ?: return
            val pad = pads[hello.value]?.takeIf { hello.type == Gamepads.HELLO && java.security.MessageDigest.isEqual(it.token, hello.head) } ?: return
            mine = hello.value to pad
            pad.programs += c
            val effects = Gamepads.Effects(hello.value)
            while (true) effects.take(read(c) ?: break)?.let(onReply)
        } catch (_: Exception) {
        } finally {
            mine?.let { (id, pad) -> pad.programs -= c; onReply(Gamepads.Reply.Stop(id)) }
            runCatching { c.close() }
        }
    }

    /** Takes [Gamepads.Lines]' lines: a controller added or removed, or what one did. */
    fun write(lines: List<String>) {
        val now = System.nanoTime() / 1000
        for (line in lines) {
            val w = line.split(' ', limit = 5)
            val id = w.getOrNull(1)?.toIntOrNull() ?: continue
            when (w[0]) {
                "add" -> {
                    if (pads.size >= MAX || pads.containsKey(id)) continue
                    val node = (0 until MAX).map { File(dir, "event$it") }.firstOrNull { f -> pads.values.none { it.node == f } } ?: continue
                    val token = ByteArray(16).also { SecureRandom().nextBytes(it) }
                    val text = Gamepads.placeholder(id, w[2].toInt(16), w[3].toInt(16), token, w.getOrElse(4) { "Game controller" })
                    if (runCatching { node.writeText(text) }.isSuccess) pads[id] = Pad(node, token)
                }
                "remove" -> pads.remove(id)?.let(::drop)
                else -> {
                    val bytes = Gamepads.event(line, now)?.second ?: continue
                    val pad = pads[id] ?: continue
                    for (p in pad.programs) {
                        if (runCatching { p.outputStream.write(bytes) }.isFailure) { pad.programs -= p; runCatching { p.close() } }
                    }
                }
            }
        }
    }

    private fun drop(pad: Pad) {
        pad.node.delete()
        for (p in pad.programs) runCatching { p.close() }
    }

    fun close() {
        val s = server
        server = null
        runCatching { s?.close() }
        pads.values.forEach(::drop)
        pads.clear()
    }

    private companion object {
        const val TAG = "PadHost"
        const val MAX = 8
        val NODE = Regex("event[0-9]+")
    }
}
