package io.github.keplersj.selkie

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class DeleteTreeTest {
    // Everything, the stand-ins for host directories included, stays under this folder.
    @get:Rule val temporary = TemporaryFolder()

    private fun standIn(name: String) = File(temporary.newFolder(name), "keep").apply { writeText("keep") }

    private fun link(at: File, target: String) {
        Files.createSymbolicLink(at.toPath(), java.nio.file.Paths.get(target))
    }

    @Test fun linksAreRemovedAndWhatTheyPointToIsKept() {
        val keep = standIn("host")
        val tree = temporary.newFolder("tree")
        File(tree, "usr/bin").apply { mkdirs() }.resolve("sh").writeText("")
        link(File(tree, "absolute"), keep.parentFile!!.path)
        link(File(tree, "relative"), "../host")
        link(File(tree, "dangling"), "/nowhere")
        tree.deleteTree()
        assertFalse(tree.exists())
        assertEquals("keep", keep.readText())
    }

    @Test fun aLinkAsTheRootIsRemovedAlone() {
        val keep = standIn("host")
        val root = File(temporary.root, "root")
        link(root, keep.parentFile!!.path)
        root.deleteTree()
        assertFalse(Files.isSymbolicLink(root.toPath()))
        assertEquals("keep", keep.readText())
    }

    @Test fun directoriesThisProcessHoldsOpenAreNotReachedThroughProc() {
        val keep = standIn("open")
        val tree = temporary.newFolder("tree")
        link(File(tree, "fd"), "/proc/self/fd")
        Files.newDirectoryStream(keep.parentFile!!.toPath()).use { tree.deleteTree() }
        assertFalse(tree.exists())
        assertEquals("keep", keep.readText())
    }

    @Test fun testsDoNotUseTheDeleteThatFollowsLinks() {
        val banned = "delete" + "Recursively("
        val dirs = listOf("src/test", "src/testDebug", "src/androidTest", "src/sharedTest", "../wear/src/test", "../wear/src/testDebug")
        val sources = dirs.flatMap { dir -> File(dir).also { assertTrue(dir, it.isDirectory) }.walk().toList() }
            .filter { it.extension == "kt" || it.extension == "java" }
        assertEquals(emptyList<File>(), sources.filter { banned in it.readText() })
    }
}
