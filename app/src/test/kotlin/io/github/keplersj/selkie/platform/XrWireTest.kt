package io.github.keplersj.selkie.platform

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class XrWireTest {
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
    private fun hello(version: Int = 1, flags: Int = XrWire.OPENGL, app: String = "cube") =
        XrWire.FromGuest.Hello(version, app, "", flags, listOf("XR_KHR_opengl_enable"))

    @Test fun `messages from the container are read as droidc writes them`() {
        // droidc's xrshim encodes Hello{version 1, app "cube", engine "", flags OPENGL, ["XR_MND_headless"]} as this.
        val hello = bytes(1, 0, 1, 0, 0, 0, 4, 0) + "cube".toByteArray() + bytes(0, 0, 2, 0, 0, 0, 1, 0, 15, 0) + "XR_MND_headless".toByteArray()
        assertEquals(XrWire.FromGuest.Hello(1, "cube", "", 2, listOf("XR_MND_headless")), XrWire.decode(hello))
        assertEquals(XrWire.FromGuest.Session(listOf("/a")), XrWire.decode(bytes(2, 0, 1, 0, 2, 0) + "/a".toByteArray()))
        assertEquals(XrWire.FromGuest.Wait, XrWire.decode(bytes(3, 0)))
        assertEquals(XrWire.FromGuest.Ended, XrWire.decode(bytes(5, 0)))
        assertEquals(XrWire.FromGuest.Bye, XrWire.decode(bytes(6, 0)))
        // One pixel an eye: two pixels, eight bytes.
        val submit = XrWire.decode(bytes(4, 0, 1, 0, 0, 0, 1, 0, 0, 0, 9, 0, 0, 0, 0, 0, 0, 0, 1, 2, 3, 4, 5, 6, 7, 8)) as XrWire.FromGuest.Submit
        assertEquals(listOf(1L, 1L, 9L), listOf(submit.width.toLong(), submit.height.toLong(), submit.time))
        assertArrayEquals(bytes(1, 2, 3, 4, 5, 6, 7, 8), submit.pixels)
    }

    @Test fun `what doesn't add up is not a message`() {
        assertNull(XrWire.decode(bytes(3, 0, 0)))                     // more than the kind has
        assertNull(XrWire.decode(bytes(1, 0, 1, 0)))                  // cut short
        assertNull(XrWire.decode(bytes(0x81, 0, 1)))                  // Selkie's own kind, sent back
        assertNull(XrWire.decode(bytes(4, 0, 1, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 2, 3, 4))) // half the pixels
        // An eye larger than any headset's is refused before its pixels are counted.
        assertNull(XrWire.decode(bytes(4, 0, 0, 0x20, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)))
        assertNull(XrWire.read(ByteArrayInputStream(bytes(2, 0))))
        assertNull(XrWire.read(ByteArrayInputStream(bytes(0xff, 0xff, 0xff, 0x7f, 3, 0))))
        assertNull(XrWire.read(ByteArrayInputStream(bytes(4, 0, 0, 0, 3, 0))))
        assertArrayEquals(bytes(3, 0), XrWire.read(ByteArrayInputStream(bytes(2, 0, 0, 0, 3, 0, 9))))
    }

    @Test fun `messages to the container are written as droidc reads them`() {
        assertArrayEquals(bytes(13, 0, 0, 0, 0x81, 0, 1, 0, 0, 0, 4, 0, 0, 0, 2, 0, 0), XrWire.system(true, "", 1024, 512))
        assertArrayEquals(bytes(15, 0, 0, 0, 0x81, 0, 0, 2, 0) + "no".toByteArray() + bytes(0, 0, 0, 0, 0, 0, 0, 0), XrWire.system(false, "no", 0, 0))
        assertArrayEquals(bytes(9, 0, 0, 0, 0x82, 0, 4, 4, 0) + "stop".toByteArray(), XrWire.state(XrWire.Target.Exit, "stop"))
        assertArrayEquals(bytes(5, 0, 0, 0, 0x82, 0, 3, 0, 0), XrWire.state(XrWire.Target.Focused))

        val view = XrView(true, XrPose(0f, 1.5f, 0f, 0f, 0f, 0f, 1f),
            XrEye(XrPose(-0.03f, 1.5f, 0f, 0f, 0f, 0f, 1f), -0.8f, 0.8f, 0.7f, -0.7f),
            XrEye(XrPose(0.03f, 1.5f, 0f, 0f, 0f, 0f, 1f), -0.8f, 0.8f, 0.7f, -0.7f))
        val f = ByteBuffer.wrap(XrWire.frame(5_000_000_000, 11_111_111, render = true, view)).order(ByteOrder.LITTLE_ENDIAN)
        // length, kind, time, period, render, tracked, head (7 floats), then per eye a pose and four angles.
        assertEquals(2 + 8 + 8 + 2 + 28 + 2 * (28 + 16), f.int)
        assertEquals(0x83, f.short.toInt())
        assertEquals(listOf(5_000_000_000, 11_111_111L), listOf(f.long, f.long))
        assertEquals(listOf<Byte>(1, 1), listOf(f.get(), f.get()))
        assertEquals(listOf(0f, 1.5f, 0f, 0f, 0f, 0f, 1f), List(7) { f.float })
        assertEquals(listOf(-0.03f, 1.5f, 0f, 0f, 0f, 0f, 1f, -0.8f, 0.8f, 0.7f, -0.7f), List(11) { f.float })
        assertEquals(0.03f, f.float)
        assertEquals(40, f.remaining())
    }

    @Test fun `an app is checked before it is given the view`() {
        assertNull(XrNeeds.refusal(hello(), headset = true, busy = false))
        assertNull(XrNeeds.refusal(hello(flags = XrWire.HEADLESS), headset = true, busy = false))
        assertEquals("This device isn't a headset.", XrNeeds.refusal(hello(), headset = false, busy = false))
        assertTrue(XrNeeds.refusal(hello(), headset = true, busy = true)!!.startsWith("Another app already has the headset"))
        assertNull(XrNeeds.refusal(hello(flags = XrWire.VULKAN), headset = true, busy = false))
        assertTrue(XrNeeds.describe(hello(flags = XrWire.VULKAN)).contains("graphics: Vulkan"))
        assertTrue(XrNeeds.refusal(hello(flags = 0), headset = true, busy = false)!!.contains("OpenGL"))
        assertTrue(XrNeeds.refusal(hello(version = 2), headset = true, busy = false)!!.contains("different version"))
    }

    @Test fun `an app's own words are shown as text only`() {
        assertEquals("Steam VR", XrNeeds.name(hello(app = " Steam\u0007 VR\n")))
        assertEquals("An OpenXR app", XrNeeds.name(hello(app = "\u0000")))
        assertEquals(40, XrNeeds.name(hello(app = "x".repeat(200))).length)
        val lines = XrNeeds.describe(XrWire.FromGuest.Hello(1, "cube", "Godot\u001b[31m", 2, listOf("XR_KHR_opengl_enable", "bad\next")))
        assertEquals(listOf("app: cube (engine: Godot[31m)", "link version: 1", "graphics: OpenGL", "extensions: XR_KHR_opengl_enable badext"), lines)
    }

    @Test fun `a running app is told where the person put it`() {
        val r = XrImmersive.Running("cube", since = 0, passthrough = false)
        assertEquals(XrWire.Target.Focused, r.target)
        assertEquals(XrWire.Target.Visible, r.copy(controls = true).target)
        assertEquals(XrWire.Target.Hidden, r.copy(hidden = true).target)
        assertEquals(XrWire.Target.Hidden, r.copy(hidden = true, controls = true).target)
        assertEquals(12, r.minutes(12 * 60_000 + 59_000))
        assertEquals(0, r.minutes(-5))
    }
}
