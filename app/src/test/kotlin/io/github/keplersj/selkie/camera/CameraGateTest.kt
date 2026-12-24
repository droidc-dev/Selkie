package io.github.keplersj.selkie.camera

import io.github.keplersj.selkie.camera.CameraGate.Action
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class CameraGateTest {
    @Test fun the_camera_is_asked_for_once_and_on_only_while_wanted_and_allowed() {
        val g = CameraGate()
        assertEquals(Action.Ask, g.onWanted(true))
        assertEquals(Action.Nothing, g.onWanted(true))
        assertEquals(Action.Send, g.answer(CameraChoice.WhileRunning))
        assertEquals(Action.Stop, g.onWanted(false))
        // Allowed while running: the next program doesn't raise the question again.
        assertEquals(Action.Send, g.onWanted(true))
    }

    @Test fun only_this_time_ends_when_the_program_lets_go() {
        val g = CameraGate()
        g.onWanted(true)
        assertEquals(Action.Send, g.answer(CameraChoice.Once))
        assertEquals(Action.Stop, g.onWanted(false))
        assertEquals(Action.Ask, g.onWanted(true))
        // An answer that comes after the program left turns nothing on, and is used up.
        g.onWanted(false)
        assertEquals(Action.Nothing, g.answer(CameraChoice.Once))
        assertEquals(Action.Ask, g.onWanted(true))
    }

    @Test fun a_no_lasts_and_a_dismissal_does_not() {
        val g = CameraGate()
        g.onWanted(true)
        assertEquals(Action.Nothing, g.answer(CameraChoice.Deny))
        g.onWanted(false)
        assertEquals(Action.Nothing, g.onWanted(true))
        g.onWanted(false)
        g.forget()
        assertEquals(Action.Ask, g.onWanted(true))
    }

    @Test fun only_the_engines_two_lines_are_read() {
        assertEquals(true, CameraGate.parse("wanted 1"))
        assertEquals(false, CameraGate.parse(" wanted 0 "))
        assertEquals(null, CameraGate.parse("wanted 2"))
        assertEquals(null, CameraGate.parse("camera-in: hello"))
    }

    @Test fun planes_with_padding_and_interleaved_chroma_pack_to_i420() {
        // 4x2: luma rows padded to 6; chroma 2x1 interleaved (pixel stride 2), as most phones give it.
        val y = ByteBuffer.wrap(byteArrayOf(1, 2, 3, 4, 0, 0, 5, 6, 7, 8))
        val u = ByteBuffer.wrap(byteArrayOf(20, 99, 21))
        val v = ByteBuffer.wrap(byteArrayOf(30, 99, 31))
        val out = ByteArray(I420.bytes(4, 2))
        assertEquals(12, out.size)
        assertTrue(I420.pack(I420.Plane(y, 6, 1), I420.Plane(u, 4, 2), I420.Plane(v, 4, 2), 4, 2, out))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 20, 21, 30, 31), out)
        // A plane shorter than its strides say is refused, not read past.
        assertFalse(I420.pack(I420.Plane(ByteBuffer.wrap(ByteArray(5)), 6, 1), I420.Plane(u, 4, 2), I420.Plane(v, 4, 2), 4, 2, out))
        assertFalse(I420.pack(I420.Plane(y, 6, 1), I420.Plane(u, 4, 2), I420.Plane(v, 4, 2), 4, 2, ByteArray(3)))
    }
}
