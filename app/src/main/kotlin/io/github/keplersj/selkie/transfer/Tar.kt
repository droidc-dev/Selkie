package io.github.keplersj.selkie.transfer

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * A small tar writer and reader for container backups: plain files, folders and symbolic links, with
 * pax records for long names. Enough for any tar to list and unpack a backup, and no more.
 */
object Tar {
    const val BLOCK = 512
    enum class Kind { File, Dir, Link }

    data class Entry(val name: String, val kind: Kind, val mode: Int, val size: Long = 0, val mtime: Long = 0, val target: String = "")

    class Writer(private val out: OutputStream) {
        /** Writes [e]'s header, then for a file exactly `e.size` bytes from [data]. */
        fun put(e: Entry, data: InputStream? = null) {
            val name = if (e.kind == Kind.Dir && !e.name.endsWith("/")) e.name + "/" else e.name
            val nameBytes = name.toByteArray()
            val targetBytes = e.target.toByteArray()
            val pax = StringBuilder()
            if (nameBytes.size > 100 || !isAscii(name)) pax.append(record("path", name))
            if (targetBytes.size > 100 || !isAscii(e.target)) pax.append(record("linkpath", e.target))
            if (e.size > MAX_OCTAL_SIZE) pax.append(record("size", e.size.toString()))
            if (pax.isNotEmpty()) {
                val body = pax.toString().toByteArray()
                out.write(header("PaxHeader", 'x', 0x1a4, body.size.toLong(), e.mtime, ""))
                out.write(body); pad(body.size.toLong())
            }
            val type = when (e.kind) { Kind.File -> '0'; Kind.Dir -> '5'; Kind.Link -> '2' }
            out.write(header(short(name), type, e.mode and 0xfff, if (e.kind == Kind.File) minOf(e.size, MAX_OCTAL_SIZE) else 0,
                e.mtime, short(e.target)))
            if (e.kind == Kind.File) {
                var left = e.size
                val buf = ByteArray(64 * 1024)
                while (left > 0) {
                    val n = data?.read(buf, 0, minOf(buf.size.toLong(), left).toInt()) ?: -1
                    // A file that shrank while it was read is padded, so the archive stays well formed.
                    if (n <= 0) { buf.fill(0); val z = minOf(buf.size.toLong(), left).toInt(); out.write(buf, 0, z); left -= z }
                    else { out.write(buf, 0, n); left -= n }
                }
                pad(e.size)
            }
        }

        fun finish() { out.write(ByteArray(BLOCK * 2)); out.flush() }

        private fun pad(size: Long) { val r = (size % BLOCK).toInt(); if (r != 0) out.write(ByteArray(BLOCK - r)) }
        private fun short(s: String): String = if (s.toByteArray().size <= 100 && isAscii(s)) s else s.filter { it.code in 32..126 }.take(100)
    }

    class Reader(private val input: InputStream) {
        private var left = 0L
        private var padding = 0

        /** The next entry, or null at the end. Skips what remains of the previous entry's data. */
        fun next(): Entry? {
            skipData()
            var path: String? = null
            var link: String? = null
            var size: Long? = null
            while (true) {
                val h = ByteArray(BLOCK)
                if (!readFully(h)) return null
                if (h.all { it.toInt() == 0 }) return null
                val type = h[156].toInt().toChar()
                val rawSize = octal(h, 124, 12)
                if (type == 'x') {
                    if (rawSize > MAX_PAX) throw IOException("backup header too large")
                    val body = ByteArray(rawSize.toInt())
                    if (!readFully(body)) throw EOFException()
                    skip(padOf(rawSize).toLong())
                    for ((k, v) in records(String(body))) when (k) { "path" -> path = v; "linkpath" -> link = v; "size" -> size = v.toLongOrNull() }
                    continue
                }
                if (type == 'g') { skip(rawSize + padOf(rawSize)); continue }
                // GNU tar's long names (a root-mode container's own tar writes these): the next entry's.
                if (type == 'L' || type == 'K') {
                    if (rawSize > MAX_PAX) throw IOException("backup header too large")
                    val body = ByteArray(rawSize.toInt())
                    if (!readFully(body)) throw EOFException()
                    skip(padOf(rawSize).toLong())
                    val v = String(body).trimEnd('\u0000')
                    if (type == 'L') path = v else link = v
                    continue
                }
                val prefix = text(h, 345, 155)
                val name = path ?: (if (prefix.isEmpty()) text(h, 0, 100) else prefix + "/" + text(h, 0, 100))
                val kind = when (type) {
                    '0', '\u0000', '7' -> if (name.endsWith("/")) Kind.Dir else Kind.File
                    '5' -> Kind.Dir
                    '2' -> Kind.Link
                    // Devices, pipes and hard links have no place in a home folder backup.
                    else -> { skip((size ?: rawSize) + padOf(size ?: rawSize)); path = null; link = null; size = null; continue }
                }
                val n = if (kind == Kind.File) size ?: rawSize else 0
                left = n; padding = padOf(n)
                return Entry(name.trimEnd('/'), kind, octal(h, 100, 8).toInt() and 0xfff, n, octal(h, 136, 12), link ?: text(h, 157, 100))
            }
        }

        /** The current file entry's data: reads at most what is left of it. */
        fun read(buf: ByteArray): Int {
            if (left <= 0) return -1
            val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (n < 0) throw EOFException()
            left -= n
            return n
        }

        private fun skipData() { skip(left + padding); left = 0; padding = 0 }
        private fun skip(n: Long) {
            var todo = n
            val buf = ByteArray(8192)
            while (todo > 0) {
                val r = input.read(buf, 0, minOf(buf.size.toLong(), todo).toInt())
                if (r < 0) throw EOFException()
                todo -= r
            }
        }
        private fun readFully(b: ByteArray): Boolean {
            var off = 0
            while (off < b.size) {
                val r = input.read(b, off, b.size - off)
                if (r < 0) { if (off == 0) return false else throw EOFException() }
                off += r
            }
            return true
        }
    }

    private const val MAX_OCTAL_SIZE = 0x1FFFFFFFFL // 8 GiB - 1: what eleven octal digits hold
    private const val MAX_PAX = 1L shl 20

    private fun isAscii(s: String) = s.all { it.code in 1..126 }
    private fun padOf(size: Long): Int = ((BLOCK - (size % BLOCK)) % BLOCK).toInt()

    /** A pax record: `<length> key=value\n`, where the length counts itself. */
    internal fun record(key: String, value: String): String {
        val body = " $key=$value\n"
        val bytes = body.toByteArray().size
        var len = bytes + 1
        while (len.toString().length + bytes != len) len = len.toString().length + bytes
        return "$len$body"
    }

    internal fun records(s: String): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        val bytes = s.toByteArray()
        var i = 0
        while (i < bytes.size) {
            var sp = i
            while (sp < bytes.size && bytes[sp] != ' '.code.toByte()) sp++
            val len = String(bytes, i, sp - i).toIntOrNull() ?: break
            if (len <= 0 || i + len > bytes.size) break
            val rec = String(bytes, sp + 1, i + len - sp - 2)
            val eq = rec.indexOf('=')
            if (eq > 0) out += rec.substring(0, eq) to rec.substring(eq + 1)
            i += len
        }
        return out
    }

    private fun header(name: String, type: Char, mode: Int, size: Long, mtime: Long, link: String): ByteArray {
        val h = ByteArray(BLOCK)
        put(h, 0, 100, name)
        octal(h, 100, 8, mode.toLong()); octal(h, 108, 8, 0); octal(h, 116, 8, 0)
        octal(h, 124, 12, size); octal(h, 136, 12, maxOf(0, mtime))
        h[156] = type.code.toByte()
        put(h, 157, 100, link)
        put(h, 257, 6, "ustar"); h[263] = '0'.code.toByte(); h[264] = '0'.code.toByte()
        for (i in 148 until 156) h[i] = ' '.code.toByte()
        val sum = h.sumOf { it.toInt() and 0xff }
        val s = sum.toString(8).padStart(6, '0')
        for (i in 0 until 6) h[148 + i] = s[i].code.toByte()
        h[154] = 0; h[155] = ' '.code.toByte()
        return h
    }

    private fun put(h: ByteArray, off: Int, len: Int, s: String) {
        val b = s.toByteArray()
        System.arraycopy(b, 0, h, off, minOf(len, b.size))
    }

    private fun octal(h: ByteArray, off: Int, len: Int, v: Long) {
        val s = v.toString(8).padStart(len - 1, '0').takeLast(len - 1)
        for (i in s.indices) h[off + i] = s[i].code.toByte()
        h[off + len - 1] = 0
    }

    private fun octal(h: ByteArray, off: Int, len: Int): Long {
        var v = 0L
        for (i in off until off + len) {
            val c = h[i].toInt()
            if (c in '0'.code..'7'.code) v = v * 8 + (c - '0'.code) else if (c == 0 || (c == ' '.code && v != 0L)) { if (v != 0L || c == 0) break }
        }
        return v
    }

    private fun text(h: ByteArray, off: Int, len: Int): String {
        var end = off
        while (end < off + len && h[end].toInt() != 0) end++
        return String(h, off, end - off)
    }
}
