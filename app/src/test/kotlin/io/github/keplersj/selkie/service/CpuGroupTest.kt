package io.github.keplersj.selkie.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CpuGroupTest {
    @Test fun warnsOnlyForTheKnownBackgroundGroup() {
        assertEquals("Selkie is in Android's background CPU group; speed may be reduced",
            cpuGroupWarning("/background\n"))
        for (cpuset in listOf(null, "", "/", "/foreground", "/top-app", "/restricted", "/background-other")) {
            assertNull(cpuGroupWarning(cpuset))
        }
    }

    @Test fun warningDoesNotDiscardSessionOrProgressText() {
        val warning = cpuGroupWarning("/background")
        assertEquals("$warning · Desktop running", cpuGroupNotificationText("Desktop running", warning))
        assertEquals("$warning · Downloading layers", cpuGroupNotificationText("Downloading layers", warning))
        assertEquals("2 terminals running", cpuGroupNotificationText("2 terminals running", null))
    }
}
