package io.github.keplersj.selkie.screen

import java.nio.ByteBuffer

/**
 * Sharing the Android screen with a Linux app (canvas: Perm-Quiet, "Screen capture"). droidc's
 * ScreenCast portal sends `screen-share {on}`; Android asks the person each time, and on a yes the
 * screen goes to `droidc camera-in --screen` as raw I420 frames, which Linux sees as the portal's
 * video stream. The pure parts are here.
 */
object ScreenShare {
    /** The longer side of what is sent: enough to read text, small enough to convert on the phone. */
    const val MAX_SIDE = 1280
    const val FPS = 10

    /** Whether a `screen-share` line turns sharing on; null when it says neither. */
    fun parse(body: kotlinx.serialization.json.JsonObject): Boolean? =
        (body["on"] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { !it.isString }?.content?.toBooleanStrictOrNull()

    /**
     * The size to capture a [width] x [height] screen at: the same shape, the longer side at most
     * [max], both sides even (as I420 needs) and at least 16.
     */
    fun size(width: Int, height: Int, max: Int = MAX_SIDE): Pair<Int, Int> {
        if (width <= 0 || height <= 0) return 16 to 16
        val longer = maxOf(width, height)
        val scale = if (longer > max) max.toDouble() / longer else 1.0
        fun even(v: Int) = maxOf(16, (v * scale).toInt() and 1.inv())
        return even(width) to even(height)
    }

    fun i420Bytes(width: Int, height: Int): Int = width * height * 3 / 2

    /**
     * Converts RGBA_8888 rows ([rowStride] bytes apart) to I420 in [out]: BT.601, video range, chroma
     * from the top-left pixel of each 2x2 block. [width] and [height] must be even. False when a
     * buffer is too short.
     */
    fun toI420(rgba: ByteBuffer, rowStride: Int, width: Int, height: Int, out: ByteArray): Boolean {
        if (width <= 0 || height <= 0 || (width or height) and 1 != 0) return false
        if (rowStride < width * 4 || out.size < i420Bytes(width, height)) return false
        if (rgba.limit() < (height - 1) * rowStride + width * 4) return false
        var u = width * height
        var v = u + u / 4
        var yAt = 0
        for (row in 0 until height) {
            var p = row * rowStride
            val chroma = row and 1 == 0
            for (col in 0 until width) {
                val r = rgba.get(p).toInt() and 0xff
                val g = rgba.get(p + 1).toInt() and 0xff
                val b = rgba.get(p + 2).toInt() and 0xff
                out[yAt++] = (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).toByte()
                if (chroma && col and 1 == 0) {
                    out[u++] = (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).toByte()
                    out[v++] = (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).toByte()
                }
                p += 4
            }
        }
        return true
    }
}
