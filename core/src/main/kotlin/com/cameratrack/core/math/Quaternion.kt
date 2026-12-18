package com.cameratrack.core.math

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Unit quaternion (Hamilton convention, x,y,z vector part, w scalar part) representing an
 * active rotation. `a * b` applies `b` first, then `a` (same as matrix product).
 *
 * Quaternions are the authoritative rotation representation everywhere in CameraTrack Studio;
 * Euler angles are only derived for display and export.
 */
data class Quaternion(val x: Double, val y: Double, val z: Double, val w: Double) {

    operator fun times(q: Quaternion) = Quaternion(
        w * q.x + x * q.w + y * q.z - z * q.y,
        w * q.y - x * q.z + y * q.w + z * q.x,
        w * q.z + x * q.y - y * q.x + z * q.w,
        w * q.w - x * q.x - y * q.y - z * q.z
    )

    operator fun unaryMinus() = Quaternion(-x, -y, -z, -w)

    fun conjugate() = Quaternion(-x, -y, -z, w)

    fun normSquared() = x * x + y * y + z * z + w * w
    fun norm() = sqrt(normSquared())

    fun inverse(): Quaternion {
        val n = normSquared()
        require(n > 1e-20) { "Cannot invert zero quaternion" }
        return Quaternion(-x / n, -y / n, -z / n, w / n)
    }

    fun normalized(): Quaternion {
        val n = norm()
        require(n > 1e-20) { "Cannot normalize zero quaternion" }
        return Quaternion(x / n, y / n, z / n, w / n)
    }

    infix fun dot(q: Quaternion) = x * q.x + y * q.y + z * q.z + w * q.w

    /** Rotates vector v by this (unit) quaternion. */
    fun rotate(v: Vector3): Vector3 {
        // v' = v + 2w(u x v) + 2 u x (u x v)
        val tx = 2.0 * (y * v.z - z * v.y)
        val ty = 2.0 * (z * v.x - x * v.z)
        val tz = 2.0 * (x * v.y - y * v.x)
        return Vector3(
            v.x + w * tx + (y * tz - z * ty),
            v.y + w * ty + (z * tx - x * tz),
            v.z + w * tz + (x * ty - y * tx)
        )
    }

    /** Returns the equivalent quaternion in the same hemisphere as [ref] (q and -q are the same rotation). */
    fun alignedWith(ref: Quaternion): Quaternion = if (dot(ref) < 0) -this else this

    /** Smallest rotation angle (radians, 0..PI) between this and [q]. */
    fun angleTo(q: Quaternion): Double {
        val d = abs(this.normalized() dot q.normalized()).coerceAtMost(1.0)
        return 2.0 * acos(d)
    }

    fun approxEquals(q: Quaternion, eps: Double = 1e-9): Boolean {
        val d = abs(this dot q)
        return abs(1.0 - d) <= eps
    }

    fun isFinite() = x.isFinite() && y.isFinite() && z.isFinite() && w.isFinite()

    /** Rotation matrix (3x3, row-major). */
    fun toMatrix3(): Matrix3 {
        val xx = x * x; val yy = y * y; val zz = z * z
        val xy = x * y; val xz = x * z; val yz = y * z
        val wx = w * x; val wy = w * y; val wz = w * z
        return Matrix3(
            doubleArrayOf(
                1 - 2 * (yy + zz), 2 * (xy - wz), 2 * (xz + wy),
                2 * (xy + wz), 1 - 2 * (xx + zz), 2 * (yz - wx),
                2 * (xz - wy), 2 * (yz + wx), 1 - 2 * (xx + yy)
            )
        )
    }

    /** Axis-angle (axis normalized, angle radians in 0..2PI). */
    fun toAxisAngle(): Pair<Vector3, Double> {
        val q = if (w < 0) -normalized() else normalized()
        val angle = 2.0 * acos(q.w.coerceIn(-1.0, 1.0))
        val s = sqrt(1.0 - q.w * q.w)
        val axis = if (s < 1e-9) Vector3.UNIT_X else Vector3(q.x / s, q.y / s, q.z / s)
        return axis to angle
    }

    override fun toString(): String = "Q(%.6f, %.6f, %.6f, %.6f)".format(x, y, z, w)

    companion object {
        val IDENTITY = Quaternion(0.0, 0.0, 0.0, 1.0)

        fun fromAxisAngle(axis: Vector3, angleRad: Double): Quaternion {
            val a = axis.normalized()
            val h = angleRad * 0.5
            val s = sin(h)
            return Quaternion(a.x * s, a.y * s, a.z * s, cos(h))
        }

        /**
         * Rotation from a rotation vector (axis * angle), e.g. angular velocity * dt.
         * Uses a Taylor expansion for tiny angles for numerical stability.
         */
        fun fromRotationVector(rx: Double, ry: Double, rz: Double): Quaternion {
            val theta2 = rx * rx + ry * ry + rz * rz
            val theta = sqrt(theta2)
            val half = theta * 0.5
            val k: Double
            val w: Double
            if (theta < 1e-8) {
                k = 0.5 - theta2 / 48.0
                w = 1.0 - theta2 / 8.0
            } else {
                k = sin(half) / theta
                w = cos(half)
            }
            return Quaternion(rx * k, ry * k, rz * k, w)
        }

        fun fromMatrix3(m: Matrix3): Quaternion {
            val a = m.m
            val m00 = a[0]; val m01 = a[1]; val m02 = a[2]
            val m10 = a[3]; val m11 = a[4]; val m12 = a[5]
            val m20 = a[6]; val m21 = a[7]; val m22 = a[8]
            val trace = m00 + m11 + m22
            val q = if (trace > 0) {
                val s = sqrt(trace + 1.0) * 2.0
                Quaternion((m21 - m12) / s, (m02 - m20) / s, (m10 - m01) / s, 0.25 * s)
            } else if (m00 > m11 && m00 > m22) {
                val s = sqrt(1.0 + m00 - m11 - m22) * 2.0
                Quaternion(0.25 * s, (m01 + m10) / s, (m02 + m20) / s, (m21 - m12) / s)
            } else if (m11 > m22) {
                val s = sqrt(1.0 + m11 - m00 - m22) * 2.0
                Quaternion((m01 + m10) / s, 0.25 * s, (m12 + m21) / s, (m02 - m20) / s)
            } else {
                val s = sqrt(1.0 + m22 - m00 - m11) * 2.0
                Quaternion((m02 + m20) / s, (m12 + m21) / s, 0.25 * s, (m10 - m01) / s)
            }
            return q.normalized()
        }

        /**
         * Spherical linear interpolation along the shortest arc.
         */
        fun slerp(a: Quaternion, b0: Quaternion, t: Double): Quaternion {
            var b = b0
            var cosTheta = a dot b
            if (cosTheta < 0) {
                b = -b
                cosTheta = -cosTheta
            }
            if (cosTheta > 0.9995) {
                // Nearly identical: normalized lerp is accurate and avoids division by ~0.
                return Quaternion(
                    a.x + (b.x - a.x) * t,
                    a.y + (b.y - a.y) * t,
                    a.z + (b.z - a.z) * t,
                    a.w + (b.w - a.w) * t
                ).normalized()
            }
            val theta = acos(cosTheta.coerceIn(-1.0, 1.0))
            val sinTheta = sin(theta)
            val wa = sin((1 - t) * theta) / sinTheta
            val wb = sin(t * theta) / sinTheta
            return Quaternion(
                a.x * wa + b.x * wb,
                a.y * wa + b.y * wb,
                a.z * wa + b.z * wb,
                a.w * wa + b.w * wb
            ).normalized()
        }

        /**
         * Swing–twist decomposition: returns the twist component of [q] around [axis]
         * (normalized). q = swing * twist.
         */
        fun twist(q: Quaternion, axis: Vector3): Quaternion {
            val a = axis.normalized()
            val d = q.x * a.x + q.y * a.y + q.z * a.z
            val t = Quaternion(a.x * d, a.y * d, a.z * d, q.w)
            val n = t.norm()
            return if (n < 1e-12) IDENTITY else Quaternion(t.x / n, t.y / n, t.z / n, t.w / n)
        }

        /** Shortest rotation taking unit vector [from] onto unit vector [to]. */
        fun fromTo(from: Vector3, to: Vector3): Quaternion {
            val f = from.normalized()
            val t = to.normalized()
            val d = f dot t
            if (d > 1.0 - 1e-12) return IDENTITY
            if (d < -1.0 + 1e-12) {
                var axis = Vector3.UNIT_X cross f
                if (axis.length() < 1e-6) axis = Vector3.UNIT_Y cross f
                return fromAxisAngle(axis, Math.PI)
            }
            val c = f cross t
            return Quaternion(c.x, c.y, c.z, 1.0 + d).normalized()
        }

        fun yawAngleAboutY(q: Quaternion): Double {
            val tw = twist(q, Vector3.UNIT_Y)
            return 2.0 * atan2(tw.y, tw.w)
        }
    }
}
