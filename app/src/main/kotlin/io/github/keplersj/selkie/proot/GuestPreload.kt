package io.github.keplersj.selkie.proot

import io.github.keplersj.selkie.engine.EngineEnv
import io.github.keplersj.selkie.engine.ShellSpec
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.SecureDirectoryStream
import java.nio.file.StandardOpenOption
import java.nio.channels.Channels
import java.security.MessageDigest

/** The glibc preload file belongs to the guest's filesystem view, never the host's. */
object GuestPreload {
    private const val PRELOAD = "/etc/ld.so.preload"

    @Synchronized
    fun prepare(env: EngineEnv, spec: ShellSpec): Map<String, File> {
        val root = File(spec.rootfs)
        if (!runsOnGlibc(root)) return emptyMap()
        val shims = listOf(
            Triple("DROIDC_IFSHIM", ProotCommandBuilder.IFSHIM_GUEST_PATH, env.ifshimLib),
            Triple("DROIDC_USBSHIM", ProotCommandBuilder.USBSHIM_GUEST_PATH, env.usbshimLib),
        ).mapNotNull { (variable, default, library) ->
            val path = spec.env[variable] ?: default
            when {
                path.isEmpty() -> null
                path == default && library.isFile -> path
                path != default && path.startsWith("/") && guestFile(root, path)?.isFile == true -> path
                else -> null
            }
        }
        if (shims.isEmpty()) return emptyMap()
        val imageFile = guestFile(root, PRELOAD) ?: error("Cannot resolve guest $PRELOAD")
        val original = try { readImageFile(root, imageFile) } catch (_: NoSuchFileException) { "" }
        val entries = original.lineSequence().flatMap { it.substringBefore('#').split(Regex("[\\s:]+")).asSequence() }.toSet()
        val additions = shims.filterNot { it in entries }
        val content = original + (if (additions.isNotEmpty() && original.isNotEmpty() && !original.endsWith('\n')) "\n" else "") +
            additions.joinToString("", transform = { "$it\n" })
        env.guestGenerated.mkdirs()
        val digest = MessageDigest.getInstance("SHA-256").digest(content.toByteArray()).joinToString("") { "%02x".format(it) }
        val target = File(env.guestGenerated, "ld.so.preload-$digest")
        if (target.exists()) return mapOf(PRELOAD to target)
        val tmp = File.createTempFile("ld.so.preload-", ".tmp", env.guestGenerated)
        try {
            tmp.writeText(content)
            Files.setPosixFilePermissions(tmp.toPath(), java.nio.file.attribute.PosixFilePermissions.fromString("rw-r--r--"))
            Files.move(tmp.toPath(), target.toPath())
        } finally {
            tmp.delete()
        }
        return mapOf(PRELOAD to target)
    }

    private fun readImageFile(root: File, file: File): String {
        val parts = root.toPath().toAbsolutePath().normalize()
            .relativize(file.toPath().toAbsolutePath().normalize()).toList()
        val opened = mutableListOf<SecureDirectoryStream<java.nio.file.Path>>()
        try {
            val initial = Files.newDirectoryStream(root.toPath())
            if (initial !is SecureDirectoryStream<java.nio.file.Path>) {
                initial.close()
                error("Secure directory access is required for guest preload")
            }
            opened.add(initial)
            for (part in parts.dropLast(1)) {
                opened.add(opened.last().newDirectoryStream(part, LinkOption.NOFOLLOW_LINKS))
            }
            val options = setOf(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)
            return opened.last().newByteChannel(parts.last(), options).use { channel ->
                Channels.newInputStream(channel).bufferedReader().readText()
            }
        } finally {
            opened.asReversed().forEach { it.close() }
        }
    }

    /** Resolve guest absolute symlinks inside the image, never against the Android host root. */
    private fun guestFile(root: File, path: String): File? {
        val pending = ArrayDeque(path.split('/').filter { it.isNotEmpty() })
        val parts = mutableListOf<String>()
        var links = 0
        while (pending.isNotEmpty()) {
            when (val part = pending.removeFirst()) {
                "." -> continue
                ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
                else -> {
                    val file = File(root, (parts + part).joinToString("/"))
                    if (Files.isSymbolicLink(file.toPath())) {
                        if (++links > 40) return null
                        val target = Files.readSymbolicLink(file.toPath()).toString()
                        if (target.startsWith('/')) parts.clear()
                        target.split('/').filter { it.isNotEmpty() }.asReversed().forEach { pending.addFirst(it) }
                    } else parts.add(part)
                }
            }
        }
        return File(root, parts.joinToString("/"))
    }

    /** Match droidc's 64-bit little-endian ELF PT_INTERP check, including gcompat's musl alias. */
    private fun runsOnGlibc(root: File): Boolean {
        return try {
            val shell = guestFile(root, "/bin/sh") ?: return false
            RandomAccessFile(shell, "r").use { elf ->
                val header = ByteArray(64)
                elf.readFully(header)
                if (!header.copyOfRange(0, 6).contentEquals(byteArrayOf(0x7f, 0x45, 0x4c, 0x46, 2, 1))) return false
                val h = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
                val offset = h.getLong(32)
                val size = h.getShort(54).toInt() and 0xffff
                val count = h.getShort(56).toInt() and 0xffff
                if (offset < 0 || size < 56 || offset > elf.length() || count.toLong() * size > elf.length() - offset) return false
                for (i in 0 until count) {
                    elf.seek(offset + i.toLong() * size)
                    val ph = ByteArray(56)
                    elf.readFully(ph)
                    val p = ByteBuffer.wrap(ph).order(ByteOrder.LITTLE_ENDIAN)
                    if (p.getInt(0) != 3) continue
                    val start = p.getLong(8)
                    val len = p.getLong(32)
                    if (start < 0 || len !in 1..4096 || start > elf.length() || len > elf.length() - start) return false
                    val bytes = ByteArray(len.toInt())
                    elf.seek(start)
                    elf.readFully(bytes)
                    val interp = String(bytes.takeWhile { it != 0.toByte() }.toByteArray(), Charsets.UTF_8)
                    if (!interp.startsWith("/")) return false
                    val loader = guestFile(root, interp)?.name ?: return false
                    return loader.startsWith("ld-linux") || (interp.substringAfterLast('/').startsWith("ld-linux") &&
                        Regex("""ld-\d+(\.\d+)+\.so""").matches(loader))
                }
                false
            }
        } catch (_: Exception) {
            false
        }
    }
}
