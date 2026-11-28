package io.github.keplersj.selkie.link

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SensorsTest {
    @Test
    fun orientationFollowsGravity() {
        assertEquals("normal", Orientation.of(0f, 9.8f, 0))
        assertEquals("bottom-up", Orientation.of(0f, -9.8f, 0))
        assertEquals("right-up", Orientation.of(9.8f, 0f, 0))
        assertEquals("left-up", Orientation.of(-9.8f, 0f, 0))
    }

    @Test
    fun orientationIsAgainstTheScreenAsShown() {
        // Turned a quarter anticlockwise, Android shows the picture turned too: upright to the guest.
        assertEquals("normal", Orientation.of(9.8f, 0f, 1))
        assertEquals("normal", Orientation.of(0f, -9.8f, 2))
        assertEquals("normal", Orientation.of(-9.8f, 0f, 3))
        assertEquals("left-up", Orientation.of(0f, 9.8f, 1))
    }

    @Test
    fun flatKeepsTheLastAnswer() {
        assertNull(Orientation.of(1f, 2f, 0))
    }

    @Test
    fun readingLinesCarryOnlyWhatChanged() {
        assertEquals("""{"kind":"sensors","light":42.0}""", SensorReading(light = 42.0).toLine())
        assertEquals(
            """{"kind":"sensors","has_accelerometer":true,"orientation":"normal","has_light":false,"has_proximity":true,"proximity_near":false}""",
            SensorReading(true, "normal", false, null, true, false).toLine(),
        )
    }

    @Test
    fun wantedParses() {
        val body = Json.parseToJsonElement("""{"kind":"sensors-wanted","accelerometer":true,"light":false}""").jsonObject
        assertEquals(SensorsWanted(accelerometer = true), SensorsWanted.parse(body))
        assertEquals(SensorsWanted(true, true, false), SensorsWanted(accelerometer = true) or SensorsWanted(light = true))
    }
}
