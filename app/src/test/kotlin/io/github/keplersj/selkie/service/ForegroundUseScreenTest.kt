package io.github.keplersj.selkie.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ForegroundUseScreenTest {
    @Test fun the_service_declares_screen_sharing_only_while_sharing() {
        assertEquals(android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or
            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION, ForegroundUse.types(35, false, false, screen = true))
        assertEquals("Camera in use · Sharing the screen", ForegroundUse.text(false, true, true))
        assertNull(ForegroundUse.text(false, false, false))
    }
}
