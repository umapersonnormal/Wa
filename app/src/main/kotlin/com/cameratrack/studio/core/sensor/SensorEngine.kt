package com.cameratrack.studio.core.sensor

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import com.cameratrack.core.tracking.SensorTimestampManager
import com.cameratrack.core.tracking.StreamMonitor
import com.cameratrack.core.tracking.TrackingPipeline
import com.cameratrack.studio.core.log.AppLog

/** Static description of one sensor for capability detection and diagnostics. */
data class SensorInfo(
    val type: Int,
    val label: String,
    val available: Boolean,
    val name: String = "",
    val vendor: String = "",
    val minDelayUs: Int = 0,
    val maxRateHz: Double = 0.0,
    val resolution: Float = 0f,
    val isWakeUp: Boolean = false
)

/** Live per-sensor statistics. */
data class SensorLiveStats(val label: String, val rateHz: Double, val samples: Long, val gaps: Long, val duplicates: Long, val nonMonotonic: Long, val accuracy: Int)

/**
 * SensorEngine: owns all Android motion sensors. Runs on a dedicated high-priority HandlerThread,
 * converts every timestamp onto the common elapsedRealtimeNanos clock, monitors stream
 * regularity (gaps, duplicates, ordering) and forwards measurements to the [TrackingPipeline].
 * Never assumes nominal sampling intervals.
 */
class SensorEngine(context: Context, private val pipeline: TrackingPipeline) : SensorEventListener {

    companion object {
        private const val TAG = "SensorEngine"
        val TYPES = listOf(
            Sensor.TYPE_ACCELEROMETER to "Accelerometer",
            Sensor.TYPE_GYROSCOPE to "Gyroscope",
            Sensor.TYPE_MAGNETIC_FIELD to "Magnetometer",
            Sensor.TYPE_ROTATION_VECTOR to "Rotation vector",
            Sensor.TYPE_GAME_ROTATION_VECTOR to "Game rotation vector",
            Sensor.TYPE_GRAVITY to "Gravity",
            Sensor.TYPE_LINEAR_ACCELERATION to "Linear acceleration"
        )
    }

    private val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private var thread: HandlerThread? = null
    private var handler: Handler? = null

    val sensors: List<SensorInfo> = TYPES.map { (type, label) ->
        val s = sm.getDefaultSensor(type)
        if (s == null) SensorInfo(type, label, false)
        else SensorInfo(type, label, true, s.name, s.vendor, s.minDelay, if (s.minDelay > 0) 1e6 / s.minDelay else 0.0, s.resolution, s.isWakeUpSensor)
    }

    val hasGyroscope get() = sensors.first { it.type == Sensor.TYPE_GYROSCOPE }.available
    val hasAccelerometer get() = sensors.first { it.type == Sensor.TYPE_ACCELEROMETER }.available

    private val clocks = HashMap<Int, SensorTimestampManager>()
    private val monitors = HashMap<Int, StreamMonitor>()
    private val accuracy = HashMap<Int, Int>()
    private var lastMagNs = Long.MIN_VALUE

    @Volatile
    var running = false
        private set

    /** Most recent game-rotation-vector quaternion (x,y,z,w), for diagnostics/cross-checks. */
    @Volatile
    var gameRotation: FloatArray? = null
        private set

    fun start() {
        if (running) return
        val t = HandlerThread("SensorEngine", Process.THREAD_PRIORITY_URGENT_DISPLAY).apply { start() }
        thread = t
        val h = Handler(t.looper)
        handler = h
        for ((type, label) in TYPES) {
            val s = sm.getDefaultSensor(type) ?: continue
            clocks.getOrPut(type) { SensorTimestampManager(label) }
            monitors.getOrPut(type) { StreamMonitor(label) }.reset()
            // Fastest rate for the gyroscope/accelerometer (fusion), moderate rates for the rest.
            val period = when (type) {
                Sensor.TYPE_GYROSCOPE, Sensor.TYPE_ACCELEROMETER -> SensorManager.SENSOR_DELAY_FASTEST
                else -> SensorManager.SENSOR_DELAY_GAME
            }
            val ok = sm.registerListener(this, s, period, h)
            AppLog.i(TAG, "register $label (${s.name}, minDelay=${s.minDelay}us): $ok")
        }
        pipeline.state.gyroAvailable = hasGyroscope
        running = true
    }

    fun stop() {
        if (!running) return
        sm.unregisterListener(this)
        thread?.quitSafely()
        thread = null
        handler = null
        running = false
        AppLog.i(TAG, "sensors stopped")
    }

    override fun onSensorChanged(e: SensorEvent) {
        val arrival = SystemClock.elapsedRealtimeNanos()
        val type = e.sensor.type
        val clock = clocks[type] ?: return
        val t = clock.convert(e.timestamp, arrival)
        val mon = monitors[type]
        when (mon?.onSample(t)) {
            StreamMonitor.Result.DUPLICATE, StreamMonitor.Result.NON_MONOTONIC -> return // never feed out-of-order data
            StreamMonitor.Result.GAP -> if (type == Sensor.TYPE_GYROSCOPE) AppLog.w(TAG, "gyro gap ${(mon.maxGapNs / 1e6)} ms")
            else -> {}
        }
        val v = e.values
        try {
            when (type) {
                Sensor.TYPE_GYROSCOPE -> pipeline.onGyroscope(t, v[0].toDouble(), v[1].toDouble(), v[2].toDouble())
                Sensor.TYPE_ACCELEROMETER -> pipeline.onAccelerometer(v[0].toDouble(), v[1].toDouble(), v[2].toDouble())
                Sensor.TYPE_LINEAR_ACCELERATION -> pipeline.onLinearAcceleration(v[0].toDouble(), v[1].toDouble(), v[2].toDouble())
                Sensor.TYPE_MAGNETIC_FIELD -> {
                    val dt = if (lastMagNs == Long.MIN_VALUE) 0.0 else (t - lastMagNs) * 1e-9
                    lastMagNs = t
                    pipeline.onMagnetometer(v[0].toDouble(), v[1].toDouble(), v[2].toDouble(), dt)
                }
                Sensor.TYPE_GAME_ROTATION_VECTOR -> {
                    val q = FloatArray(4)
                    q[0] = v[0]; q[1] = v[1]; q[2] = v[2]
                    q[3] = if (v.size > 3) v[3] else kotlin.math.sqrt((1f - v[0] * v[0] - v[1] * v[1] - v[2] * v[2]).coerceAtLeast(0f))
                    gameRotation = q
                }
                else -> {}
            }
        } catch (t2: Throwable) {
            AppLog.e(TAG, "sensor processing error", t2)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor, acc: Int) {
        accuracy[sensor.type] = acc
        AppLog.i(TAG, "accuracy ${sensor.name} -> $acc")
    }

    fun liveStats(): List<SensorLiveStats> = TYPES.mapNotNull { (type, label) ->
        val m = monitors[type] ?: return@mapNotNull null
        SensorLiveStats(label, m.rateHz, m.samples, m.gaps, m.duplicates, m.nonMonotonic, accuracy[type] ?: -1)
    }

    fun clockReport(): String = clocks.values.joinToString("\n") { it.toString() }
}
