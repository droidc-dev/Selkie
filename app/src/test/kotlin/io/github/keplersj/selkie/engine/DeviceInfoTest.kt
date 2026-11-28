package io.github.keplersj.selkie.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceInfoTest {
    @Test
    fun chassisFollowsUiModeAndWidth() {
        assertEquals("tablet", DeviceInfo.chassisOf(1, 800))
        assertEquals("handset", DeviceInfo.chassisOf(1, 411))
        assertEquals("tablet", DeviceInfo.chassisOf(0, 600))
        assertEquals("desktop", DeviceInfo.chassisOf(2, 900))
        assertEquals("watch", DeviceInfo.chassisOf(6, 200))
        // A TV (4) has no systemd chassis.
        assertEquals("", DeviceInfo.chassisOf(4, 540))
    }

    @Test
    fun vendorAndModelAreOneCleanLine() {
        assertEquals("Samsung", DeviceInfo.vendorOf("samsung"))
        assertEquals("Google", DeviceInfo.vendorOf("Google"))
        assertEquals("Pixel 9", DeviceInfo.clean(" Pixel\n 9\t"))
    }
}
