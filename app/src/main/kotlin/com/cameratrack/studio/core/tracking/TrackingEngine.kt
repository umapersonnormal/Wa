package com.cameratrack.studio.core.tracking

import android.app.Activity
import android.content.Context
import android.os.SystemClock
import com.cameratrack.core.math.Pose3D
import com.cameratrack.core.math.Quaternion
import com.cameratrack.core.tracking.ReferenceFrameManager
import com.cameratrack.core.tracking.StreamMonitor
import com.cameratrack.core.tracking.TrackedSample
import com.cameratrack.core.tracking.TrackingEvent
import com.cameratrack.core.tracking.TrackingMode
import com.cameratrack.core.tracking.TrackingPipeline
import com.cameratrack.core.tracking.TrackingStatus
import com.cameratrack.studio.core.log.AppLog
import com.cameratrack.studio.core.sensor.SensorEngine
import com.cameratrack.studio.rendering.ViewportScene
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/** Snapshot of the live tracking state for the UI (published at ≤ 30 Hz). */
data class LiveTracking(
    val status: TrackingStatus = TrackingStatus.INITIALIZING,
    val mode: TrackingMode = TrackingMode.NONE,
    val confidence: Double = 0.0,
    /** Pose relative to Position 1 (null until Position 1 is established). */
    val relativePose: Pose3D? = null,
    val worldPose: Pose3D? = null,
    val position1: ReferenceFrameManager.State = ReferenceFrameManager.State.NOT_SET,
    val outputRateHz: Double = 0.0,
    val cameraFps: Double = 0.0,
    val failureReason: String = "",
    val arAvailability: ARCoreTracker.Availability = ARCoreTracker.Availability.UNKNOWN,
    val flags: Int = 0,
    val lastError: String? = null
)

/**
 * Facade over SensorEngine + ARCoreTracker + the framework-free TrackingPipeline.
 * Owns the POSITION 1 workflow (recenter / reset) and fans fused samples out to the recorder
 * (direct callback on the producing thread), the viewport scene and the UI state.
 */
class TrackingEngine(context: Context, val scene: ViewportScene) {
    companion object {
        private const val TAG = "TrackingEngine"
    }

    val pipeline = TrackingPipeline()
    val sensors = SensorEngine(context, pipeline)
    val arcore = ARCoreTracker(context, pipeline)
    val outputMonitor = StreamMonitor("Fused output")

    private val _live = MutableStateFlow(LiveTracking())
    val live: StateFlow<LiveTracking> = _live

    private val _events = MutableSharedFlow<TrackingEvent>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val events: SharedFlow<TrackingEvent> = _events

    /** Recorder sink, invoked for every fused sample on the producing (sensor/AR) thread. */
    @Volatile
    var sampleSink: ((TrackedSample) -> Unit)? = null

    @Volatile
    var levelViewport = true

    private var lastPublishNs = 0L
    @Volatile private var started = false

    init {
        pipeline.sampleListener = ::onSample
        pipeline.eventListener = { e ->
            when (e) {
                is TrackingEvent.StatusChanged -> AppLog.i(TAG, "tracking ${e.from} -> ${e.to}")
                is TrackingEvent.Discontinuity -> AppLog.w(TAG, "discontinuity: ${e.reason}")
                is TrackingEvent.Recovered -> AppLog.i(TAG, "tracking recovered (jump %.3f m)".format(e.jumpMeters))
            }
            _events.tryEmit(e)
        }
    }

    fun configure(targetRateHz: Int, imuPropagation: Boolean, useMagnetometer: Boolean) {
        pipeline.targetRateHz = targetRateHz
        pipeline.imuPropagation = imuPropagation
        pipeline.orientation.useMagnetometer = useMagnetometer
    }

    /** Starts sensors and (if available) ARCore. Call from Activity.onResume after camera permission. */
    fun start(activity: Activity, cameraPermission: Boolean, preferCamera60: Boolean, displayRotationDeg: Int, displayRotationEnum: Int, w: Int, h: Int) {
        if (started) return
        started = true
        pipeline.setDisplayRotationDegrees(displayRotationDeg)
        sensors.start()
        val avail = arcore.checkAvailability()
        val canAr = cameraPermission && (avail == ARCoreTracker.Availability.SUPPORTED_INSTALLED || avail == ARCoreTracker.Availability.NEEDS_INSTALL) &&
            arcore.ensureInstalled(activity)
        pipeline.state.arSupported = canAr || (avail != ARCoreTracker.Availability.UNSUPPORTED && cameraPermission && avail != ARCoreTracker.Availability.ERROR)
        if (canAr) {
            arcore.setDisplayGeometry(displayRotationEnum, w, h)
            val ok = arcore.start(preferCamera60)
            if (!ok) {
                AppLog.w(TAG, "ARCore did not start: ${arcore.lastError}")
                pipeline.state.arSupported = false
            }
        } else {
            pipeline.state.arSupported = false
            AppLog.w(TAG, "ARCore not used (permission=$cameraPermission availability=$avail) – 3DOF orientation only")
        }
        publish(force = true)
    }

    fun stop() {
        if (!started) return
        started = false
        arcore.stop()
        sensors.stop()
        publish(force = true)
    }

    fun destroy() {
        stop()
        arcore.destroy()
    }

    private fun onSample(s: TrackedSample) {
        outputMonitor.onSample(s.timestampNs)
        sampleSink?.invoke(s)
        // Viewport: before Position 1 show the world (gravity-aligned) pose; after, the relative pose
        // re-expressed in the levelled frame for display only (recorded data is not changed).
        val rel = s.relativePose
        val display = if (rel != null) {
            if (levelViewport) Pose3D.IDENTITY.copy(rotation = levelRotation()) * rel else rel
        } else s.worldPose
        scene.setLivePose(display, s.flags)
        publish(sample = s)
    }

    private fun levelRotation(): Quaternion = pipeline.reference.snapshot().levelRotation

    fun displayTransform(): Pose3D = if (levelViewport && pipeline.reference.state != ReferenceFrameManager.State.NOT_SET)
        Pose3D(com.cameratrack.core.math.Vector3.ZERO, levelRotation()) else Pose3D.IDENTITY

    private fun publish(sample: TrackedSample? = null, force: Boolean = false) {
        val now = SystemClock.elapsedRealtimeNanos()
        if (!force && now - lastPublishNs < 33_000_000L) return
        lastPublishNs = now
        val prev = _live.value
        _live.value = LiveTracking(
            status = sample?.status ?: pipeline.state.status,
            mode = sample?.mode ?: pipeline.state.mode,
            confidence = sample?.confidence ?: pipeline.state.confidence,
            relativePose = sample?.relativePose ?: if (sample == null) prev.relativePose else null,
            worldPose = sample?.worldPose ?: prev.worldPose,
            position1 = pipeline.reference.state,
            outputRateHz = outputMonitor.rateHz,
            cameraFps = arcore.frameMonitor.rateHz,
            failureReason = arcore.lastFailureReason?.name ?: "",
            arAvailability = arcore.availability,
            flags = sample?.flags ?: 0,
            lastError = arcore.lastError
        )
    }

    /** Periodic UI tick: lets status degrade when no data arrives. */
    fun tick() {
        pipeline.tick(SystemClock.elapsedRealtimeNanos())
        publish(force = true)
    }

    /**
     * RECENTER: defines POSITION 1 at the current pose. Rejected while recording (reference locked).
     * With ARCore, an anchor is created at the pose so the reference survives world-frame updates.
     */
    fun recenter(onResult: (Boolean, String) -> Unit) {
        if (pipeline.reference.state == ReferenceFrameManager.State.LOCKED) {
            onResult(false, "Position 1 is locked while recording"); return
        }
        val status = pipeline.state.status
        if (pipeline.state.mode == TrackingMode.VIO_6DOF && arcore.running) {
            if (status != TrackingStatus.TRACKING && status != TrackingStatus.LIMITED) {
                onResult(false, "Wait for tracking before setting Position 1 (status: ${status.label})"); return
            }
            arcore.createReferenceAnchor { anchorPose ->
                val pose = pipeline.recenter(SystemClock.elapsedRealtimeNanos(), anchorPose)
                if (pose != null) {
                    AppLog.i(TAG, "POSITION 1 established at $pose (anchor=${anchorPose != null})")
                    scene.clearLiveTrajectory()
                    onResult(true, if (anchorPose != null) "POSITION 1 ESTABLISHED" else "POSITION 1 ESTABLISHED (no anchor)")
                } else onResult(false, "No pose available yet")
                publish(force = true)
            }
        } else {
            val pose = pipeline.recenter(SystemClock.elapsedRealtimeNanos(), null)
            if (pose != null) {
                AppLog.i(TAG, "POSITION 1 established (3DOF) at $pose")
                scene.clearLiveTrajectory()
                onResult(true, "POSITION 1 ESTABLISHED (orientation only)")
            } else onResult(false, "Sensors not initialised yet")
            publish(force = true)
        }
    }

    fun resetPosition1(): Boolean {
        val ok = pipeline.reference.reset()
        if (ok) {
            arcore.clearAnchor()
            scene.clearLiveTrajectory()
            AppLog.i(TAG, "Position 1 reset")
        }
        publish(force = true)
        return ok
    }
}
