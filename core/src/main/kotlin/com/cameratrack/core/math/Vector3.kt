package com.cameratrack.core.math

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Immutable 3D vector (double precision). Units are metres unless stated otherwise.
 */
data class Vector3(val x: Double, val y: Double, val z: Double) {

    operator fun plus(o: Vector3) = Vector3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vector3) = Vector3(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Double) = Vector3(x * s, y * s, z * s)
    operator fun div(s: Double) = Vector3(x / s, y / s, z / s)
    operator fun unaryMinus() = Vector3(-x, -y, -z)

    infix fun dot(o: Vector3): Double = x * o.x + y * o.y + z * o.z

    infix fun cross(o: Vector3) = Vector3(
        y * o.z - z * o.y,
        z * o.x - x * o.z,
        x * o.y - y * o.x
    )

    fun lengthSquared(): Double = x * x + y * y + z * z
    fun length(): Double = sqrt(lengthSquared())

    fun normalized(): Vector3 {
        val l = length()
        return if (l < 1e-12) ZERO else Vector3(x / l, y / l, z / l)
    }

    fun distanceTo(o: Vector3): Double = (this - o).length()

    fun lerp(o: Vector3, t: Double) = Vector3(x + (o.x - x) * t, y + (o.y - y) * t, z + (o.z - z) * t)

    fun approxEquals(o: Vector3, eps: Double = 1e-9): Boolean =
        abs(x - o.x) <= eps && abs(y - o.y) <= eps && abs(z - o.z) <= eps

    operator fun get(i: Int): Double = when (i) {
        0 -> x; 1 -> y; 2 -> z
        else -> throw IndexOutOfBoundsException("Vector3 index $i")
    }

    fun toFloatArray() = floatArrayOf(x.toFloat(), y.toFloat(), z.toFloat())

    override fun toString(): String = "(%.6f, %.6f, %.6f)".format(x, y, z)

    companion object {
        val ZERO = Vector3(0.0, 0.0, 0.0)
        val UNIT_X = Vector3(1.0, 0.0, 0.0)
        val UNIT_Y = Vector3(0.0, 1.0, 0.0)
        val UNIT_Z = Vector3(0.0, 0.0, 1.0)
        fun of(f: FloatArray, offset: Int = 0) =
            Vector3(f[offset].toDouble(), f[offset + 1].toDouble(), f[offset + 2].toDouble())
    }
}
