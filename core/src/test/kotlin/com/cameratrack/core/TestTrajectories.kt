package com.cameratrack.core

import com.cameratrack.core.math.Pose3D
import com.cameratrack.core.math.Quaternion
import com.cameratrack.core.math.TransformUtils
import com.cameratrack.core.math.Vector3
import com.cameratrack.core.recording.MotionSample
import com.cameratrack.core.tracking.SampleFlags
import com.cameratrack.core.tracking.TrackingStatus
import kotlin.math.PI
import kotlin.math.sin

/** Synthetic ground-truth trajectories used ONLY by tests (the app never uses predefined motion). */
object TestTrajectories {

    fun samples(rateHz: Double, seconds: Double, pose: (Double) -> Pose3D, flags: (Double) -> Int = { SampleFlags.AR_POSE }): List<MotionSample> {
        val n = (seconds * rateHz).toInt() + 1
        return (0 until n).map { i ->
            val t = i / rateHz
            MotionSample.create(
                timestampNs = 5_000_000_000L + (t * 1e9).toLong(),
                sessionTimeNs = (t * 1e9).toLong(),
                pose = pose(t),
                linAcc = Vector3.ZERO, angVel = Vector3.ZERO,
                trackingState = TrackingStatus.TRACKING.code, flags = flags(t), confidence = 1.0, frameSequence = i.toLong()
            )
        }
    }

    /** Walk forward 2 m, while yawing left 90° and tilting, then rising 0.5 m. */
    val walkAndTurn: (Double) -> Pose3D = { t ->
        val u = (t / 4.0).coerceIn(0.0, 1.0)
        val pos = Vector3(0.3 * sin(u * PI), 0.5 * u * u, -2.0 * u)
        val rot = TransformUtils.fromPitchYawRoll(pitchDeg = -15.0 * sin(u * PI), yawDeg = 90.0 * u, rollDeg = 5.0 * sin(2 * u * PI))
        Pose3D(pos, rot)
    }

    val forwardOnly: (Double) -> Pose3D = { t -> Pose3D(Vector3(0.0, 0.0, -0.5 * t), Quaternion.IDENTITY) }
    val rightOnly: (Double) -> Pose3D = { t -> Pose3D(Vector3(0.5 * t, 0.0, 0.0), Quaternion.IDENTITY) }
    val upOnly: (Double) -> Pose3D = { t -> Pose3D(Vector3(0.0, 0.25 * t, 0.0), Quaternion.IDENTITY) }
    val yawLeft: (Double) -> Pose3D = { t -> Pose3D(Vector3.ZERO, Quaternion.fromAxisAngle(Vector3.UNIT_Y, Math.toRadians(45.0 * t))) }
    val tiltUp: (Double) -> Pose3D = { t -> Pose3D(Vector3.ZERO, Quaternion.fromAxisAngle(Vector3.UNIT_X, Math.toRadians(20.0 * t))) }
    val rollRight: (Double) -> Pose3D = { t -> Pose3D(Vector3.ZERO, Quaternion.fromAxisAngle(Vector3.UNIT_Z, Math.toRadians(-20.0 * t))) }
    /** Full 360° turn twice: exercises Euler unwrapping. */
    val spin: (Double) -> Pose3D = { t -> Pose3D(Vector3(0.0, 0.0, -0.2 * t), Quaternion.fromAxisAngle(Vector3.UNIT_Y, 2 * PI * t / 2.0)) }
}
