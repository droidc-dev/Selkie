package io.github.keplersj.selkie.platform

import android.view.KeyEvent
import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GamepadsTest {
    @Test fun buttons_follow_the_pc_layout() {
        assertEquals(0x130, Gamepads.button(KeyEvent.KEYCODE_BUTTON_A))
        assertEquals(0x134, Gamepads.button(KeyEvent.KEYCODE_BUTTON_Y))
        assertEquals(0x13e, Gamepads.button(KeyEvent.KEYCODE_BUTTON_THUMBR))
        assertNull(Gamepads.button(KeyEvent.KEYCODE_A))
        assertEquals(Gamepads.ABS_HAT0Y to -1, Gamepads.hatKey(KeyEvent.KEYCODE_DPAD_UP))
        assertNull(Gamepads.hatKey(KeyEvent.KEYCODE_ENTER))
    }

    @Test fun axes_are_scaled_to_what_linux_games_expect() {
        val android = mapOf(MotionEvent.AXIS_X to -1f, MotionEvent.AXIS_Y to 0.5f, MotionEvent.AXIS_RZ to 2f,
            MotionEvent.AXIS_GAS to 1f, MotionEvent.AXIS_LTRIGGER to 0.5f, MotionEvent.AXIS_HAT_X to -1f)
        val linux = Gamepads.axes { android[it] ?: 0f }
        assertEquals(-32767, linux[Gamepads.ABS_X])
        assertEquals(16384, linux[Gamepads.ABS_Y])
        assertEquals(0, linux[Gamepads.ABS_RX])
        assertEquals(32767, linux[Gamepads.ABS_RY])
        assertEquals(128, linux[Gamepads.ABS_Z])
        assertEquals(255, linux[Gamepads.ABS_RZ])
        assertEquals(-1, linux[Gamepads.ABS_HAT0X])
        assertEquals(0, linux[Gamepads.ABS_HAT0Y])
    }

    @Test fun a_controller_is_announced_once_and_only_changes_are_written() {
        val lines = Gamepads.Lines()
        assertEquals(emptyList<String>(), lines.key(7, 0x130, true))
        assertEquals("add 7 045e 028e Xbox Wireless Controller (Selkie)", lines.add(7, 0x045e, 0x028e, "Xbox Wireless\nController"))
        assertNull(lines.add(7, 0x045e, 0x028e, "Xbox Wireless Controller"))
        // The device root made for it comes back from Android as a controller: never passed on.
        assertNull(lines.add(9, 0x045e, 0x028e, "Xbox Wireless Controller (Selkie)"))
        assertEquals(setOf(7), lines.ids)
        assertEquals(listOf("key 7 304 1", "syn 7"), lines.key(7, 0x130, true))
        val moved = mapOf(Gamepads.ABS_X to 100, Gamepads.ABS_Y to 0)
        assertEquals(listOf("abs 7 0 100", "syn 7"), lines.axes(7, moved))
        assertEquals(emptyList<String>(), lines.axes(7, moved))
        assertEquals(listOf("abs 7 0 0", "syn 7"), lines.axes(7, mapOf(Gamepads.ABS_X to 0, Gamepads.ABS_Y to 0)))
        assertEquals("remove 7", lines.remove(7))
        assertNull(lines.remove(7))
        assertEquals("Game controller (Selkie)", Gamepads.name(null))
    }

    @Test fun without_root_input_is_written_as_input_events() {
        val token = ByteArray(16) { it.toByte() }
        // What droidc's padshim reads (its own test has this same line).
        assertEquals("selkie-pad 1 7 045e 028e 000102030405060708090a0b0c0d0e0f Xbox Wireless Controller (Selkie)\n",
            Gamepads.placeholder(7, 0x045e, 0x028e, token, "Xbox Wireless Controller (Selkie)"))
        val (id, bytes) = Gamepads.event("key 7 304 1", micros = 2_000_003)!!
        assertEquals(7, id)
        assertEquals(listOf<Byte>(2, 0, 0, 0, 0, 0, 0, 0, 3, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0x30, 1, 1, 0, 0, 0), bytes.toList())
        assertEquals(listOf<Byte>(3, 0, 0, 0, -1, -1, -1, -1), Gamepads.event("abs 7 0 -1")!!.second.drop(16))
        assertEquals(List(24) { 0.toByte() }, Gamepads.event("syn 7")!!.second.toList())
        assertNull(Gamepads.event("add 7 045e 028e Pad"))
        assertNull(Gamepads.event("remove 7"))
    }

    @Test fun without_root_a_program_s_rumble_is_followed() {
        val hello = Gamepads.record(ByteArray(16) { it.toByte() } + Gamepads.event(Gamepads.HELLO, 1, 7).drop(16))!!
        assertEquals(Gamepads.HELLO, hello.type)
        assertEquals(7, hello.value)
        assertEquals(15, hello.head[15].toInt())
        assertNull(Gamepads.record(ByteArray(23)))
        fun r(type: Int, code: Int, value: Int) = Gamepads.record(Gamepads.event(type, code, value))!!
        val effects = Gamepads.Effects(7)
        // Played before it was uploaded: nothing to play.
        assertEquals(Gamepads.Reply.Stop(7), effects.take(r(Gamepads.EV_FF, 0, 1)))
        // padshim's own test sends this value for strong 0xffff, weak 0x8000, 250 ms.
        assertNull(effects.take(r(Gamepads.UPLOAD, 0, 0x00fa80ff)))
        assertEquals(Gamepads.Reply.Rumble(7, 65535, 0x8080, 250), effects.take(r(Gamepads.EV_FF, 0, 1)))
        assertEquals(Gamepads.Reply.Stop(7), effects.take(r(Gamepads.EV_FF, 0, 0)))
        assertNull(effects.take(r(Gamepads.ERASE, 0, 0)))
        assertEquals(Gamepads.Reply.Stop(7), effects.take(r(Gamepads.EV_FF, 0, 1)))
        assertNull(effects.take(r(0x01, 304, 1)))
    }

    @Test fun the_engine_s_replies_are_read() {
        assertEquals(Gamepads.Reply.Ready(7, "event12"), Gamepads.reply("ready 7 event12\n"))
        assertEquals(Gamepads.Reply.Failed(7, "too many controllers"), Gamepads.reply("failed 7 too many controllers"))
        assertEquals(Gamepads.Reply.Rumble(7, 40000, 1000, 250), Gamepads.reply("rumble 7 40000 1000 250"))
        assertEquals(Gamepads.Reply.Stop(7), Gamepads.reply("stop 7"))
        for (bad in listOf("", "rumble 7 1 2", "rumble 7 70000 0 1", "rumble x 1 2 3", "stop", "ready 7", "hello 7 x"))
            assertNull(bad, Gamepads.reply(bad))
        assertEquals(255, Gamepads.amplitude(65535, 0))
        assertEquals(1, Gamepads.amplitude(0, 100))
        assertNull(Gamepads.amplitude(0, 0))
        assertEquals(5_000L, Gamepads.duration(0))
        assertEquals(250L, Gamepads.duration(250))
    }
}
