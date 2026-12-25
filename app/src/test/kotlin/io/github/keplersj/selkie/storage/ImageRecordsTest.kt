package io.github.keplersj.selkie.storage

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ImageRecordsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun version(dir: File, link: String, id: String, ref: String) {
        File(dir, "deployments/$id").mkdirs()
        File(dir, "deployments/$id/deployment.json").writeText(
            """{"id":"$id","image_ref":"$ref","manifest_digest":"sha256:$id","created":"2026-11-18T00:00:00Z","something_new":1}""")
        Files.createSymbolicLink(File(dir, link).toPath(), File("deployments/$id").toPath())
    }

    @Test fun every_containers_versions_are_read_with_their_download_size() {
        val root = tmp.root
        version(root, "current", "aaaa", "x/one:1")
        version(root, "previous", "bbbb", "x/one:1")
        val dev = File(root, "containers/dev").apply { mkdirs() }
        version(dev, "current", "cccc", "x/two:1")
        File(root, "blobs").mkdirs()
        File(root, "blobs/aaaa").writeText("""{"config":{"size":1},"layers":[{"size":10},{"size":20}]}""")
        val all = ImageRecords.read(root)
        assertEquals(listOf("default:true:31", "default:false:0", "dev:true:0"), all.map { "${it.container}:${it.current}:${it.bytes}" })
        assertEquals("x/two:1", all.last().deployment.imageRef)
    }

    @Test fun damaged_and_missing_records_are_left_out() {
        assertTrue(ImageRecords.read(tmp.root).isEmpty())
        version(tmp.root, "current", "aaaa", "x/one:1")
        File(tmp.root, "deployments/aaaa/deployment.json").writeText("{")
        assertTrue(ImageRecords.read(tmp.root).isEmpty())
    }
}
