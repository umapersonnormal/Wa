package com.cameratrack.core.tracking

import com.cameratrack.core.math.Pose3D
import com.cameratrack.core.math.Quaternion
import com.cameratrack.core.math.TransformUtils
import com.cameratrack.core.math.Vector3

/** One fused tracking output, already expressed relative to Position 1 when it is set. */
data class TrackedSample(
    /** Common monotonic clock (elapsedRealtimeNanos), ns. */
    val timestampNs: Long,
    /** Camera pose in the tracking world frame (ARCore world or IMU world in 3DOF mode). */
    val worldPose: Pose3D,
    /** Camera pose relative to POSITION 1, or null when Position 1 has not been established. */
    val relativePose: Pose3D?,
    val flags: Int,
    val status: TrackingStatus,
    val mode: TrackingMode,
    val confidence: Double,
    /** Linear acceleration (gravity removed), device frame, m/s². */
    val linearAcceleration: Vector3,
    /** Bias-corrected angular velocity, device frame, rad/s. */
    val angularVelocity: Vector3,
    /** Sequence number of the ARCore frame the pose is based on (−1 if none). */
    val frameSequence: Long
)

sealed class TrackingEvent {
    data class StatusChanged(val from: TrackingStatus, val to: TrackingStatus) : TrackingEvent()
    data class Discontinuity(val timestampNs: Long, val jumpMeters: Double, val reason: String) : TrackingEvent()
    data class Recovered(val timestampNs: Long, val jumpMeters: Double) : TrackingEvent()
}

/**
 * Framework-independent tracking pipeline: IMU orientation tracker + ARCore observations +
 * visual-inertial fusion + POSITION 1 reference + tracking quality.
 *
 * Threading: all entry points are synchronized; sensor and ARCore threads may call concurrently.
 */
class TrackingPipeline(
    targetRateHz: Int = 60,
    /** When false, samples are emitted only on ARCore frames (pure ARCore poses). */
    var imuPropagation: Boolean = true
) {
    val reference = ReferenceFrameManager()
    val orientation = OrientationTracker()
    val fusion = VisualInertialFusion()
    val state = TrackingStateManager()

    @Volatile
    var targetRateHz: Int = targetRateHz
        set(value) {
            field = value.coerceIn(1, 240)
        }

    var sampleListener: ((TrackedSample) -> Unit)? = null
    var eventListener: ((TrackingEvent) -> Unit)? = null

    private var lastEmitNs = Long.MIN_VALUE
    private var lastStatus = TrackingStatus.INITIALIZING
    private var lastFrameSeq = -1L
    private var lastLinAcc = Vector3.ZERO
    private var hasLinAccSensor = false

    // last emitted relative position, for discontinuity detection
    private var lastRelPos: Vector3? = null
    private var lastRelT = Long.MIN_VALUE
    private var lastGoodRelPos: Vector3? = null
    private var pendingRecovery = false
    private var discontinuityPending = false

    /** Hold position while not tracked: last relative/world pose with valid position. */
    private var lastValidWorldPose: Pose3D? = null

    /** Rotation used for the 3DOF fallback: world←device composed with device→camera. */
    private fun imuCameraWorld(): Quaternion = (orientation.orientation() * fusion.deviceToCamera).normalized()

    @Synchronized
    fun setDisplayRotationDegrees(deg: Int) {
        // Display-oriented camera frame expressed in device coordinates: Rz(-deg).
        fusion.deviceToCamera = Quaternion.fromAxisAngle(Vector3.UNIT_Z, -Math.toRadians(deg.toDouble()))
    }

    @Synchronized
    fun onAccelerometer(x: Double, y: Double, z: Double) = orientation.onAccelerometer(x, y, z)

    @Synchronized
    fun onLinearAcceleration(x: Double, y: Double, z: Double) {
        hasLinAccSensor = true
        lastLinAcc = Vector3(x, y, z)
    }

    @Synchronized
    fun onMagnetometer(x: Double, y: Double, z: Double, dt: Double) = orientation.onMagnetometer(x, y, z, dt)

    /** Gyroscope sample on the common clock. Drives high-rate output when IMU propagation is on. */
    @Synchronized
    fun onGyroscope(t: Long, x: Double, y: Double, z: Double) {
        if (!orientation.onGyroscope(t, x, y, z)) return
        fusion.onDeviceOrientation(t, orientation.orientation())
        val arDriven = state.arRunning && state.arSupported
        if (arDriven && !imuPropagation) return
        if (!dueForEmission(t)) return
        if (arDriven) {
            val p = fusion.predict(t) ?: return
            emit(t, p.pose, p.flags)
        } else {
            // 3DOF fallback: orientation from IMU, position never estimated.
            val held = lastValidWorldPose?.position ?: Vector3.ZERO
            emit(t, Pose3D(held, imuCameraWorld()), SampleFlags.ORIENTATION_ONLY or SampleFlags.POSITION_HELD)
        }
    }

    private var nextEmitNs = Long.MIN_VALUE

    /**
     * Fixed-cadence scheduler: emits on the first input at or after each scheduled instant, so
     * the average output rate equals the target rate (individual intervals jitter by at most one
     * input interval). Samples keep their true measurement timestamps.
     */
    private fun dueForEmission(t: Long): Boolean {
        val period = 1_000_000_000L / targetRateHz
        if (nextEmitNs == Long.MIN_VALUE || t - nextEmitNs > period) {
            nextEmitNs = t + period
            return true
        }
        if (t < nextEmitNs) return false
        nextEmitNs += period
        return true
    }

    @Synchronized
    fun onArObservation(obs: ArObservation) {
        val recovered = state.onArObservation(obs.timestampNs, obs.state, obs.failureReason)
        val tracking = obs.state == ArTrackingState.TRACKING
        if (tracking) reference.onAnchorUpdate(obs.anchorPoseWorld)
        fusion.onArPose(obs.timestampNs, obs.cameraPoseWorld, tracking)
        lastFrameSeq = obs.frameSequence
        if (recovered) pendingRecovery = true
        updateStatus(obs.timestampNs)
        if (!imuPropagation || !state.gyroAvailable) {
            if (!dueForEmission(obs.timestampNs) && tracking) return
            val p = fusion.predict(obs.timestampNs) ?: return
            emit(obs.timestampNs, p.pose, p.flags)
        }
    }

    /** Called periodically (e.g. from the UI tick) so status degrades even without new frames. */
    @Synchronized
    fun tick(nowNs: Long) = updateStatus(nowNs)

    private fun updateStatus(nowNs: Long) {
        val s = state.evaluate(nowNs)
        if (s != lastStatus) {
            eventListener?.invoke(TrackingEvent.StatusChanged(lastStatus, s))
            lastStatus = s
        }
    }

    private fun emit(t: Long, worldPose0: Pose3D, flags0: Int) {
        if (!worldPose0.isFinite()) return
        updateStatus(t)
        var flags = flags0
        val status = state.status
        var worldPose = worldPose0
        val positionTrusted = flags and (SampleFlags.POSITION_HELD or SampleFlags.ORIENTATION_ONLY) == 0 &&
            (status == TrackingStatus.TRACKING || status == TrackingStatus.LIMITED)
        if (status != TrackingStatus.TRACKING) flags = flags or SampleFlags.UNCERTAIN
        if (positionTrusted) {
            lastValidWorldPose = worldPose
        } else if (state.mode == TrackingMode.VIO_6DOF) {
            // Not tracked: never invent positions, hold the last valid one.
            val held = lastValidWorldPose?.position ?: worldPose.position
            worldPose = Pose3D(held, worldPose.rotation)
            flags = flags or SampleFlags.POSITION_HELD
        }
        val rel = reference.toRelative(worldPose)
        if (rel != null) {
            val prev = lastRelPos
            if (pendingRecovery && positionTrusted) {
                val ref = lastGoodRelPos
                val jump = if (ref != null) rel.position.distanceTo(ref) else 0.0
                if (jump > 0.15) {
                    flags = flags or SampleFlags.DISCONTINUITY
                    eventListener?.invoke(TrackingEvent.Discontinuity(t, jump, "Pose changed by %.2f m across tracking loss".format(jump)))
                }
                eventListener?.invoke(TrackingEvent.Recovered(t, jump))
                pendingRecovery = false
            } else if (prev != null && positionTrusted && lastRelT != Long.MIN_VALUE) {
                val dt = (t - lastRelT) * 1e-9
                val d = rel.position.distanceTo(prev)
                if (dt > 0 && d > 0.10 && d / dt > 4.0) {
                    flags = flags or SampleFlags.DISCONTINUITY
                    eventListener?.invoke(TrackingEvent.Discontinuity(t, d, "Implausible jump %.2f m in %.0f ms".format(d, dt * 1e3)))
                }
            }
            lastRelPos = rel.position
            lastRelT = t
            if (positionTrusted) lastGoodRelPos = rel.position
        }
        val linAcc = if (hasLinAccSensor) lastLinAcc else orientation.linearAccelerationDevice()
        val sample = TrackedSample(
            timestampNs = t,
            worldPose = worldPose,
            relativePose = rel,
            flags = flags,
            status = status,
            mode = state.mode,
            confidence = state.confidence,
            linearAcceleration = linAcc,
            angularVelocity = Vector3(orientation.wx, orientation.wy, orientation.wz),
            frameSequence = lastFrameSeq
        )
        lastEmitNs = t
        sampleListener?.invoke(sample)
    }

    /** RECENTER: defines POSITION 1 from the most recent pose. Rejected while locked or without a pose. */
    @Synchronized
    fun recenter(nowNs: Long, anchorPoseWorld: Pose3D?): Pose3D? {
        val pose = currentWorldPose(nowNs) ?: return null
        if (!reference.recenter(pose, nowNs, anchorPoseWorld)) return null
        lastRelPos = null; lastGoodRelPos = null; lastRelT = Long.MIN_VALUE
        return pose
    }

    /** Best current camera pose in the tracking world frame. */
    @Synchronized
    fun currentWorldPose(nowNs: Long): Pose3D? {
        return if (state.arRunning && state.arSupported) {
            fusion.predict(nowNs)?.pose
        } else if (orientation.initialized) {
            Pose3D(lastValidWorldPose?.position ?: Vector3.ZERO, imuCameraWorld())
        } else null
    }

    @Synchronized
    fun resetTracking() {
        fusion.reset()
        orientation.reset()
        state.reset()
        lastValidWorldPose = null
        lastRelPos = null; lastGoodRelPos = null; lastEmitNs = Long.MIN_VALUE; nextEmitNs = Long.MIN_VALUE
    }

    companion object {
        fun eulerForDisplay(q: Quaternion) = TransformUtils.toPitchYawRoll(q)
    }
}
