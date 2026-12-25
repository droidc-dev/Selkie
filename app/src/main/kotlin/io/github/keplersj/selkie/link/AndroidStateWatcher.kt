package io.github.keplersj.selkie.link

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.database.ContentObserver
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock
import android.provider.Settings
import android.view.Display
import androidx.core.content.ContextCompat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executor

/**
 * Keeps each running container's `/run/android` ([AndroidStateTree]) showing Android's state: it reads
 * everything again shortly after anything Android reports as changed, and once a minute for what
 * Android doesn't report (free storage, the time until the battery is full). Values that need a
 * permission are read only for what [access] returns; the rest are [AndroidState.refused].
 */
class AndroidStateWatcher(
    private val context: Context,
    /** What the person allowed and Android granted ([StateAccess.active]); read at every write. */
    private val access: () -> Set<AndroidState.Access> = { emptySet() },
    private val trees: () -> List<AndroidStateTree>,
    /** Files from outside this watcher (Android's notifications); read at every write. */
    private val extra: () -> Map<String, String> = { emptyMap() },
) {
    private var thread: HandlerThread? = null
    private var handler: Handler? = null

    @Volatile private var battery: Intent? = null
    @Volatile private var docked = false
    @Volatile private var caps: NetworkCapabilities? = null
    /** The sensors' latest readings, by file; a sensor the device has starts as `unknown`. */
    private val sensors = java.util.concurrent.ConcurrentHashMap<String, String>()
    @Volatile private var hingeAngle: Float? = null
    /** Selkie's windows are in a screen recording; null where Android doesn't say. */
    @Volatile private var recording: Boolean? = null
    private var recordingCallback: java.util.function.Consumer<Int>? = null
    private var hasHinge = false
    private var gravity: FloatArray? = null
    private var magnetic: FloatArray? = null

    private val refresh = Runnable { write() }
    private val tick = object : Runnable {
        override fun run() {
            write()
            handler?.postDelayed(this, PERIOD_MS)
        }
    }

    /** Looks for what containers wrote, often enough for a slider; only while a tree has a writable file. */
    private val writes = object : Runnable {
        override fun run() {
            val trees = trees().filter { it.writable.isNotEmpty() }
            var acted = false
            for (tree in trees) for ((name, text) in tree.takeWrites()) {
                AndroidState.parseWrite(name, text)?.let { apply(it); acted = true }
            }
            if (acted) changed()
            if (trees.isNotEmpty()) handler?.postDelayed(this, WRITES_MS) else polling = false
        }
    }
    @Volatile private var polling = false

    /** Starts looking for writes, after a tree's [AndroidStateTree.writable] was set. */
    fun watchWrites() {
        val h = handler ?: return
        if (polling) return
        polling = true
        h.post(writes)
    }

    private fun apply(write: AndroidState.Write) {
        runCatching {
            when (write) {
                is AndroidState.Write.Brightness -> if (Settings.System.canWrite(context)) {
                    // A level means nothing while Android sets the backlight itself, so that goes off, as it
                    // does when Android's own slider is moved on older versions.
                    Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE,
                        Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
                    Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, write.level)
                }
                is AndroidState.Write.Timeout -> if (Settings.System.canWrite(context))
                    Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT, write.seconds * 1000)
                is AndroidState.Write.Volume -> context.getSystemService(AudioManager::class.java)?.let { am ->
                    am.setStreamVolume(AudioManager.STREAM_MUSIC,
                        AndroidState.volumeSteps(write.percent, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)), 0)
                }
                is AndroidState.Write.DoNotDisturb -> context.getSystemService(android.app.NotificationManager::class.java)
                    ?.takeIf { it.isNotificationPolicyAccessGranted }?.setInterruptionFilter(write.filter)
                is AndroidState.Write.Vibrate -> context.getSystemService(android.os.Vibrator::class.java)
                    ?.vibrate(android.os.VibrationEffect.createOneShot(write.ms.toLong(), android.os.VibrationEffect.DEFAULT_AMPLITUDE))
            }
        }
    }

    /** Reads again soon; several changes at once (a dock: power, display, audio) make one write. */
    private fun changed() {
        val h = handler ?: return
        h.removeCallbacks(refresh)
        h.postDelayed(refresh, SETTLE_MS)
    }

    /** For a container whose services just started: its tree is filled without waiting for a change. */
    fun refreshNow() {
        handler?.post(refresh)
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_BATTERY_CHANGED -> battery = i
                Intent.ACTION_DOCK_EVENT -> docked = isDocked(i)
            }
            changed()
        }
    }

    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, c: NetworkCapabilities) { caps = c; changed() }
        override fun onLost(network: Network) { caps = null; changed() }
    }

    private val displays = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = changed()
        override fun onDisplayRemoved(displayId: Int) = changed()
        override fun onDisplayChanged(displayId: Int) = changed()
    }

    private val audioDevices = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>?) = changed()
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>?) = changed()
    }

    private var settings: ContentObserver? = null
    private var thermal: PowerManager.OnThermalStatusChangedListener? = null

    private val sensorListener = object : SensorEventListener {
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

        override fun onSensorChanged(e: SensorEvent) {
            val v = e.values
            val entry = when (e.sensor.type) {
                Sensor.TYPE_LIGHT -> AndroidState.light(v[0])
                Sensor.TYPE_PROXIMITY -> AndroidState.proximity(v[0] < e.sensor.maximumRange)
                Sensor.TYPE_PRESSURE -> AndroidState.pressure(v[0])
                Sensor.TYPE_ACCELEROMETER -> { gravity = v.copyOf(3); AndroidState.accelerometer(v[0], v[1], v[2]) }
                Sensor.TYPE_GYROSCOPE -> AndroidState.gyroscope(v[0], v[1], v[2])
                Sensor.TYPE_MAGNETIC_FIELD -> { magnetic = v.copyOf(3); heading() }
                HINGE_ANGLE -> { hingeAngle = v[0]; null }
                else -> null
            }
            if (entry != null) {
                if (sensors.put(entry.first, entry.second) == entry.second) return
            }
            changed()
        }
    }

    /** The compass heading, once both the accelerometer and the magnetometer have reported. */
    private fun heading(): Pair<String, String>? {
        val g = gravity ?: return null
        val m = magnetic ?: return null
        val rotation = FloatArray(9)
        if (!SensorManager.getRotationMatrix(rotation, null, g, m)) return null
        return AndroidState.compass(SensorManager.getOrientation(rotation, FloatArray(3))[0])
    }

    fun start() {
        if (thread != null) return
        val t = HandlerThread("android-state").apply { start() }
        val h = Handler(t.looper)
        thread = t
        handler = h

        if (Build.VERSION.SDK_INT >= 35) runCatching {
            val c = java.util.function.Consumer<Int> { s ->
                recording = s == android.view.WindowManager.SCREEN_RECORDING_STATE_VISIBLE
                changed()
            }
            val now = context.getSystemService(android.view.WindowManager::class.java)
                ?.addScreenRecordingCallback({ r -> h.post(r) }, c) ?: return@runCatching
            recordingCallback = c
            recording = now == android.view.WindowManager.SCREEN_RECORDING_STATE_VISIBLE
        }

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(android.net.wifi.WifiManager.SCAN_RESULTS_AVAILABLE_ACTION)
            // Sent to Selkie only once it holds the Bluetooth permission; harmless before.
            addAction(android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(android.bluetooth.BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_LOCALE_CHANGED)
            addAction(Intent.ACTION_CONFIGURATION_CHANGED)
            addAction(Intent.ACTION_DOCK_EVENT)
            addAction(Intent.ACTION_HEADSET_PLUG)
            addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
            addAction(VOLUME_CHANGED)
        }
        // System broadcasts reach a NOT_EXPORTED receiver; nothing else can send to it.
        runCatching {
            battery = ContextCompat.registerReceiver(context, receiver, filter, null, h, ContextCompat.RECEIVER_NOT_EXPORTED)
        }
        runCatching {
            docked = context.registerReceiver(null, IntentFilter(Intent.ACTION_DOCK_EVENT))?.let(::isDocked) == true
        }
        runCatching {
            context.getSystemService(ConnectivityManager::class.java)?.registerDefaultNetworkCallback(network, h)
        }
        runCatching { context.getSystemService(DisplayManager::class.java)?.registerDisplayListener(displays, h) }
        runCatching { context.getSystemService(AudioManager::class.java)?.registerAudioDeviceCallback(audioDevices, h) }
        val observer = object : ContentObserver(h) {
            override fun onChange(selfChange: Boolean) = changed()
        }
        runCatching {
            context.contentResolver.registerContentObserver(
                Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS), false, observer)
            context.contentResolver.registerContentObserver(
                Settings.System.getUriFor(Settings.System.SCREEN_OFF_TIMEOUT), false, observer)
            settings = observer
        }
        val heat = PowerManager.OnThermalStatusChangedListener { changed() }
        runCatching {
            context.getSystemService(PowerManager::class.java)?.addThermalStatusListener(Executor { h.post(it) }, heat)
            thermal = heat
        }
        startSensors(h)
        h.post(tick)
        h.post { syncAccess() }
    }

    // ---------------- what needs a permission ----------------

    @Volatile private var fix: android.location.Location? = null
    /** Whether Android is giving Selkie the place for a container right now. */
    @Volatile var locating = false
        private set
    private var bodySensing = false
    private var callListening: Any? = null
    @Volatile private var callState: Int? = null

    /** The contacts and calendar files as last read, while their access is allowed. */
    @Volatile private var contactsText: String? = null
    @Volatile private var calendarText: String? = null
    @Volatile private var calendarReadAt = 0L
    private var contactsObserver: ContentObserver? = null
    private var calendarObserver: ContentObserver? = null

    private fun observer(h: Handler, reload: () -> Unit) = object : ContentObserver(h) {
        override fun onChange(selfChange: Boolean) {
            // A sync changes many rows at once: read once it has settled.
            h.removeCallbacksAndMessages(this)
            h.postDelayed({ reload(); changed() }, this, PROVIDER_SETTLE_MS)
        }
    }

    private fun readContacts() {
        contactsText = runCatching {
            val d = android.provider.ContactsContract.Data.CONTENT_URI
            val phone = android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE
            val email = android.provider.ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE
            val named = android.provider.ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE
            val byId = LinkedHashMap<Long, Triple<String, MutableList<String>, MutableList<String>>>()
            context.contentResolver.query(d,
                arrayOf(android.provider.ContactsContract.Data.CONTACT_ID, android.provider.ContactsContract.Data.DISPLAY_NAME,
                    android.provider.ContactsContract.Data.MIMETYPE, android.provider.ContactsContract.Data.DATA1),
                "${android.provider.ContactsContract.Data.MIMETYPE} IN (?,?,?)", arrayOf(phone, email, named),
                android.provider.ContactsContract.Data.DISPLAY_NAME)?.use { c ->
                while (c.moveToNext() && byId.size <= AndroidState.MAX_CONTACTS) {
                    val entry = byId.getOrPut(c.getLong(0)) { Triple(c.getString(1).orEmpty(), ArrayList(), ArrayList()) }
                    val value = c.getString(3) ?: continue
                    when (c.getString(2)) { phone -> entry.second.add(value); email -> entry.third.add(value) }
                }
            }
            AndroidState.contacts(byId.values.map { AndroidState.Contact(it.first, it.second, it.third) }).second
        }.getOrNull()
    }

    private fun readCalendar() {
        calendarText = runCatching {
            val from = System.currentTimeMillis()
            val uri = android.provider.CalendarContract.Instances.CONTENT_URI.buildUpon().also {
                android.content.ContentUris.appendId(it, from)
                android.content.ContentUris.appendId(it, from + AndroidState.CALENDAR_DAYS * 86_400_000L)
            }.build()
            val events = ArrayList<AndroidState.Event>()
            context.contentResolver.query(uri,
                arrayOf(android.provider.CalendarContract.Instances.TITLE, android.provider.CalendarContract.Instances.BEGIN,
                    android.provider.CalendarContract.Instances.END, android.provider.CalendarContract.Instances.ALL_DAY,
                    android.provider.CalendarContract.Instances.EVENT_LOCATION),
                null, null, android.provider.CalendarContract.Instances.BEGIN)?.use { c ->
                while (c.moveToNext() && events.size < AndroidState.MAX_EVENTS) {
                    events.add(AndroidState.Event(c.getString(0).orEmpty(), c.getLong(1), c.getLong(2), c.getInt(3) != 0, c.getString(4)))
                }
            }
            AndroidState.calendar(events).second
        }.getOrNull()
        calendarReadAt = SystemClock.elapsedRealtime()
    }

    private val locationListener = android.location.LocationListener { l -> fix = l; changed() }

    /** After the person or Android changed what is allowed: starts and stops what feeds those files. */
    /** Something in [extra] changed: write the files again. */
    fun extraChanged() {
        handler?.post { write() }
    }

    fun accessChanged() {
        handler?.post { syncAccess(); write() }
    }

    /** On the handler thread. Every call here can be refused by Android at any time, so each is guarded. */
    private fun syncAccess() {
        val h = handler ?: return
        val allowed = access()

        val lm = context.getSystemService(android.location.LocationManager::class.java)
        if (AndroidState.Access.Location in allowed && !locating && lm != null) runCatching {
            val provider = when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && lm.hasProvider(android.location.LocationManager.FUSED_PROVIDER) ->
                    android.location.LocationManager.FUSED_PROVIDER
                lm.allProviders.contains(android.location.LocationManager.NETWORK_PROVIDER) -> android.location.LocationManager.NETWORK_PROVIDER
                else -> android.location.LocationManager.PASSIVE_PROVIDER
            }
            fix = lm.getLastKnownLocation(provider)
            lm.requestLocationUpdates(provider, LOCATION_MS, LOCATION_METRES, locationListener, h.looper)
            locating = true
        } else if (AndroidState.Access.Location !in allowed && locating) {
            runCatching { lm?.removeUpdates(locationListener) }
            locating = false
            fix = null
        }

        val sm = context.getSystemService(SensorManager::class.java)
        if (AndroidState.Access.BodySensors in allowed && !bodySensing && sm != null) {
            for (type in listOf(Sensor.TYPE_STEP_COUNTER, Sensor.TYPE_HEART_RATE)) runCatching {
                sm.getDefaultSensor(type)?.let { sm.registerListener(bodyListener, it, SENSOR_PERIOD_US, h) }
            }
            bodySensing = true
        } else if (AndroidState.Access.BodySensors !in allowed && bodySensing) {
            runCatching { sm?.unregisterListener(bodyListener) }
            bodySensing = false
            sensors.remove("sensors/steps"); sensors.remove("sensors/heart_rate")
        }

        if (AndroidState.Access.Contacts in allowed && contactsObserver == null) {
            readContacts()
            contactsObserver = observer(h, ::readContacts).also { o ->
                runCatching { context.contentResolver.registerContentObserver(android.provider.ContactsContract.Contacts.CONTENT_URI, true, o) }
            }
        } else if (AndroidState.Access.Contacts !in allowed && contactsObserver != null) {
            stopObserving()
            contactsText = null
        }
        if (AndroidState.Access.Calendar in allowed && calendarObserver == null) {
            readCalendar()
            calendarObserver = observer(h, ::readCalendar).also { o ->
                runCatching { context.contentResolver.registerContentObserver(android.provider.CalendarContract.CONTENT_URI, true, o) }
            }
        } else if (AndroidState.Access.Calendar !in allowed && calendarObserver != null) {
            stopObserving(calendar = true)
            calendarText = null
        }

        val tm = context.getSystemService(android.telephony.TelephonyManager::class.java)
        if (AndroidState.Access.PhoneStatus in allowed && callListening == null && tm != null) runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val cb = object : android.telephony.TelephonyCallback(), android.telephony.TelephonyCallback.CallStateListener {
                    override fun onCallStateChanged(state: Int) { callState = state; changed() }
                }
                tm.registerTelephonyCallback(Executor { h.post(it) }, cb)
                callListening = cb
            } else {
                @Suppress("DEPRECATION")
                val l = object : android.telephony.PhoneStateListener() {
                    @Deprecated("Deprecated in Java")
                    override fun onCallStateChanged(state: Int, phoneNumber: String?) { callState = state; changed() }
                }
                @Suppress("DEPRECATION")
                tm.listen(l, android.telephony.PhoneStateListener.LISTEN_CALL_STATE)
                callListening = l
            }
        } else if (AndroidState.Access.PhoneStatus !in allowed && callListening != null) {
            stopCallListening(tm)
        }
    }

    private fun stopObserving(calendar: Boolean = false) {
        val o = if (calendar) calendarObserver else contactsObserver
        o?.let { runCatching { context.contentResolver.unregisterContentObserver(it) } }
        if (calendar) calendarObserver = null else contactsObserver = null
    }

    private fun stopCallListening(tm: android.telephony.TelephonyManager?) {
        val l = callListening ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && l is android.telephony.TelephonyCallback) tm?.unregisterTelephonyCallback(l)
            else @Suppress("DEPRECATION") tm?.listen(l as android.telephony.PhoneStateListener, android.telephony.PhoneStateListener.LISTEN_NONE)
        }
        callListening = null
        callState = null
    }

    private val bodyListener = object : SensorEventListener {
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

        override fun onSensorChanged(e: SensorEvent) {
            val entry = when (e.sensor.type) {
                Sensor.TYPE_STEP_COUNTER -> AndroidState.steps(e.values[0])
                Sensor.TYPE_HEART_RATE -> AndroidState.heartRate(e.values[0])
                else -> return
            }
            if (sensors.put(entry.first, entry.second) != entry.second) changed()
        }
    }

    /** The files [allowed] opens, read now. Anything Android won't say is `unknown`. */
    private fun permitted(allowed: Set<AndroidState.Access>): Map<String, String> = buildMap {
        if (AndroidState.Access.Location in allowed) {
            val l = fix
            putAll(AndroidState.location(l?.latitude, l?.longitude, l?.takeIf { it.hasAccuracy() }?.accuracy))
        }
        if (AndroidState.Access.WifiDetails in allowed) {
            @Suppress("DEPRECATION")
            val ssid = runCatching { context.getSystemService(android.net.wifi.WifiManager::class.java)?.connectionInfo?.ssid }.getOrNull()
            put(AndroidState.wifiSsid(ssid).first, AndroidState.wifiSsid(ssid).second)
            // What Android's own last scan heard: Selkie never starts one.
            val wifi = context.getSystemService(android.net.wifi.WifiManager::class.java)
            val heard = runCatching {
                @Suppress("MissingPermission") // WifiDetails is only allowed with precise location granted.
                wifi?.scanResults.orEmpty().map { r ->
                    @Suppress("DEPRECATION")
                    AndroidState.NearbyNetwork(r.SSID.orEmpty(), android.net.wifi.WifiManager.calculateSignalLevel(r.level, 5),
                        AndroidState.wifiSecured(r.capabilities))
                }
            }.getOrDefault(emptyList())
            put(AndroidState.wifiNearby(heard).first, AndroidState.wifiNearby(heard).second)
        }
        if (AndroidState.Access.PhoneStatus in allowed) {
            val tm = context.getSystemService(android.telephony.TelephonyManager::class.java)
            putAll(AndroidState.telephony(
                operator = runCatching { tm?.networkOperatorName }.getOrNull(),
                level = runCatching { tm?.signalStrength?.level }.getOrNull(),
                callState = callState,
            ))
        }
        if (AndroidState.Access.Contacts in allowed) put(AndroidState.CONTACTS, contactsText ?: AndroidState.UNKNOWN)
        if (AndroidState.Access.Calendar in allowed) {
            // The window of days moves on even when no event changes.
            if (calendarObserver != null && SystemClock.elapsedRealtime() - calendarReadAt > CALENDAR_STALE_MS) {
                calendarReadAt = SystemClock.elapsedRealtime()
                handler?.post { readCalendar(); changed() }
            }
            put(AndroidState.CALENDAR, calendarText ?: AndroidState.UNKNOWN)
        }
        if (AndroidState.Access.Bluetooth in allowed) {
            val adapter = runCatching { context.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter }.getOrNull()
            @Suppress("MissingPermission")
            val paired = runCatching {
                adapter?.bondedDevices.orEmpty().map {
                    AndroidState.PairedDevice(it.address, runCatching { it.name }.getOrNull(),
                        runCatching { it.bluetoothClass?.majorDeviceClass }.getOrNull())
                }
            }.getOrDefault(emptyList())
            putAll(AndroidState.bluetooth(runCatching { adapter?.isEnabled }.getOrNull(), paired))
        }
        if (AndroidState.Access.BodySensors in allowed) {
            put("sensors/steps", sensors["sensors/steps"] ?: AndroidState.UNKNOWN)
            put("sensors/heart_rate", sensors["sensors/heart_rate"] ?: AndroidState.UNKNOWN)
        }
    }

    private fun startSensors(h: Handler) {
        val sm = context.getSystemService(SensorManager::class.java) ?: return
        val types = buildList {
            add(Sensor.TYPE_LIGHT); add(Sensor.TYPE_PROXIMITY); add(Sensor.TYPE_PRESSURE)
            add(Sensor.TYPE_ACCELEROMETER); add(Sensor.TYPE_GYROSCOPE); add(Sensor.TYPE_MAGNETIC_FIELD)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) add(HINGE_ANGLE)
        }
        for (type in types) {
            val sensor = sm.getDefaultSensor(type) ?: continue
            // A file is for a glance, not for motion tracking: one reading a second, delivered in batches.
            val on = runCatching { sm.registerListener(sensorListener, sensor, SENSOR_PERIOD_US, SENSOR_PERIOD_US, h) }
                .getOrDefault(false)
            if (!on) continue
            when (type) {
                HINGE_ANGLE -> hasHinge = true
                Sensor.TYPE_LIGHT -> sensors.putIfAbsent("sensors/light", AndroidState.UNKNOWN)
                Sensor.TYPE_PROXIMITY -> sensors.putIfAbsent("sensors/proximity", AndroidState.UNKNOWN)
                Sensor.TYPE_PRESSURE -> sensors.putIfAbsent("sensors/pressure", AndroidState.UNKNOWN)
                Sensor.TYPE_ACCELEROMETER -> sensors.putIfAbsent("sensors/accelerometer", AndroidState.UNKNOWN)
                Sensor.TYPE_GYROSCOPE -> sensors.putIfAbsent("sensors/gyroscope", AndroidState.UNKNOWN)
                Sensor.TYPE_MAGNETIC_FIELD -> sensors.putIfAbsent("sensors/compass", AndroidState.UNKNOWN)
            }
        }
    }

    fun stop() {
        val h = handler ?: return
        runCatching { context.unregisterReceiver(receiver) }
        runCatching { context.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(network) }
        runCatching { context.getSystemService(DisplayManager::class.java)?.unregisterDisplayListener(displays) }
        runCatching { context.getSystemService(AudioManager::class.java)?.unregisterAudioDeviceCallback(audioDevices) }
        settings?.let { runCatching { context.contentResolver.unregisterContentObserver(it) } }
        thermal?.let { l -> runCatching { context.getSystemService(PowerManager::class.java)?.removeThermalStatusListener(l) } }
        runCatching { context.getSystemService(SensorManager::class.java)?.unregisterListener(sensorListener) }
        runCatching { context.getSystemService(SensorManager::class.java)?.unregisterListener(bodyListener) }
        runCatching { context.getSystemService(android.location.LocationManager::class.java)?.removeUpdates(locationListener) }
        stopCallListening(context.getSystemService(android.telephony.TelephonyManager::class.java))
        stopObserving(); stopObserving(calendar = true)
        contactsText = null; calendarText = null
        locating = false
        bodySensing = false
        fix = null
        settings = null
        thermal = null
        h.removeCallbacksAndMessages(null)
        polling = false
        thread?.quitSafely()
        thread = null
        handler = null
        sensors.clear()
        gravity = null; magnetic = null; hingeAngle = null; hasHinge = false
        battery = null; caps = null
        if (Build.VERSION.SDK_INT >= 35) recordingCallback?.let { c ->
            runCatching { context.getSystemService(android.view.WindowManager::class.java)?.removeScreenRecordingCallback(c) }
        }
        recordingCallback = null; recording = null
    }

    private fun write() {
        val all = trees()
        if (all.isEmpty()) return
        val values = runCatching { read() }.getOrNull() ?: return
        all.forEach { it.write(values) }
    }

    /**
     * The files as they are now, for a screen. Before [start] the battery and network are read once
     * and the sensors are left out.
     */
    fun snapshot(): Map<String, String?> {
        if (handler == null) {
            runCatching { battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }
            runCatching {
                docked = context.registerReceiver(null, IntentFilter(Intent.ACTION_DOCK_EVENT))?.let(::isDocked) == true
            }
            runCatching {
                val cm = context.getSystemService(ConnectivityManager::class.java)
                caps = cm?.getNetworkCapabilities(cm.activeNetwork)
            }
        }
        return runCatching { read() }.getOrDefault(emptyMap())
    }

    /** Everything, as files by path. */
    private fun read(): Map<String, String?> = buildMap {
        val power = context.getSystemService(PowerManager::class.java)
        battery?.let { i ->
            val ttf = runCatching { context.getSystemService(BatteryManager::class.java)?.computeChargeTimeRemaining() ?: -1L }
                .getOrDefault(-1L)
            putAll(AndroidState.battery(
                level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1),
                scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100),
                status = i.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN),
                health = i.getIntExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_UNKNOWN),
                temperatureTenths = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE },
                plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0),
                timeToFullMs = ttf,
            ))
        }
        putAll(AndroidState.powerSaver(power?.isPowerSaveMode == true))
        putAll(AndroidState.thermal(runCatching { power?.currentThermalStatus }.getOrNull() ?: -1))

        val c = caps
        putAll(AndroidState.network(
            state = c?.let(NetworkState::from),
            vpn = c?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true,
            roaming = c?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING) == false,
            signalDbm = c?.signalStrength?.takeIf { it != NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED },
        ))

        val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
        val config = context.resources.configuration
        putAll(AndroidState.display(
            brightness = runCatching { Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS) }.getOrNull(),
            timeoutMs = runCatching { Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT) }.getOrNull(),
            rotation = display?.rotation ?: 0,
            refreshRate = display?.refreshRate ?: 0f,
            hdr = display?.isHdr == true,
            densityDpi = config.densityDpi,
            cutout = runCatching { display?.cutout != null }.getOrDefault(false),
            recording = recording,
        ))

        context.getSystemService(AudioManager::class.java)?.let { am ->
            putAll(AndroidState.audio(
                volume = am.getStreamVolume(AudioManager.STREAM_MUSIC),
                maxVolume = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC),
                outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type },
                ringerMode = am.ringerMode,
            ))
        }

        putAll(AndroidState.device(
            model = "${Build.MANUFACTURER} ${Build.MODEL}",
            androidVersion = Build.VERSION.RELEASE,
            securityPatch = Build.VERSION.SECURITY_PATCH,
            uiModeType = config.uiMode and Configuration.UI_MODE_TYPE_MASK,
            smallestWidthDp = config.smallestScreenWidthDp,
            hingeAngle = hingeAngle,
            hasHinge = hasHinge,
            docked = docked,
        ))
        putAll(AndroidState.theme(Appearance.read(context)))
        context.getSystemService(NotificationManager::class.java)?.let {
            putAll(AndroidState.doNotDisturb(it.currentInterruptionFilter))
        }
        putAll(AndroidState.region(
            languageTag = (config.locales.takeIf { !it.isEmpty }?.get(0) ?: Locale.getDefault()).toLanguageTag(),
            zone = TimeZone.getDefault().id,
        ))
        runCatching { StatFs(context.filesDir.path) }.getOrNull()?.let {
            putAll(AndroidState.storage(it.availableBytes, it.totalBytes))
        }
        putAll(AndroidState.haptics)
        putAll(sensors)
        val allowed = access()
        putAll(permitted(allowed))
        for (name in AndroidState.refused(allowed)) put(name, null)
        putAll(extra())
    }

    private fun isDocked(i: Intent): Boolean =
        i.getIntExtra(Intent.EXTRA_DOCK_STATE, Intent.EXTRA_DOCK_STATE_UNDOCKED) != Intent.EXTRA_DOCK_STATE_UNDOCKED

    private companion object {
        const val PROVIDER_SETTLE_MS = 2_000L
        const val CALENDAR_STALE_MS = 3_600_000L
        const val SETTLE_MS = 250L
        const val WRITES_MS = 400L
        const val LOCATION_MS = 30_000L
        const val LOCATION_METRES = 10f
        const val PERIOD_MS = 60_000L
        const val SENSOR_PERIOD_US = 1_000_000
        // Sensor.TYPE_HINGE_ANGLE, API 30.
        const val HINGE_ANGLE = 36
        // AudioManager.VOLUME_CHANGED_ACTION, which the SDK hides; without it the volume is a minute late.
        const val VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"
    }
}
