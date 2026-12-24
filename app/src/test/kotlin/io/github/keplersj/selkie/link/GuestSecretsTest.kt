package io.github.keplersj.selkie.link

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class GuestSecretsTest {
    /** Not encryption: enough to see that what is on disk isn't the text, and that a changed file is refused. */
    private class Fake(private val key: Int = 0x5a) : GuestSecrets.Cipher {
        override fun seal(plain: ByteArray) = byteArrayOf(7) + plain.map { (it.toInt() xor key).toByte() } + byteArrayOf(plain.sum().toByte())
        override fun open(sealed: ByteArray): ByteArray? {
            if (sealed.size < 2 || sealed[0] != 7.toByte()) return null
            val plain = sealed.copyOfRange(1, sealed.size - 1).map { (it.toInt() xor key).toByte() }.toByteArray()
            return plain.takeIf { it.sum().toByte() == sealed.last() }
        }
    }

    private fun body(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    @Test fun whatIsKeptComesBackAndIsNotOnDiskAsText() {
        val dir = Files.createTempDirectory("saved-passwords").toFile()
        val store = GuestSecrets.Store(dir, Fake())
        assertNull(store.index("work"))
        assertFalse(store.has("work"))
        assertTrue(store.save("work", GuestSecrets.Save("the index", "hunter2 and the rest")))
        assertEquals("the index", store.index("work"))
        assertEquals("hunter2 and the rest", store.data("work"))
        assertTrue(store.has("work"))
        assertEquals(listOf("work.data", "work.index"), dir.list()!!.sorted())
        assertFalse(File(dir, "work.data").readText(Charsets.ISO_8859_1).contains("hunter2"))
        // Each container has its own, and a name that isn't a container's reaches no file.
        assertNull(store.data("other"))
        assertFalse(store.save("../escape", GuestSecrets.Save("i", "d")))
        assertNull(store.data("../work"))
        // Another key (a new phone, say) reads nothing, and Selkie still knows something is kept.
        val moved = GuestSecrets.Store(dir, Fake(key = 0x11))
        assertNull(moved.data("work"))
        assertTrue(moved.has("work"))
        store.forget("work")
        assertEquals(emptyList<String>(), dir.list()!!.toList())
    }

    @Test fun theLinesAreWhatTheEngineReads() {
        assertEquals("""{"kind":"secrets-index"}""", GuestSecrets.indexLine(null))
        assertEquals("""{"kind":"secrets-index","index":"{}"}""", GuestSecrets.indexLine("{}"))
        assertEquals("""{"kind":"secrets-unlocked","id":"u1","ok":true,"data":"d"}""", GuestSecrets.unlockedLine("u1", true, "d"))
        assertEquals("""{"kind":"secrets-unlocked","id":"u1","ok":true}""", GuestSecrets.unlockedLine("u1", true, null))
        // A refusal never carries the data.
        assertEquals("""{"kind":"secrets-unlocked","id":"u1","ok":false}""", GuestSecrets.unlockedLine("u1", false, "d"))
        assertEquals(GuestSecrets.Save("i", "d"), GuestSecrets.parseSave(body("""{"kind":"secrets-save","index":"i","data":"d"}""")))
        assertNull(GuestSecrets.parseSave(body("""{"kind":"secrets-save","index":"i"}""")))
        assertNull(GuestSecrets.parseSave(body("""{"kind":"secrets-save","index":1,"data":"d"}""")))
        assertEquals("u1", GuestVerify.parse(body("""{"kind":"secrets-unlock","id":"u1"}""")))
        assertEquals("Unlock the passwords saved in work", GuestSecrets.subtitle("work"))
    }
}
