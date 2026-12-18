package com.cameratrack.core.math

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.round
import kotlin.math.sqrt

/** Rotation orders, named by the order in which the elementary rotations are applied (extrinsic). */
enum class EulerOrder(val first: Int, val second: Int, val third: Int) {
    /** R = Rz * Ry * Rx (Blender "XYZ", FBX eEulerXYZ). */
    XYZ(0, 1, 2),
    XZY(0, 2, 1),
    YXZ(1, 0, 2),
    YZX(1, 2, 0),
    /** R = Ry * Rx * Rz (Unity's order). */
    ZXY(2, 0, 1),
    /** R = Rx * Ry * Rz. */
    ZYX(2, 1, 0);

    /** True when (first, second, third) is an even permutation of (0,1,2). */
    val isEven: Boolean get() = (second - first + 3) % 3 == 1
}

/** Euler angle triple in radians, applied in [order]: angle a about the first axis, etc. */
data class EulerAngles(val a: Double, val b: Double, val c: Double, val order: EulerOrder) {
    /** Angles re-ordered to X,Y,Z axis slots. */
    fun toXYZ(): DoubleArray {
        val out = DoubleArray(3)
        out[order.first] = a; out[order.second] = b; out[order.third] = c
        return out
    }
}

/**
 * Display convention used in the UI and in the CSV "convenience" columns:
 *  - yaw: rotation about +Y (up), positive = turning left
 *  - pitch: rotation about +X (right), positive = looking up
 *  - roll: rotation about +Z (backwards), positive = top of the camera tilting left
 * Composition: R = Ry(yaw) * Rx(pitch) * Rz(roll)  (EulerOrder.ZXY).
 */
data class PitchYawRoll(val pitchDeg: Double, val yawDeg: Double, val rollDeg: Double)

object TransformUtils {

    const val RAD2DEG = 180.0 / PI
    const val DEG2RAD = PI / 180.0

    fun axisRotation(axis: Int, angle: Double): Quaternion = Quaternion.fromAxisAngle(
        when (axis) {
            0 -> Vector3.UNIT_X; 1 -> Vector3.UNIT_Y; else -> Vector3.UNIT_Z
        }, angle
    )

    fun fromEuler(e: EulerAngles): Quaternion =
        (axisRotation(e.order.third, e.c) * axisRotation(e.order.second, e.b) * axisRotation(e.order.first, e.a)).normalized()

    /**
     * Decomposes a rotation into Tait–Bryan angles: R = R_third(c) * R_second(b) * R_first(a).
     */
    fun toEuler(q: Quaternion, order: EulerOrder): EulerAngles = toEuler(q.normalized().toMatrix3(), order)

    fun toEuler(r: Matrix3, order: EulerOrder): EulerAngles {
        val i = order.first
        val j = order.second
        val k = order.third
        val sign = if (order.isEven) 1.0 else -1.0
        val sb = (-sign * r[k, i]).coerceIn(-1.0, 1.0)
        val b = asin(sb)
        val a: Double
        val c: Double
        if (abs(sb) < 0.9999999) {
            a = atan2(sign * r[k, j], r[k, k])
            c = atan2(sign * r[j, i], r[i, i])
        } else {
            // Gimbal lock: only a ± c is determined; put everything in a.
            c = 0.0
            a = atan2(-sign * r[j, k], r[j, j])
        }
        return EulerAngles(a, b, c, order)
    }

    private fun wrapNear(angle: Double, ref: Double): Double {
        val twoPi = 2 * PI
        return angle + twoPi * round((ref - angle) / twoPi)
    }

    /**
     * Returns the Euler triple equivalent to [e] that is closest to [prev]; used to produce
     * continuous animation curves without 360° flips.
     */
    fun compatibleEuler(e: EulerAngles, prev: EulerAngles): EulerAngles {
        val c1 = EulerAngles(wrapNear(e.a, prev.a), wrapNear(e.b, prev.b), wrapNear(e.c, prev.c), e.order)
        val c2 = EulerAngles(
            wrapNear(e.a + PI, prev.a), wrapNear(PI - e.b, prev.b), wrapNear(e.c + PI, prev.c), e.order
        )
        fun dist(x: EulerAngles) = abs(x.a - prev.a) + abs(x.b - prev.b) + abs(x.c - prev.c)
        return if (dist(c2) < dist(c1)) c2 else c1
    }

    fun toPitchYawRoll(q: Quaternion): PitchYawRoll {
        val e = toEuler(q, EulerOrder.ZXY) // R = Ry(yaw) Rx(pitch) Rz(roll)
        return PitchYawRoll(pitchDeg = e.b * RAD2DEG, yawDeg = e.c * RAD2DEG, rollDeg = e.a * RAD2DEG)
    }

    fun fromPitchYawRoll(pitchDeg: Double, yawDeg: Double, rollDeg: Double): Quaternion =
        fromEuler(EulerAngles(rollDeg * DEG2RAD, pitchDeg * DEG2RAD, yawDeg * DEG2RAD, EulerOrder.ZXY))

    /**
     * Relative pose of [current] with respect to [reference]: T_rel = inverse(T_ref) * T_cur.
     */
    fun relativePose(reference: Pose3D, current: Pose3D): Pose3D = reference.inverse() * current

    /**
     * Rotation that levels a frame whose orientation in a gravity-aligned (Y-up) world is
     * [worldRotation]: returns L such that L * (frame-relative quantities) are expressed in a
     * frame with the same heading (yaw) but zero pitch/roll. L = inverse(yaw(q)) * q.
     */
    fun levelingRotation(worldRotation: Quaternion): Quaternion {
        // Heading = yaw of the camera's Ry(yaw)·Rx(pitch)·Rz(roll) decomposition.
        val e = toEuler(worldRotation, EulerOrder.ZXY)
        val yaw = axisRotation(1, e.c)
        return (yaw.conjugate() * worldRotation).normalized()
    }

    fun clamp01(v: Double) = v.coerceIn(0.0, 1.0)

    fun hypot3(x: Double, y: Double, z: Double) = sqrt(x * x + y * y + z * z)
}
