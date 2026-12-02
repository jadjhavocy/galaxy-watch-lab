package dev.galaxywatchlab.bridge

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.BatteryManager
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import dev.galaxywatchlab.gesture.DetectionResult
import dev.galaxywatchlab.gesture.FlickDetector
import dev.galaxywatchlab.gesture.GestureEvent
import dev.galaxywatchlab.gesture.GestureMapper
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** Read by the watch UI; written by the service. */
object LiveStatus {
    @Volatile var running = false
    @Volatile var lastGesture = "—"
    @Volatile var lastDelivery = ""
    @Volatile var lastReject = ""
    @Volatile var faceUpZ = 0f
    @Volatile var pcFailures = 0L
    val accepted = AtomicLong()
    val rejected = AtomicLong()
}

/**
 * Foreground service for a user-started session:
 *  - gyroscope + accelerometer at 50 Hz -> [FlickDetector] -> gesture -> haptic + message to the phone app;
 *  - optionally, raw IMU batches and gesture events to the desktop receiver (ADB reverse tcp:8766).
 * Holds a partial wake lock until stopped so detection keeps running with the screen off.
 */
class SensorBridgeService : Service(), SensorEventListener {
    private lateinit var sensors: SensorManager
    private lateinit var sensorThread: HandlerThread
    private lateinit var sensorHandler: Handler
    private var wakeLock: PowerManager.WakeLock? = null
    private val io = Executors.newSingleThreadScheduledExecutor()
    /** Drops work after shutdown instead of throwing on the sensor or Play services threads. */
    private val ioSafe = Executor { r -> try { io.execute(r) } catch (_: RejectedExecutionException) {} }
    private var pcTask: ScheduledFuture<*>? = null
    private val power by lazy { getSystemService(POWER_SERVICE) as PowerManager }
    private lateinit var phone: PhoneLink
    private lateinit var haptics: Haptics

    @Volatile private var settings = Settings()
    @Volatile private var active = false
    @Volatile private var lastGyroElapsed = 0L
    private val detector = FlickDetector() // used only on the sensor thread
    private val gestureSeq = AtomicLong()

    // Desktop stream state (sensor thread writes, io thread drains).
    private class Row(val t: Long, val x: Float, val y: Float, val z: Float)
    private val batchLock = Any()
    private val gyroBatch = ArrayList<Row>()
    private val accelBatch = ArrayList<Row>()
    @Volatile private var q = floatArrayOf(0f, 0f, 0f, 1f)
    @Volatile private var qStamp = 0L
    @Volatile private var lastAccel = floatArrayOf(0f, 0f, 0f)
    @Volatile private var lastGyro = floatArrayOf(0f, 0f, 0f)
    private var sentQStamp = 0L
    private val seq = AtomicLong()
    private val events = AtomicLong()
    private var batteryPct = -1
    private val startElapsed = SystemClock.elapsedRealtime()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        sensors = getSystemService(SENSOR_SERVICE) as SensorManager
        sensorThread = HandlerThread("GWL-IMU", Process.THREAD_PRIORITY_MORE_FAVORABLE).apply { start() }
        sensorHandler = Handler(sensorThread.looper)
        phone = PhoneLink(this, ioSafe)
        haptics = Haptics(this)
        val channel = NotificationChannel("bridge", "Gesture control", NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        val notification = Notification.Builder(this, "bridge")
            .setContentTitle("Galaxy Watch Lab: gestures on")
            .setContentText("Motion sensors active; stop in the app")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setOngoing(true).build()
        startForeground(41, notification)
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "GWL:SensorBridge").apply {
            setReferenceCounted(false); acquire()
        }
        active = true
        LiveStatus.running = true
        io.scheduleWithFixedDelay({
            // Re-register a stalled non-wakeup sensor; this cannot override vendor power policy.
            val age = SystemClock.elapsedRealtime() - lastGyroElapsed
            if (lastGyroElapsed > 0 && age > 10_000 && active) sensorHandler.post { if (active) registerSensors() }
        }, 12, 12, TimeUnit.SECONDS)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        // START, RELOAD or a sticky restart with a null intent: (re)apply settings.
        val s = Settings.load(this)
        val pcChanged = s.pcStream != settings.pcStream || pcTask == null && s.pcStream
        settings = s
        sensorHandler.post { if (active) registerSensors() }
        if (pcChanged) {
            pcTask?.cancel(false); pcTask = null
            if (s.pcStream) pcTask = io.scheduleWithFixedDelay({ transmit() }, 0, 40, TimeUnit.MILLISECONDS)
        }
        return START_STICKY
    }

    /** Runs on the sensor thread. */
    private fun registerSensors() {
        sensors.unregisterListener(this)
        detector.config = settings.detector()
        detector.reset()
        val gestureUs = 20_000 // 50 Hz: a wrist flick lasts ~100-150 ms
        sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let { sensors.registerListener(this, it, gestureUs, sensorHandler) }
        sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sensors.registerListener(this, it, gestureUs, sensorHandler) }
        if (settings.pcStream) {
            sensors.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)?.let { sensors.registerListener(this, it, 40_000, sensorHandler) }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onSensorChanged(event: SensorEvent) {
        events.incrementAndGet()
        val v = event.values
        val pc = settings.pcStream
        when (event.sensor.type) {
            Sensor.TYPE_GYROSCOPE -> {
                lastGyroElapsed = SystemClock.elapsedRealtime()
                if (pc) { lastGyro = floatArrayOf(v[0], v[1], v[2]); synchronized(batchLock) { push(gyroBatch, Row(event.timestamp, v[0], v[1], v[2])) } }
                detector.onGyro(event.timestamp, v[0], v[1], v[2])?.let { onDetection(it) }
            }
            Sensor.TYPE_ACCELEROMETER -> {
                detector.onAccel(event.timestamp, v[0], v[1], v[2])
                if (pc) { lastAccel = floatArrayOf(v[0], v[1], v[2]); synchronized(batchLock) { push(accelBatch, Row(event.timestamp, v[0], v[1], v[2])) } }
            }
            Sensor.TYPE_GAME_ROTATION_VECTOR -> {
                val tmp = FloatArray(4)
                SensorManager.getQuaternionFromVector(tmp, v)
                q = floatArrayOf(tmp[1], tmp[2], tmp[3], tmp[0])
                qStamp = event.timestamp
            }
        }
    }

    private fun push(list: ArrayList<Row>, row: Row) {
        if (list.size >= MAX_BATCH) list.removeAt(0) // receiver unreachable: keep only the newest samples
        list.add(row)
    }

    /** Runs on the sensor thread. */
    private fun onDetection(result: DetectionResult) {
        LiveStatus.faceUpZ = detector.faceUpComponent
        when (result) {
            is DetectionResult.Rejected -> {
                LiveStatus.rejected.incrementAndGet()
                LiveStatus.lastReject = if (result.detail.isEmpty()) result.reason else "${result.reason} ${result.detail}"
            }
            is DetectionResult.Accepted -> {
                val wear = settings.wear()
                val gesture = GestureMapper.gestureOf(result.flick, wear)
                val command = GestureMapper.commandOf(gesture, wear)
                val event = GestureEvent(gesture, command, result.flick, gestureSeq.incrementAndGet())
                LiveStatus.accepted.incrementAndGet()
                LiveStatus.lastGesture = gesture.wire + (command?.let { " → ${it.wire}" } ?: "")
                val s = settings
                ioSafe.execute {
                    if (s.haptics) haptics.forCommand(command)
                    if (command != null) {
                        phone.send(event) { err ->
                            LiveStatus.lastDelivery = err ?: "phone: ok"
                            if (err != null && s.haptics) haptics.error()
                        }
                    }
                    if (s.pcStream) post("/event", event.toJson())
                }
            }
        }
    }

    /** Runs on the io thread every 40 ms while the desktop stream is on. */
    private fun transmit() {
        if (!active) return
        val gyro: List<Row>
        val accel: List<Row>
        synchronized(batchLock) {
            gyro = ArrayList(gyroBatch); gyroBatch.clear()
            accel = ArrayList(accelBatch); accelBatch.clear()
        }
        val stamp = qStamp
        if (gyro.isEmpty() && accel.isEmpty() && stamp == sentQStamp) return // nothing new: don't resend
        sentQStamp = stamp
        val s = seq.incrementAndGet()
        if (batteryPct < 0 || s % 250 == 0L) {
            batteryPct = (getSystemService(BATTERY_SERVICE) as BatteryManager).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        }
        val t = if (stamp != 0L) stamp else gyro.lastOrNull()?.t ?: return
        val age = (SystemClock.elapsedRealtimeNanos() - t) / 1_000_000L
        val body = buildString(256 + 48 * (gyro.size + accel.size)) {
            append("{\"schema\":2,\"seq\":").append(s)
            append(",\"timestamp_ns\":").append(t)
            append(",\"quat_xyzw\":").append(arr(q))
            append(",\"accel_mps2\":").append(arr(lastAccel))
            append(",\"gyro_rads\":").append(arr(lastGyro))
            append(",\"gyro_batch\":").append(rows(gyro))
            append(",\"accel_batch\":").append(rows(accel))
            append(",\"source\":\"game_rotation_vector\",\"screen_on\":").append(power.isInteractive)
            append(",\"sensor_age_ms\":").append(age)
            append(",\"sensor_events\":").append(events.get())
            append(",\"send_failures\":").append(LiveStatus.pcFailures)
            append(",\"battery_pct\":").append(batteryPct)
            append(",\"target_hz\":50,\"uptime_ms\":").append(SystemClock.elapsedRealtime() - startElapsed)
            append('}')
        }
        if (!post("/ingest", body)) LiveStatus.pcFailures++
    }

    private fun arr(a: FloatArray) = a.joinToString(",", "[", "]") { fmt(it) }
    private fun rows(r: List<Row>) = r.joinToString(",", "[", "]") { "[${it.t},${fmt(it.x)},${fmt(it.y)},${fmt(it.z)}]" }
    private fun fmt(f: Float) = String.format(Locale.ROOT, "%.5f", f)

    /** Keep-alive HTTP POST to the local receiver: the connection is not disconnect()-ed so it can be reused. */
    private fun post(path: String, body: String): Boolean = try {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val c = URL("http://127.0.0.1:8766$path").openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.connectTimeout = 600; c.readTimeout = 600
        c.doOutput = true
        c.setFixedLengthStreamingMode(bytes.size)
        c.setRequestProperty("Content-Type", "application/json")
        c.outputStream.use { it.write(bytes) }
        val code = c.responseCode
        (if (code >= 400) c.errorStream else c.inputStream)?.use { it.readBytes() }
        code in 200..299
    } catch (_: Exception) { false }

    override fun onDestroy() {
        active = false
        LiveStatus.running = false
        sensors.unregisterListener(this)
        io.shutdownNow()
        sensorThread.quitSafely()
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "START"
        const val ACTION_RELOAD = "RELOAD"
        const val ACTION_STOP = "STOP"
        private const val MAX_BATCH = 256

        fun send(ctx: Context, action: String) {
            val i = Intent(ctx, SensorBridgeService::class.java).setAction(action)
            if (action == ACTION_START) ctx.startForegroundService(i) else ctx.startService(i)
        }
    }
}
