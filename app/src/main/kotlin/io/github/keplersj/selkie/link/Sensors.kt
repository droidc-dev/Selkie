package io.github.keplersj.selkie.link

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.view.Display
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.math.abs

/**
 * Android's accelerometer, light and proximity sensors, as `droidc host-link` takes them in a `sensors`
 * line: the guest sees them as iio-sensor-proxy, so GNOME can turn the screen, dim it to the room, and
 * blank it against a cheek. Only the fields that changed need be in a line.
 */
data class SensorReading(
    val hasAccelerometer: Boolean? = null,
    /** `normal`, `bottom-up`, `left-up`, `right-up` or `undefined`, relative to the screen as Android shows it. */
    val orientation: String? = null,
    val hasLight: Boolean? = null,
    /** Lux. */
    val light: Double? = null,
    val hasProximity: Boolean? = null,
    val proximityNear: Boolean? = null,
) {
    fun toLine(): String = buildJsonObject {
        put("kind", "sensors")
        hasAccelerometer?.let { put("has_accelerometer", it) }
        orientation?.let { put("orientation", it) }
        hasLight?.let { put("has_light", it) }
        light?.let { put("light", it) }
        hasProximity?.let { put("has_proximity", it) }
        proximityNear?.let { put("proximity_near", it) }
    }.toString()
}

/** The sensors the guest reads, from a `sensors-wanted` line. */
data class SensorsWanted(
    val accelerometer: Boolean = false,
    val light: Boolean = false,
    val proximity: Boolean = false,
) {
    infix fun or(o: SensorsWanted) =
        SensorsWanted(accelerometer || o.accelerometer, light || o.light, proximity || o.proximity)

    companion object {
        fun parse(body: JsonObject) = SensorsWanted(
            accelerometer = body.flag("accelerometer"),
            light = body.flag("light"),
            proximity = body.flag("proximity"),
        )

        private fun JsonObject.flag(name: String) = this[name]?.jsonPrimitive?.booleanOrNull == true
    }
}

object Orientation {
    // Quarter turns anticlockwise from upright, as Surface.ROTATION_* counts them.
    private const val NORMAL = 0
    private const val RIGHT_UP = 1
    private const val BOTTOM_UP = 2
    private const val LEFT_UP = 3
    private val NAMES = listOf("normal", "right-up", "bottom-up", "left-up")

    /**
     * Which edge of the screen as shown is up, from gravity along the device's x and y axes (m/s²) and
     * the display's rotation in quarter turns (`Surface.ROTATION_*`). Android already turns Selkie's
     * picture, so the guest is told how the device sits against that picture, or it would turn it twice.
     * Returns null while the device lies too flat to tell, so the last answer stands.
     */
    fun of(x: Float, y: Float, rotation: Int): String? {
        // iio-sensor-proxy waits for a clear tilt too; below about 30° from flat it keeps what it had.
        if (maxOf(abs(x), abs(y)) < SensorManager.GRAVITY_EARTH / 2) return null
        // A positive reading on an axis means that end points up.
        val device = when {
            abs(y) >= abs(x) -> if (y > 0) NORMAL else BOTTOM_UP
            else -> if (x > 0) RIGHT_UP else LEFT_UP
        }
        return NAMES[Math.floorMod(device - rotation, NAMES.size)]
    }
}

/**
 * Listens to the sensors [want] names and sends [onChange] each change as a `sensors` line. Nothing is
 * listened to until the guest claims a sensor, so an idle desktop costs no battery.
 */
class SensorWatcher(context: Context, private val onChange: (String) -> Unit) : SensorEventListener {
    private val sm = context.getSystemService(SensorManager::class.java)
    private val displays = context.getSystemService(DisplayManager::class.java)
    private val accelerometer = sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val lightSensor = sm?.getDefaultSensor(Sensor.TYPE_LIGHT)
    private val proximity = sm?.getDefaultSensor(Sensor.TYPE_PROXIMITY)
    private var wanted = SensorsWanted()
    /** Each container's guest claims its own; Android listens for any of them. */
    private val byContainer = mutableMapOf<String, SensorsWanted>()
    @Volatile private var orientation: String? = null
    @Volatile private var lux: Double? = null
    @Volatile private var near: Boolean? = null

    /** What the device has, for a link that just came up, with the last readings of what is listened to. */
    val current: String
        get() = SensorReading(
            hasAccelerometer = accelerometer != null,
            orientation = orientation,
            hasLight = lightSensor != null,
            light = lux,
            hasProximity = proximity != null,
            proximityNear = near,
        ).toLine()

    /** What [container]'s guest now reads; an empty claim drops it. */
    @Synchronized
    fun want(container: String, claim: SensorsWanted) {
        if (claim == SensorsWanted()) byContainer.remove(container) else byContainer[container] = claim
        val w = byContainer.values.fold(SensorsWanted()) { a, b -> a or b }
        val sm = sm ?: return
        fun toggle(sensor: Sensor?, was: Boolean, now: Boolean) {
            if (sensor == null || was == now) return
            if (now) sm.registerListener(this, sensor, SensorManager.SENSOR_DELAY_NORMAL)
            else sm.unregisterListener(this, sensor)
        }
        toggle(accelerometer, wanted.accelerometer, w.accelerometer)
        toggle(lightSensor, wanted.light, w.light)
        toggle(proximity, wanted.proximity, w.proximity)
        wanted = w
    }

    @Synchronized
    fun stop() {
        sm?.unregisterListener(this)
        wanted = SensorsWanted()
        byContainer.clear()
        orientation = null; lux = null; near = null
    }

    override fun onSensorChanged(e: SensorEvent) {
        when (e.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> {
                val rotation = displays?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: 0
                val o = Orientation.of(e.values[0], e.values[1], rotation) ?: return
                if (o != orientation) { orientation = o; onChange(SensorReading(orientation = o).toLine()) }
            }
            Sensor.TYPE_LIGHT -> {
                val l = e.values[0].toDouble()
                // GNOME only dims in steps, and a light sensor reports every flicker.
                if (lux.let { it == null || abs(l - it) >= maxOf(1.0, it * LIGHT_STEP) }) {
                    lux = l; onChange(SensorReading(light = l).toLine())
                }
            }
            Sensor.TYPE_PROXIMITY -> {
                val n = e.values[0] < e.sensor.maximumRange
                if (n != near) { near = n; onChange(SensorReading(proximityNear = n).toLine()) }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit

    private companion object {
        /** A change in light smaller than this share of the last reading isn't sent. */
        const val LIGHT_STEP = 0.1
    }
}
