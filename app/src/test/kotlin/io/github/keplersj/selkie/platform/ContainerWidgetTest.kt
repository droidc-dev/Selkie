package io.github.keplersj.selkie.platform

import io.github.keplersj.selkie.service.RunRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ContainerWidgetTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun state_says_what_runs() {
        assertEquals("Stopped", ContainerWidget.state(null))
        assertEquals("Running · desktop and 2 terminals", ContainerWidget.state(RunRecord("c", desktop = true, terminals = 2)))
        assertEquals("Running · 1 terminal", ContainerWidget.state(RunRecord("c", desktop = false, terminals = 1)))
        assertEquals("Running · desktop", ContainerWidget.state(RunRecord("c", desktop = true)))
        assertEquals("Running", ContainerWidget.state(RunRecord("c", desktop = false)))
    }

    @Test fun an_apps_name_stays_off_the_home_screen() {
        // Shows state only: what a container names beyond its own name doesn't appear.
        val r = RunRecord("c", desktop = true, appId = "org.example.Secret", appName = "Secret Project")
        assertEquals("Running · an app", ContainerWidget.state(r))
    }

    @Test fun a_row_per_container_with_the_action_that_fits() {
        val rows = ContainerWidget.rows(listOf("default", "work"), listOf(RunRecord("default", desktop = true, terminals = 2)))
        assertEquals(listOf(
            ContainerWidget.Row("default", "Running · desktop and 2 terminals", true),
            ContainerWidget.Row("work", "Stopped", false)), rows)
        assertEquals(listOf("Stop", "Start"), rows.map { it.action })
        // A record for a container that is gone adds no row.
        assertEquals(emptyList<ContainerWidget.Row>(), ContainerWidget.rows(emptyList(), listOf(RunRecord("old", desktop = true))))
    }

    @Test fun rows_fit_the_height() {
        assertEquals(1, ContainerWidget.visibleRows(110))
        assertEquals(2, ContainerWidget.visibleRows(160))
        assertEquals(4, ContainerWidget.visibleRows(280))
        assertEquals(6, ContainerWidget.visibleRows(900))
        assertEquals(1, ContainerWidget.visibleRows(0))
        assertEquals("2 more", ContainerWidget.more(5, 3))
        assertNull(ContainerWidget.more(3, 3))
    }

    @Test fun installed_reads_droidcs_layout_default_first() {
        val root = File(tmp.root, "droidc")
        assertEquals(emptyList<String>(), ContainerWidget.installed(root))
        File(root, "containers/work/deployments/a").mkdirs()
        File(root, "containers/alpha/deployments/a").mkdirs()
        File(root, "containers/empty/deployments").mkdirs()
        File(root, "containers/Bad Name/deployments/a").mkdirs()
        assertEquals(listOf("alpha", "work"), ContainerWidget.installed(root))
        File(root, "deployments/a").mkdirs()
        assertEquals(listOf("default", "alpha", "work"), ContainerWidget.installed(root))
    }
}
