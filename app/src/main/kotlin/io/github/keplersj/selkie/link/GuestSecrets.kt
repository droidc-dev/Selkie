package io.github.keplersj.selkie.link

import io.github.keplersj.selkie.engine.EngineEnv
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/**
 * The passwords Linux apps save (canvas: Perm-Quiet, "Fingerprint and face"). droidc's Secret Service
 * stand-in keeps none of them in the container: it sends them here whole after each change
 * (`secrets-save {index, data}`), and Selkie keeps both encrypted with a key that stays in Android's
 * keystore. The index (labels and attributes, no secrets) goes back whenever the stand-in starts
 * (`secrets-open` → `secrets-index`), so Linux apps find their items, locked. The data goes back only
 * after the person confirms with Android's fingerprint, face or screen lock (`secrets-unlock {id}` →
 * `secrets-unlocked {id, ok, data}`).
 *
 * Selkie never reads what is inside either: they are the stand-in's text, kept per container, left out
 * of Android's backup (the key doesn't move to another phone) and deleted with the container.
 */
object GuestSecrets {
    /** What the engine's `ready` line lists when its stand-in is there. */
    const val CAPABILITY = "secrets"
    /** The most either text may be, as droidc caps its own. */
    const val MAX = 8 * 1024 * 1024

    data class Save(val index: String, val data: String)

    private fun text(body: JsonObject, key: String): String? =
        runCatching { body[key]?.jsonPrimitive?.takeIf { it.isString }?.contentOrNull }.getOrNull()?.takeIf { it.length <= MAX }

    fun parseSave(body: JsonObject): Save? {
        return Save(text(body, "index") ?: return null, text(body, "data") ?: return null)
    }

    /** `index` is left out where nothing is kept yet. */
    fun indexLine(index: String?): String = buildJsonObject {
        put("kind", "secrets-index")
        if (index != null) put("index", index)
    }.toString()

    fun unlockedLine(id: String, ok: Boolean, data: String?): String = buildJsonObject {
        put("kind", "secrets-unlocked")
        put("id", id)
        put("ok", ok)
        if (ok && data != null) put("data", data)
    }.toString()

    fun subtitle(container: String): String = "Unlock the passwords saved in $container"

    /** Encrypts what is kept. On a phone, [KeystoreCipher]. */
    interface Cipher {
        fun seal(plain: ByteArray): ByteArray
        /** Null for what this cipher didn't seal, or what was changed since. */
        fun open(sealed: ByteArray): ByteArray?
    }

    /** The kept texts, a pair of files for each container under [dir]. */
    class Store(private val dir: File, private val cipher: Cipher) {
        private fun file(container: String, what: String): File? =
            if (EngineEnv.isValidContainerName(container)) File(dir, "$container.$what") else null

        private fun read(container: String, what: String): String? = runCatching {
            val f = file(container, what)?.takeIf { it.isFile } ?: return null
            cipher.open(f.readBytes())?.toString(Charsets.UTF_8)
        }.getOrNull()

        fun index(container: String): String? = read(container, "index")
        fun data(container: String): String? = read(container, "data")

        /** Whether anything is kept for [container], readable or not. */
        fun has(container: String): Boolean = file(container, "data")?.isFile == true

        /** Keeps [save] in place of what was kept; each file is whole or untouched. */
        @Synchronized fun save(container: String, save: Save): Boolean = runCatching {
            dir.mkdirs()
            for ((what, text) in listOf("data" to save.data, "index" to save.index)) {
                val f = file(container, what) ?: return false
                val tmp = File(dir, "${f.name}.tmp")
                tmp.writeBytes(cipher.seal(text.toByteArray(Charsets.UTF_8)))
                Files.move(tmp.toPath(), f.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            }
            true
        }.getOrDefault(false)

        @Synchronized fun forget(container: String) {
            for (what in listOf("data", "index", "data.tmp", "index.tmp")) file(container, what)?.let { runCatching { Files.deleteIfExists(it.toPath()) } }
        }
    }

    /**
     * AES-GCM with a key made in, and never leaving, Android's keystore. The key isn't tied to a
     * fingerprint itself: Selkie asks for the confirmation before it opens the data.
     */
    class KeystoreCipher(private val alias: String = "selkie-saved-passwords") : Cipher {
        private fun key(): javax.crypto.SecretKey {
            val ks = java.security.KeyStore.getInstance(PROVIDER).apply { load(null) }
            (ks.getKey(alias, null) as? javax.crypto.SecretKey)?.let { return it }
            val spec = android.security.keystore.KeyGenParameterSpec.Builder(alias,
                android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or android.security.keystore.KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build()
            return javax.crypto.KeyGenerator.getInstance(android.security.keystore.KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
                .apply { init(spec) }.generateKey()
        }

        override fun seal(plain: ByteArray): ByteArray {
            val c = javax.crypto.Cipher.getInstance(AES_GCM).apply { init(javax.crypto.Cipher.ENCRYPT_MODE, key()) }
            val sealed = c.doFinal(plain)
            return byteArrayOf(VERSION, c.iv.size.toByte()) + c.iv + sealed
        }

        override fun open(sealed: ByteArray): ByteArray? = runCatching {
            if (sealed.size < 2 || sealed[0] != VERSION) return null
            val n = sealed[1].toInt()
            if (n !in 12..16 || sealed.size < 2 + n) return null
            val c = javax.crypto.Cipher.getInstance(AES_GCM)
            c.init(javax.crypto.Cipher.DECRYPT_MODE, key(), javax.crypto.spec.GCMParameterSpec(128, sealed, 2, n))
            c.doFinal(sealed, 2 + n, sealed.size - 2 - n)
        }.getOrNull()

        private companion object {
            const val PROVIDER = "AndroidKeyStore"
            const val AES_GCM = "AES/GCM/NoPadding"
            const val VERSION: Byte = 1
        }
    }
}
