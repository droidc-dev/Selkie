package io.github.keplersj.selkie.ui

import io.github.keplersj.selkie.service.DesktopState
import org.junit.Assert.assertEquals
import org.junit.Test

class CarModelTest {
    @Test fun withADesktopTheDrivingScreenSaysItComesBack() = assertEquals(
        "Selkie is trying to keep default and dev running. The desktop comes back when you park. If Android closed it meanwhile, Selkie says so then.",
        carDrivingLine(Fixtures.homeContainers))

    @Test fun oneContainerWithTerminalsOnly() {
        val s = Fixtures.homeContainers.copy(desktop = DesktopState.Stopped, desktopContainer = null,
            sessions = Fixtures.homeContainers.sessions.filter { it.container == "dev" })
        assertEquals("Selkie is trying to keep dev running. Its terminals come back when you park. If Android closed it meanwhile, Selkie says so then.", carDrivingLine(s))
    }

    @Test fun nothingRunning() = assertEquals("Nothing is running. Selkie comes back when you park.",
        carDrivingLine(Fixtures.homeContainers.copy(desktop = DesktopState.Stopped, desktopContainer = null,
            sessions = emptyList())))

    @Test fun rootRequestsWaitUntilParked() {
        val one = io.github.keplersj.selkie.service.RootRequest(1, "dev", "sudo", listOf("id"), "/")
        assertEquals(null, carRootLine(Fixtures.homeContainers))
        assertEquals("A root request from dev waits until you park.",
            carRootLine(Fixtures.homeContainers.copy(rootRequests = listOf(one))))
        assertEquals("2 root requests wait until you park.",
            carRootLine(Fixtures.homeContainers.copy(rootRequests = listOf(one, one.copy(id = 2, container = "default")))))
    }
}
