package io.github.keplersj.selkie.platform

import io.github.keplersj.selkie.service.RunRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ContainerTileTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun label_is_the_name_cut_to_what_a_tile_shows() {
        assertEquals("default", ContainerTile.label("default"))
        assertEquals("exactly-18-chars-x", ContainerTile.label("exactly-18-chars-x"))
        val long = ContainerTile.label("a-very-long-container-name")
        assertEquals(ContainerTile.MAX_LABEL, long.length)
        assertEquals("a-very-long-conta…", long)
    }

    @Test fun look_follows_what_runs() {
        val running = RunRecord("work", desktop = true)
        assertEquals(ContainerTile.Look("work", "Running", ContainerTile.State.Running), ContainerTile.look("work", true, running))
        assertEquals(ContainerTile.Look("work", "Stopped", ContainerTile.State.Stopped), ContainerTile.look("work", true, null))
        // A record left for a container that is gone doesn't make it look alive.
        assertEquals(ContainerTile.State.Missing, ContainerTile.look("work", false, running).state)
    }

    @Test fun a_tap_never_stops_a_container_by_itself() {
        assertEquals(ContainerTile.Tap.Start, ContainerTile.tap(ContainerTile.State.Stopped))
        assertEquals(ContainerTile.Tap.ConfirmStop, ContainerTile.tap(ContainerTile.State.Running))
        assertEquals(ContainerTile.Tap.Open, ContainerTile.tap(ContainerTile.State.Missing))
    }

    @Test fun the_confirmation_names_what_closes() {
        assertEquals("its desktop", ContainerTile.closes(RunRecord("c", desktop = true)))
        assertEquals("its terminal", ContainerTile.closes(RunRecord("c", desktop = false, terminals = 1)))
        assertEquals("its desktop and its 3 terminals", ContainerTile.closes(RunRecord("c", desktop = true, terminals = 3)))
        assertEquals("Firefox and its terminal", ContainerTile.closes(RunRecord("c", desktop = true, appId = "firefox", appName = "Firefox", terminals = 1)))
        assertEquals("what it is running", ContainerTile.closes(RunRecord("c", desktop = false)))
    }

    @Test fun the_tile_is_for_the_chosen_container_else_the_one_last_shown() {
        assertEquals("work", ContainerTile.container("work", "default"))
        assertEquals("scratch", ContainerTile.container(null, "scratch"))
        assertEquals("default", ContainerTile.container(null, null))
        // A name no container can have is not trusted from preferences.
        assertEquals("scratch", ContainerTile.container("../etc", "scratch"))
    }

    @Test fun exists_reads_droidcs_layout() {
        val root = File(tmp.root, "droidc")
        assertFalse(ContainerTile.exists(root, "default"))
        File(root, "deployments/aaaa").mkdirs()
        File(root, "containers/work/deployments/bbbb").mkdirs()
        File(root, "containers/empty/deployments").mkdirs()
        assertTrue(ContainerTile.exists(root, "default"))
        assertTrue(ContainerTile.exists(root, "work"))
        assertFalse(ContainerTile.exists(root, "empty"))
        assertFalse(ContainerTile.exists(root, "missing"))
    }
}
