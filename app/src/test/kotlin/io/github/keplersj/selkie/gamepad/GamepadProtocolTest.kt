package io.github.keplersj.selkie.gamepad

import android.view.KeyEvent
import android.view.MotionEvent
import io.github.keplersj.selkie.gamepad.GamepadProtocol.Event
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GamepadProtocolTest {
    @Test fun theDescriptionIsWhatProotParses() {
        val text = GamepadProtocol.description("selkie-10123-pad-0", "pad\none", rumble = true)
        assertEquals(
            """
            selkie-evdev 1
            socket selkie-10123-pad-0
            name Microsoft X-Box 360 pad
            uniq pad one
            id 3 45e 28e 114
            key 304 305 307 308 310 311 314 315 316 317 318
            abs 0 -32768 32767 16 128 0 0
            abs 1 -32768 32767 16 128 0 0
            abs 3 -32768 32767 16 128 0 0
            abs 4 -32768 32767 16 128 0 0
            abs 2 0 255 0 0 0 0
            abs 5 0 255 0 0 0 0
            abs 16 -1 1 0 0 0 0
            abs 17 -1 1 0 0 0 0
            ff 80
            """.trimIndent() + "\n",
            text,
        )
        val silent = GamepadProtocol.description("s", "", rumble = false)
        assertTrue(silent.lines().none { it.startsWith("ff ") || it.startsWith("uniq ") })
    }

    @Test fun eventsHaveTheKernelsLayout() {
        val bytes = GamepadProtocol.encode(listOf(Event(1, 0x130, 1), Event(3, 1, -32767)), micros = 5_000_007)
        assertEquals(48, bytes.size)
        // seconds = 5, microseconds = 7, little-endian 64-bit each; then type, code, value.
        assertEquals(listOf(5, 0, 0, 0, 0, 0, 0, 0, 7, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0x30, 1, 1, 0, 0, 0),
            bytes.take(24).map { it.toInt() and 0xff })
        assertEquals(Event(1, 0x130, 1), GamepadProtocol.decode(bytes))
        assertEquals(Event(3, 1, -32767), GamepadProtocol.decode(bytes, 24))
    }

    @Test fun androidAxesBecomeXpadRanges() {
        assertEquals(32767, GamepadProtocol.stick(1f))
        assertEquals(-32767, GamepadProtocol.stick(-1.5f))
        assertEquals(0, GamepadProtocol.stick(0f))
        assertEquals(255, GamepadProtocol.trigger(1f))
        assertEquals(0, GamepadProtocol.trigger(-0.2f))
        assertEquals(128, GamepadProtocol.trigger(0.5f))
        assertEquals(listOf(-1, 0, 0, 1), listOf(-1f, -0.2f, 0.4f, 1f).map(GamepadProtocol::hat))
    }

    @Test fun onlyChangesAreSentAndANewReaderCatchesUp() {
        val pad = PadState()
        assertEquals(emptyList<Event>(), pad.current())
        assertEquals(listOf(Event(1, 0x130, 1), Event(0, 0, 0)), pad.button(0x130, true))
        assertEquals(emptyList<Event>(), pad.button(0x130, true))
        assertEquals(emptyList<Event>(), pad.button(0x131, false))
        assertEquals(listOf(Event(3, 0, 100), Event(3, 5, 255), Event(0, 0, 0)), pad.axes(mapOf(5 to 255, 0 to 100, 1 to 0)))
        assertEquals(listOf(Event(3, 0, 90), Event(0, 0, 0)), pad.axes(mapOf(5 to 255, 0 to 90, 1 to 0)))
        assertEquals(emptyList<Event>(), pad.axes(mapOf(5 to 255, 0 to 90)))
        assertEquals(listOf(Event(1, 0x130, 1), Event(3, 0, 90), Event(3, 5, 255), Event(0, 0, 0)), pad.current())
        assertEquals(listOf(Event(1, 0x130, 0), Event(3, 0, 0), Event(3, 5, 0), Event(0, 0, 0)), pad.release())
        assertEquals(emptyList<Event>(), pad.release())
        assertEquals(emptyList<Event>(), pad.current())
        // A reader that missed events is told everything, at rest or not.
        pad.button(0x131, true)
        assertEquals(listOf(Event(1, 0x130, 0), Event(1, 0x131, 1), Event(3, 0, 0), Event(3, 5, 0), Event(0, 0, 0)), pad.everything())
        assertEquals(emptyList<Event>(), PadState().everything())
    }

    @Test fun androidButtonsAreTheXboxPadsButtons() {
        assertEquals(listOf(0x130, 0x131, 0x133, 0x134, 0x136, 0x137, 0x13d, 0x13e, 0x13b, 0x13a, 0x13c),
            listOf(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y,
                KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_THUMBL,
                KeyEvent.KEYCODE_BUTTON_THUMBR, KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_BUTTON_SELECT,
                KeyEvent.KEYCODE_BUTTON_MODE).map(GamepadMap::button))
        assertNull(GamepadMap.button(KeyEvent.KEYCODE_A))
        assertNull(GamepadMap.button(KeyEvent.KEYCODE_BUTTON_L2))
        assertEquals(16 to -1, GamepadMap.keyAxis(KeyEvent.KEYCODE_DPAD_LEFT, true))
        assertEquals(16 to 0, GamepadMap.keyAxis(KeyEvent.KEYCODE_DPAD_RIGHT, false))
        assertEquals(17 to -1, GamepadMap.keyAxis(KeyEvent.KEYCODE_DPAD_UP, true))
        assertEquals(17 to 1, GamepadMap.keyAxis(KeyEvent.KEYCODE_DPAD_DOWN, true))
        assertEquals(2 to 255, GamepadMap.keyAxis(KeyEvent.KEYCODE_BUTTON_L2, true))
        assertEquals(5 to 0, GamepadMap.keyAxis(KeyEvent.KEYCODE_BUTTON_R2, false))
        assertNull(GamepadMap.keyAxis(KeyEvent.KEYCODE_BUTTON_A, true))
    }

    @Test fun theMapsOwnAxisNumbersAreAndroids() {
        assertEquals(listOf(MotionEvent.AXIS_X, MotionEvent.AXIS_Y, MotionEvent.AXIS_Z, MotionEvent.AXIS_RX, MotionEvent.AXIS_RY,
            MotionEvent.AXIS_RZ, MotionEvent.AXIS_HAT_X, MotionEvent.AXIS_HAT_Y, MotionEvent.AXIS_LTRIGGER,
            MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_GAS, MotionEvent.AXIS_BRAKE),
            listOf(GamepadMap.AXIS_X, GamepadMap.AXIS_Y, GamepadMap.AXIS_Z, GamepadMap.AXIS_RX, GamepadMap.AXIS_RY,
                GamepadMap.AXIS_RZ, GamepadMap.AXIS_HAT_X, GamepadMap.AXIS_HAT_Y, GamepadMap.AXIS_LTRIGGER,
                GamepadMap.AXIS_RTRIGGER, GamepadMap.AXIS_GAS, GamepadMap.AXIS_BRAKE))
    }

    @Test fun aControllerAndroidKnowsHasItsRightStickOnZAndNamedTriggers() {
        val layout = GamepadMap.layout(setOf(MotionEvent.AXIS_X, MotionEvent.AXIS_Y, MotionEvent.AXIS_Z, MotionEvent.AXIS_RZ,
            MotionEvent.AXIS_BRAKE, MotionEvent.AXIS_GAS, MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_RTRIGGER,
            MotionEvent.AXIS_HAT_X, MotionEvent.AXIS_HAT_Y))
        assertTrue(layout.analogTriggers)
        val values = mapOf(MotionEvent.AXIS_X to -1f, MotionEvent.AXIS_Y to 0.5f, MotionEvent.AXIS_Z to 1f,
            MotionEvent.AXIS_RZ to -0.25f, MotionEvent.AXIS_BRAKE to 1f, MotionEvent.AXIS_RTRIGGER to 0.5f,
            MotionEvent.AXIS_HAT_X to 1f, MotionEvent.AXIS_HAT_Y to -1f)
        assertEquals(mapOf(0 to -32767, 1 to 16384, 3 to 32767, 4 to -8192, 2 to 255, 5 to 128, 16 to 1, 17 to -1),
            GamepadMap.axes(layout) { values[it] ?: 0f })
    }

    @Test fun aControllerWithRawAxesHasItsRightStickOnRxAndTriggersOnZ() {
        val layout = GamepadMap.layout(setOf(MotionEvent.AXIS_X, MotionEvent.AXIS_Y, MotionEvent.AXIS_Z, MotionEvent.AXIS_RX,
            MotionEvent.AXIS_RY, MotionEvent.AXIS_RZ))
        val values = mapOf(MotionEvent.AXIS_RX to 1f, MotionEvent.AXIS_RY to -1f, MotionEvent.AXIS_Z to -1f, MotionEvent.AXIS_RZ to 1f)
        val out = GamepadMap.axes(layout) { values[it] ?: 0f }
        assertEquals(32767, out[3]); assertEquals(-32767, out[4]); assertEquals(0, out[2]); assertEquals(255, out[5])
    }

    @Test fun aControllerWithoutTriggerAxesLeavesThemToItsButtons() {
        val layout = GamepadMap.layout(setOf(MotionEvent.AXIS_X, MotionEvent.AXIS_Y, MotionEvent.AXIS_Z, MotionEvent.AXIS_RZ))
        assertFalse(layout.analogTriggers)
        val out = GamepadMap.axes(layout) { 0f }
        assertFalse(2 in out); assertFalse(5 in out)
    }

    @Test fun anUploadedEffectPlaysWhenStartedAndStopsWhenAsked() {
        val effects = RumbleEffects()
        val upload = Event(GamepadProtocol.EVDEV_UPLOAD, 0, (0xc000 shl 16) or 0x4000)
        assertNull(effects.handle(upload))
        assertNull(effects.handle(Event(GamepadProtocol.EVDEV_LENGTH, 0, 250)))
        assertNull("an effect nobody uploaded", effects.handle(Event(GamepadProtocol.EV_FF, 3, 1)))
        assertEquals(RumbleEffects.Rumble(0xc000, 0x4000, 250), effects.handle(Event(GamepadProtocol.EV_FF, 0, 1)))
        assertNull("another effect's stop", effects.handle(Event(GamepadProtocol.EV_FF, 1, 0)))
        assertTrue(effects.handle(Event(GamepadProtocol.EV_FF, 0, 0))!!.silent)
        assertNull(effects.handle(Event(GamepadProtocol.EV_FF, 0, 0)))
    }

    @Test fun changingOrErasingAPlayingEffectIsFeltAtOnce() {
        // SDL stops a rumble by uploading the same effect with zero magnitudes.
        val effects = RumbleEffects()
        effects.handle(Event(GamepadProtocol.EVDEV_UPLOAD, 0, (0xffff shl 16) or 0xffff))
        effects.handle(Event(GamepadProtocol.EVDEV_LENGTH, 0, 0xffff))
        assertEquals(RumbleEffects.Rumble(0xffff, 0xffff, 0xffff), effects.handle(Event(GamepadProtocol.EV_FF, 0, 1)))
        assertTrue(effects.handle(Event(GamepadProtocol.EVDEV_UPLOAD, 0, 0))!!.silent)
        assertEquals(RumbleEffects.Rumble(0x8000, 0, 0xffff), effects.handle(Event(GamepadProtocol.EVDEV_UPLOAD, 0, 0x8000 shl 16)))
        assertTrue(effects.handle(Event(GamepadProtocol.EVDEV_ERASE, 0, 0))!!.silent)
        assertNull(effects.handle(Event(GamepadProtocol.EV_FF, 0, 1)))
    }

    @Test fun gainScalesWhatIsPlayingAndAClosedDeviceGoesQuiet() {
        val effects = RumbleEffects()
        assertNull(effects.close())
        effects.handle(Event(GamepadProtocol.EVDEV_UPLOAD, 2, (0x8000 shl 16) or 0x4000))
        assertEquals(RumbleEffects.Rumble(0x8000, 0x4000, 0), effects.handle(Event(GamepadProtocol.EV_FF, 2, 1)))
        assertEquals(RumbleEffects.Rumble(0x4000, 0x2000, 0),
            effects.handle(Event(GamepadProtocol.EV_FF, GamepadProtocol.FF_GAIN, 0x8000)))
        assertTrue(effects.close()!!.silent)
        assertNull(effects.close())
    }
}
