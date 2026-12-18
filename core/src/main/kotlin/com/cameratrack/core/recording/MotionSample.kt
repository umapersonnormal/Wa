package com.cameratrack.core.recording

import com.cameratrack.core.math.Pose3D
import com.cameratrack.core.math.Quaternion
import com.cameratrack.core.math.TransformUtils
import com.cameratrack.core.math.Vector3

/**
 * One recorded motion sample. Position/rotation are relative to POSITION 1, in the recording
 * frame (camera frame at Position 1: +X right, +Y up, −Z forward; metres).
 *
 * The quaternion is authoritative; Euler angles are stored only for convenience and are always
 * derived from the quaternion at capture time.
 */
data class MotionSample(
    /** Monotonic capture timestamp (elapsedRealtimeNanos), ns. */
    val timestampNs: Long,
    /** Timeline time from the start of the recording, excluding paused intervals, ns. */
    val sessionTimeNs: Long,
    val px: Float, val py: Float, val pz: Float,
    val qx: Float, val qy: Float, val qz: Float, val qw: Float,
    /** Convenience Euler angles (degrees), see [TransformUtils.toPitchYawRoll]. */
    val pitchDeg: Float, val yawDeg: Float, val rollDeg: Float,
    val linAccX: Float, val linAccY: Float, val linAccZ: Float,
    val angVelX: Float, val angVelY: Float, val angVelZ: Float,
    val trackingState: Int,
    val flags: Int,
    val confidence: Float,
    val frameSequence: Long
) {
    val position get() = Vector3(px.toDouble(), py.toDouble(), pz.toDouble())
    val rotation get() = Quaternion(qx.toDouble(), qy.toDouble(), qz.toDouble(), qw.toDouble())
    val pose get() = Pose3D(position, rotation)

    companion object {
        fun create(
            timestampNs: Long,
            sessionTimeNs: Long,
            pose: Pose3D,
            linAcc: Vector3,
            angVel: Vector3,
            trackingState: Int,
            flags: Int,
            confidence: Double,
            frameSequence: Long
        ): MotionSample {
            val q = pose.rotation.normalized()
            val e = TransformUtils.toPitchYawRoll(q)
            return MotionSample(
                timestampNs, sessionTimeNs,
                pose.position.x.toFloat(), pose.position.y.toFloat(), pose.position.z.toFloat(),
                q.x.toFloat(), q.y.toFloat(), q.z.toFloat(), q.w.toFloat(),
                e.pitchDeg.toFloat(), e.yawDeg.toFloat(), e.rollDeg.toFloat(),
                linAcc.x.toFloat(), linAcc.y.toFloat(), linAcc.z.toFloat(),
                angVel.x.toFloat(), angVel.y.toFloat(), angVel.z.toFloat(),
                trackingState, flags, confidence.toFloat(), frameSequence
            )
        }
    }
}
