package io.github.keplersj.selkie.ui

import io.github.keplersj.selkie.camera.CameraChoice
import io.github.keplersj.selkie.camera.CameraStanding
import io.github.keplersj.selkie.engine.AppEntry
import io.github.keplersj.selkie.engine.unavailableDescription
import io.github.keplersj.selkie.service.DesktopState
import io.github.keplersj.selkie.service.History
import io.github.keplersj.selkie.service.HistoryEntry
import io.github.keplersj.selkie.service.OpKind
import io.github.keplersj.selkie.service.Operation
import io.github.keplersj.selkie.service.ServiceState
import io.github.keplersj.selkie.service.SessionInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.ZoneOffset

/** What Selkie says about things that run, stop and fail. */
class RunningTextTest {
    @Test fun aFailureSaysWhenWhatIsLostAndWhatIsNot() {
        val f = DesktopState.Failed("exited", "", "dev", at = 14 * 3_600_000L + 2 * 60_000)
        assertEquals("Stopped at 14:02. Anything unsaved in Text Editor is lost. The files you saved are safe.",
            failedText(f, "Text Editor", 0, ZoneOffset.UTC))
        assertEquals("Stopped at 14:02. Anything unsaved in it is lost. The files you saved are safe. " +
            "The 2 terminals open in dev are not affected.", failedText(f, null, 2, ZoneOffset.UTC))
        assertEquals("Anything unsaved in it is lost. The files you saved are safe.", failedText(DesktopState.Failed("x", ""), null, 0))
    }

    @Test fun goingBackNamesWhatItCloses() {
        val s = ServiceState(container = "dev")
        assertNull(openHere(s))
        val terminals = listOf(SessionInfo("1", "a", true, "dev"), SessionInfo("2", "b", true, "other"), SessionInfo("3", "c", false, "dev"))
        assertEquals("1 terminal", openHere(s.copy(sessions = terminals)))
        assertEquals("the desktop and 1 terminal",
            openHere(s.copy(sessions = terminals, desktop = DesktopState.Running(1, 1), desktopContainer = "dev")))
    }

    @Test fun stopAllGoesContainerByContainer() {
        assertEquals("default: desktop, 2 terminals\ndev: 1 terminal\n\nAnything unsaved in them is lost. Containers and their " +
            "files stay. The task that is running goes on.",
            stopAllText(listOf(ActiveContainer("default", true, null, 2), ActiveContainer("dev", false, null, 1)), task = true))
        assertEquals("default: GIMP\n\nAnything unsaved in them is lost. Containers and their files stay.",
            stopAllText(listOf(ActiveContainer("default", true, "GIMP", 0)), task = false))
    }

    @Test fun cancellingSaysWhatIsKept() {
        val op = Operation.Running(OpKind.UPGRADE, "r", phase = "download", current = 1_500_000_000, total = 3_000_000_000, container = "dev")
        assertEquals("Nothing in the container changes. The ${formatBytes(1_500_000_000)} already downloaded of " +
            "${formatBytes(3_000_000_000)} is kept for next time.", cancelText(op))
        assertEquals("dev isn't created. Nothing was downloaded yet.",
            cancelText(op.copy(phase = Operation.WAITING, creating = true)))
    }

    @Test fun theCameraSaysItsAnswerAndLastUse() {
        assertEquals("Asks when a program opens it · never used", CameraStanding().text { "" })
        assertEquals("Allowed while the desktop runs · on now", CameraStanding(CameraChoice.WhileRunning, on = true, lastUsed = 5).text { "" })
        assertEquals("Asks when a program opens it · last used 14 Jun", CameraStanding(lastUsed = 5).text { "14 Jun" })
    }

    @Test fun aMissingServiceIsExplained() {
        val app = AppEntry("a", "A", available = false, unavailableReason = "service-missing")
        assertEquals("Updates come from the container's Updates tab in Selkie, not from inside it.",
            app.copy(unavailableService = "bootc").unavailableDescription())
        assertEquals("It needs foo, which doesn't run here.", app.copy(unavailableService = "foo").unavailableDescription())
    }

    @Test fun historyKeepsItsContainerAndReadsOlderEntries() {
        val list = listOf(HistoryEntry(1, "Created dev", "", true, "dev"), HistoryEntry(2, "Downloaded an image", "", true))
        assertEquals(list, History.decode(History.encode(list)))
        assertEquals(listOf(HistoryEntry(3, "t", "d", false)), History.decode("3\tfalse\tt\td"))
    }

    @Test fun anImageIsNamedWithItsTag() {
        assertEquals("Bluefin LTS · stable", imageWithTag("ghcr.io/projectbluefin/bluefin-lts:stable"))
        assertEquals("app:1", imageWithTag("registry.example/app:1"))
        assertEquals("No image", imageWithTag(null))
    }

    @Test fun theTerminalRowSaysItsSize() {
        assertEquals("16 sp · 1 extra key", terminalLine(16, 1))
        assertEquals("14 sp · no extra keys", terminalLine(14, 0))
    }

    @Test fun anUnsignedImageCostsASealedContainerAlone() {
        assertEquals(TrustText.UNSIGNED_SEALED, TrustText.unsignedEffect(listOf("other"), sealed = true))
    }

    @Test fun onlyGameModeUsesTheGraphicsChip() {
        assertEquals(false, usesGpu(listOf("gnome-shell", "--headless")))
        assertEquals(false, usesGpu(null))
        assertEquals(true, usesGpu(listOf("sh", "-c", "test -S \$SELKIE_VENUS_SOCKET && exec gamescope")))
    }

    @Test fun unpackingCountsFiles() {
        assertEquals("12,345 files", filesSoFar("layer 3/68, 12345 files"))
        assertEquals(null, filesSoFar("layer 3/68"))
        assertEquals(null, filesSoFar(null))
    }
}
