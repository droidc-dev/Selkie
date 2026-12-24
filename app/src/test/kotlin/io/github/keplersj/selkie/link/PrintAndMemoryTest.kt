package io.github.keplersj.selkie.link

import io.github.keplersj.selkie.engine.SelkieJson
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files

class PrintAndMemoryTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun parse(json: String) = GuestPrint.parse(SelkieJson.parseToJsonElement(json).jsonObject)

    @Test fun `only droidc's own files are printed`() {
        assertEquals(GuestPrint.Request("3.pdf", "Report"), parse("""{"kind":"print","name":"3.pdf","title":"Report"}"""))
        assertEquals("Document", parse("""{"kind":"print","name":"3.pdf","title":"\\n "}""".replace("\\\\", "\\"))!!.title)
        for (bad in listOf("../3.pdf", "a.pdf", "3.pdf/x", "", ".3.pdf.new")) assertNull(bad, parse("""{"kind":"print","name":"$bad"}"""))
        assertNull(parse("""{"kind":"print"}"""))
        assertEquals("Report · default", GuestPrint.jobTitle(GuestPrint.Request("3.pdf", "Report"), "default"))
    }

    @Test fun `a staged document is taken once, and never through a link`() {
        val run = tmp.newFolder("run")
        val dir = File(run, "${FilePicker.DIR}/print").apply { mkdirs() }
        File(dir, "1.pdf").writeText("%PDF-1.7")
        val out = ByteArrayOutputStream()
        assertTrue(FilePicker.takeStaged(run, "print", "1.pdf", 100, out))
        assertArrayEquals("%PDF-1.7".toByteArray(), out.toByteArray())
        assertFalse(File(dir, "1.pdf").exists())

        File(dir, "2.pdf").writeText("%PDF-1.7")
        assertFalse("over the limit", FilePicker.takeStaged(run, "print", "2.pdf", 4, ByteArrayOutputStream()))
        val secret = tmp.newFile("secret").apply { writeText("%PDF-secret") }
        Files.createSymbolicLink(File(dir, "3.pdf").toPath(), secret.toPath())
        assertFalse(FilePicker.takeStaged(run, "print", "3.pdf", 100, ByteArrayOutputStream()))
        assertTrue(secret.exists())
    }

    @Test fun `memory is measured against Android's own limit`() {
        val mb = 1L shl 20
        fun level(available: Long, low: Boolean = false) = MemoryPressure.level(available * mb, 200 * mb, low)
        assertNull(level(1000))
        assertEquals(MemoryLevel.Low, level(350))
        assertEquals(MemoryLevel.Medium, level(250))
        assertEquals(MemoryLevel.Critical, level(150))
        assertEquals(MemoryLevel.Critical, level(1000, low = true))
        assertEquals("""{"kind":"memory","level":"medium"}""", MemoryPressure.line(MemoryLevel.Medium))
    }

    @Test fun `a warning comes when it gets worse, and again while it stays bad`() {
        assertTrue(MemoryPressure.due(MemoryLevel.Low, null, 0))
        assertTrue(MemoryPressure.due(MemoryLevel.Critical, MemoryLevel.Low, 10_000))
        assertFalse(MemoryPressure.due(MemoryLevel.Low, MemoryLevel.Low, 10_000))
        assertFalse(MemoryPressure.due(MemoryLevel.Low, MemoryLevel.Critical, 10_000))
        assertTrue(MemoryPressure.due(MemoryLevel.Low, MemoryLevel.Low, MemoryPressure.REPEAT_MS))
        assertFalse(MemoryPressure.due(null, MemoryLevel.Low, MemoryPressure.REPEAT_MS))
    }
}
