package io.github.keplersj.selkie.proot

import io.github.keplersj.selkie.engine.EngineEnv
import io.github.keplersj.selkie.engine.ShellSpec
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.SeekableByteChannel
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.SecureDirectoryStream
import java.nio.file.attribute.PosixFileAttributes
import java.nio.file.StandardOpenOption
import java.nio.channels.Channels
import java.security.MessageDigest

/** The glibc preload file belongs to the guest's filesystem view, never the host's. */
object GuestPreload {
    private const val PRELOAD = "/etc/ld.so.preload"

    /** Guest paths bound with proot's `!`, which creates them in the rootfs when the image lacks them. */
    internal val CREATED_BY_BIND = listOf(PRELOAD, "/etc/hosts", "/etc/hostname")

    /**
     * Removes the empty files without any permission bits that proot leaves for [CREATED_BY_BIND] when it
     * is killed before it can delete them. Nothing can read one, so a later start would fail on it. An
     * image's own empty file keeps its permissions and stays.
     */
    @Synchronized
    fun removeStubs(env: EngineEnv, spec: ShellSpec) {
        val root = File(spec.rootfs).canonicalFile
        val l2s = env.prootL2s.canonicalFile
        for (guest in CREATED_BY_BIND) {
            val path = guestFile(root, l2s, guest)?.file?.toPath() ?: continue
            try {
                val attrs = Files.readAttributes(path, PosixFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                if (attrs.isRegularFile && attrs.size() == 0L && attrs.permissions().isEmpty()) Files.delete(path)
            } catch (_: NoSuchFileException) {
            }
        }
    }

    @Synchronized
    fun prepare(env: EngineEnv, spec: ShellSpec): Map<String, File> {
        val root = File(spec.rootfs).canonicalFile
        val l2s = env.prootL2s.canonicalFile
        if (!runsOnGlibc(root, l2s)) return emptyMap()
        val shims = listOf(
            Triple("DROIDC_IFSHIM", ProotCommandBuilder.IFSHIM_GUEST_PATH, env.ifshimLib),
            Triple("DROIDC_USBSHIM", ProotCommandBuilder.USBSHIM_GUEST_PATH, env.usbshimLib),
        ).mapNotNull { (variable, default, library) ->
            val path = spec.env[variable] ?: default
            when {
                path.isEmpty() -> null
                path == default && library.isFile -> path
                path != default && path.startsWith("/") && guestFile(root, l2s, path)?.file?.isFile == true -> path
                else -> null
            }
        }
        if (shims.isEmpty()) return emptyMap()
        val imageFile = guestFile(root, l2s, PRELOAD) ?: error("Cannot resolve guest $PRELOAD")
        val original = try {
            withGuestFile(imageFile) { Channels.newInputStream(it).bufferedReader().readText() }
        } catch (_: NoSuchFileException) { "" } catch (_: AccessDeniedException) {
            error("Cannot read guest $PRELOAD: permission denied")
        }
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

    private data class GuestPath(val root: File, val file: File, val name: String)

    private fun <T> withGuestFile(path: GuestPath, read: (SeekableByteChannel) -> T): T {
        val parts = path.root.toPath().relativize(path.file.toPath()).toList()
        val opened = mutableListOf<SecureDirectoryStream<java.nio.file.Path>>()
        try {
            val initial = Files.newDirectoryStream(path.root.toPath())
            if (initial !is SecureDirectoryStream<java.nio.file.Path>) {
                initial.close()
                error("Secure directory access is required for guest preload")
            }
            opened.add(initial)
            for (part in parts.dropLast(1)) {
                opened.add(opened.last().newDirectoryStream(part, LinkOption.NOFOLLOW_LINKS))
            }
            val options = setOf(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)
            return opened.last().newByteChannel(parts.last(), options).use(read)
        } finally {
            opened.asReversed().forEach { it.close() }
        }
    }

    /** Resolve guest links and link2symlink's absolute host paths without following other host paths. */
    private fun guestFile(root: File, l2s: File, path: String): GuestPath? {
        val pending = ArrayDeque(path.split('/').filter { it.isNotEmpty() })
        val parts = mutableListOf<String>()
        var base = root
        var name = ""
        var linkName: String? = null
        var links = 0
        while (pending.isNotEmpty()) {
            when (val part = pending.removeFirst()) {
                "." -> continue
                ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
                else -> {
                    val file = File(base, (parts + part).joinToString("/"))
                    if (!part.startsWith(".l2s.")) name = part
                    if (Files.isSymbolicLink(file.toPath())) {
                        if (++links > 40) return null
                        val target = Files.readSymbolicLink(file.toPath()).toString()
                        var relative = target
                        if (target.startsWith('/')) {
                            val absolute = File(target).toPath().normalize()
                            val hostRoot = listOf(root, l2s).firstOrNull {
                                absolute.startsWith(it.toPath()) && absolute.fileName.toString().startsWith(".l2s.")
                            }
                            if (hostRoot != null && linkName == null) linkName = name
                            base = hostRoot ?: root
                            parts.clear()
                            relative = if (hostRoot != null) hostRoot.toPath().relativize(absolute).toString() else target
                        }
                        relative.split('/').filter { it.isNotEmpty() }.asReversed().forEach { pending.addFirst(it) }
                    } else parts.add(part)
                }
            }
        }
        return GuestPath(base, File(base, parts.joinToString("/")), linkName ?: name)
    }

    /** Match droidc's 64-bit little-endian ELF PT_INTERP check, including gcompat's musl alias. */
    private fun runsOnGlibc(root: File, l2s: File): Boolean {
        return try {
            val shell = guestFile(root, l2s, "/bin/sh") ?: return false
            withGuestFile(shell) { elf ->
                val header = ByteArray(64)
                fun readFully(bytes: ByteArray) {
                    val buffer = ByteBuffer.wrap(bytes)
                    while (buffer.hasRemaining()) if (elf.read(buffer) < 0) throw java.io.EOFException()
                }
                readFully(header)
                if (!header.copyOfRange(0, 6).contentEquals(byteArrayOf(0x7f, 0x45, 0x4c, 0x46, 2, 1))) return@withGuestFile false
                val h = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
                val offset = h.getLong(32)
                val size = h.getShort(54).toInt() and 0xffff
                val count = h.getShort(56).toInt() and 0xffff
                if (offset < 0 || size < 56 || offset > elf.size() || count.toLong() * size > elf.size() - offset) return@withGuestFile false
                for (i in 0 until count) {
                    elf.position(offset + i.toLong() * size)
                    val ph = ByteArray(56)
                    readFully(ph)
                    val p = ByteBuffer.wrap(ph).order(ByteOrder.LITTLE_ENDIAN)
                    if (p.getInt(0) != 3) continue
                    val start = p.getLong(8)
                    val len = p.getLong(32)
                    if (start < 0 || len !in 1..4096 || start > elf.size() || len > elf.size() - start) return@withGuestFile false
                    val bytes = ByteArray(len.toInt())
                    elf.position(start)
                    readFully(bytes)
                    val interp = String(bytes.takeWhile { it != 0.toByte() }.toByteArray(), Charsets.UTF_8)
                    if (!interp.startsWith("/")) return@withGuestFile false
                    val loader = guestFile(root, l2s, interp)?.name ?: return@withGuestFile false
                    return@withGuestFile loader.startsWith("ld-linux") || (interp.substringAfterLast('/').startsWith("ld-linux") &&
                        Regex("""ld-\d+(\.\d+)+\.so""").matches(loader))
                }
                false
            }
        } catch (_: Exception) {
            false
        }
    }
}
