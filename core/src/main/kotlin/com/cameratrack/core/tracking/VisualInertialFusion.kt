package com.cameratrack.core.tracking

import com.cameratrack.core.math.Pose3D
import com.cameratrack.core.math.Quaternion
import com.cameratrack.core.math.Vector3
import kotlin.math.min

/**
 * Loosely coupled visual-inertial fusion layer on top of ARCore.
 *
 * ARCore already runs a tightly coupled VIO (camera + IMU) and delivers camera poses at the
 * camera frame rate (30 or 60 Hz). This class raises the output rate for camera-motion capture:
 *
 *  - Orientation between camera frames is propagated with the gyroscope:
 *      q_cam(t) = q_cam(t_frame) ⊗ (q_dd⁻¹ ⊗ Δq_device(t_frame→t) ⊗ q_dd)
 *    where q_dd is the fixed rotation from the device sensor frame to the display-oriented
 *    camera frame.
 *  - Position between frames is extrapolated with the ARCore-derived velocity, but only up to
 *    [maxExtrapolationNs]; after that it is held (and flagged) – motion is never invented.
 *
 * Every output carries flags describing exactly how it was obtained.
 */
class VisualInertialFusion(
    var maxExtrapolationNs: Long = 50_000_000L,
    historySize: Int = 2048
) {
    // Gyro-integrated device orientation history (arbitrary yaw, used only for deltas).
    private val histT = LongArray(historySize)
    private val histQ = DoubleArray(historySize * 4)
    private var histCount = 0
    private var histHead = 0 // index of next write

    /** Rotation from device sensor frame to display-oriented camera frame. */
    @Volatile
    var deviceToCamera: Quaternion = Quaternion.IDENTITY

    private var baseT = Long.MIN_VALUE
    private var basePose: Pose3D? = null
    private var baseDeviceQ: Quaternion? = null
    private var baseTracking = false
    private var velocity = Vector3.ZERO
    private var prevArT = Long.MIN_VALUE
    private var prevArPos: Vector3? = null
    private var prevArQ: Quaternion? = null
    private var prevDevQAtAr: Quaternion? = null

    /** Running mean of |AR rotation delta − gyro rotation delta| per frame, degrees (diagnostic). */
    var imuArDisagreementDeg = 0.0
        private set

    fun hasBase() = basePose != null

    fun reset() {
        histCount = 0; histHead = 0
        baseT = Long.MIN_VALUE; basePose = null; baseDeviceQ = null; baseTracking = false
        velocity = Vector3.ZERO; prevArT = Long.MIN_VALUE; prevArPos = null; prevArQ = null; prevDevQAtAr = null
    }

    fun onDeviceOrientation(timestampNs: Long, q: Quaternion) {
        if (histCount > 0) {
            val last = (histHead - 1 + histT.size) % histT.size
            if (timestampNs <= histT[last]) return
        }
        histT[histHead] = timestampNs
        val o = histHead * 4
        histQ[o] = q.x; histQ[o + 1] = q.y; histQ[o + 2] = q.z; histQ[o + 3] = q.w
        histHead = (histHead + 1) % histT.size
        if (histCount < histT.size) histCount++
    }

    /** Device orientation at time t, interpolated from history (clamped to the available range). */
    fun deviceOrientationAt(t: Long): Quaternion? {
        if (histCount == 0) return null
        val n = histT.size
        val oldest = (histHead - histCount + n) % n
        val newest = (histHead - 1 + n) % n
        if (t >= histT[newest]) return qAt(newest)
        if (t <= histT[oldest]) return qAt(oldest)
        // binary search in the circular buffer (logical indices 0..count-1)
        var lo = 0
        var hi = histCount - 1
        while (hi - lo > 1) {
            val mid = (lo + hi) ushr 1
            if (histT[(oldest + mid) % n] <= t) lo = mid else hi = mid
        }
        val i0 = (oldest + lo) % n
        val i1 = (oldest + hi) % n
        val t0 = histT[i0]; val t1 = histT[i1]
        val f = if (t1 == t0) 0.0 else (t - t0).toDouble() / (t1 - t0)
        return Quaternion.slerp(qAt(i0), qAt(i1), f)
    }

    private fun qAt(i: Int): Quaternion {
        val o = i * 4
        return Quaternion(histQ[o], histQ[o + 1], histQ[o + 2], histQ[o + 3])
    }

    /** Feeds one ARCore observation (world frame). Only TRACKING observations update the base. */
    fun onArPose(timestampNs: Long, pose: Pose3D, tracking: Boolean) {
        baseTracking = tracking
        if (!tracking) return
        val devQ = deviceOrientationAt(timestampNs)
        val pp = prevArPos
        if (pp != null && prevArT != Long.MIN_VALUE && timestampNs > prevArT) {
            val dt = (timestampNs - prevArT) * 1e-9
            if (dt in 1e-4..0.2) {
                var v = (pose.position - pp) / dt
                val sp = v.length()
                if (sp > 5.0) v = v * (5.0 / sp)
                velocity = velocity.lerp(v, 0.5)
            } else {
                velocity = Vector3.ZERO
            }
            // Diagnostic: compare AR rotation increment with the gyro increment.
            val pq = prevArQ
            val pd = prevDevQAtAr
            if (pq != null && pd != null && devQ != null) {
                val arDelta = pq.conjugate() * pose.rotation
                val imuDelta = cameraDelta(pd, devQ)
                val err = Math.toDegrees(arDelta.angleTo(imuDelta))
                imuArDisagreementDeg = imuArDisagreementDeg * 0.95 + err * 0.05
            }
        }
        prevArT = timestampNs
        prevArPos = pose.position
        prevArQ = pose.rotation
        prevDevQAtAr = devQ
        baseT = timestampNs
        basePose = pose
        baseDeviceQ = devQ
    }

    private fun cameraDelta(from: Quaternion, to: Quaternion): Quaternion {
        val dDev = from.conjugate() * to
        return (deviceToCamera.conjugate() * dDev * deviceToCamera).normalized()
    }

    data class Prediction(val pose: Pose3D, val flags: Int, val ageNs: Long)

    /**
     * Predicts the camera pose (world frame) at [t]. Returns null when no ARCore pose has ever
     * been observed.
     */
    fun predict(t: Long): Prediction? {
        val bp = basePose ?: return null
        val age = t - baseT
        var flags = 0
        val bq = baseDeviceQ
        val dq = deviceOrientationAt(t)
        val rot = if (bq != null && dq != null && age != 0L) {
            flags = flags or SampleFlags.IMU_PROPAGATED
            (bp.rotation * cameraDelta(bq, dq)).normalized()
        } else bp.rotation
        val pos = if (!baseTracking) {
            flags = flags or SampleFlags.POSITION_HELD
            bp.position
        } else if (age > 0) {
            val dtExtra = min(age, maxExtrapolationNs) * 1e-9
            if (age > maxExtrapolationNs) flags = flags or SampleFlags.POSITION_HELD
            bp.position + velocity * dtExtra
        } else bp.position
        if (age == 0L) flags = flags or SampleFlags.AR_POSE
        return Prediction(Pose3D(pos, rot), flags, age)
    }
}
