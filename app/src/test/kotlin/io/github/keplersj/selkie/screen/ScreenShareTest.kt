package io.github.keplersj.selkie.screen

import io.github.keplersj.selkie.service.ForegroundUse
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class ScreenShareTest {
    private fun body(s: String) = Json.parseToJsonElement(s).jsonObject

    @Test fun a_line_turns_sharing_on_or_off() {
        assertEquals(true, ScreenShare.parse(body("""{"kind":"screen-share","on":true}""")))
        assertEquals(false, ScreenShare.parse(body("""{"on":false}""")))
        assertNull(ScreenShare.parse(body("""{"on":"true"}""")))
        assertNull(ScreenShare.parse(body("""{}""")))
    }

    @Test fun the_capture_keeps_the_screens_shape_with_even_sides() {
        assertEquals(576 to 1280, ScreenShare.size(1080, 2400))
        assertEquals(1280 to 720, ScreenShare.size(2560, 1440))
        assertEquals(720 to 1280, ScreenShare.size(720, 1280))
        assertEquals(480 to 852, ScreenShare.size(481, 853))
        assertEquals(16 to 16, ScreenShare.size(0, 0))
    }

    @Test fun rgba_becomes_video_range_i420() {
        // 2x2 with a padded row: white, black / red, blue.
        val stride = 12
        val px = ByteBuffer.allocate(stride * 2)
        fun put(at: Int, r: Int, g: Int, b: Int) { px.put(at, r.toByte()); px.put(at + 1, g.toByte()); px.put(at + 2, b.toByte()); px.put(at + 3, 255.toByte()) }
        put(0, 255, 255, 255); put(4, 0, 0, 0); put(stride, 255, 0, 0); put(stride + 4, 0, 0, 255)
        val out = ByteArray(ScreenShare.i420Bytes(2, 2))
        assertTrue(ScreenShare.toI420(px, stride, 2, 2, out))
        // Luma: white 235, black 16, red 82, blue 41; chroma from the top-left (white): neutral.
        assertArrayEquals(byteArrayOf(235.toByte(), 16, 82, 41, 128.toByte(), 128.toByte()), out)
        assertFalse("odd sizes are refused", ScreenShare.toI420(px, stride, 1, 2, out))
        assertFalse("a short buffer is refused", ScreenShare.toI420(ByteBuffer.allocate(8), 8, 2, 2, out))
        assertFalse(ScreenShare.toI420(px, stride, 2, 2, ByteArray(5)))
    }

    @Test fun the_service_declares_screen_sharing_only_while_sharing() {
        assertEquals(android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or
            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION, ForegroundUse.types(35, false, false, screen = true))
        assertEquals("Camera in use · Sharing the screen", ForegroundUse.text(false, true, true))
        assertNull(ForegroundUse.text(false, false, false))
    }
}
