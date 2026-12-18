package com.cameratrack.core.math

import kotlin.math.abs

/** Row-major 3x3 matrix. */
class Matrix3(val m: DoubleArray) {
    init {
        require(m.size == 9)
    }

    operator fun get(r: Int, c: Int) = m[r * 3 + c]

    operator fun times(o: Matrix3): Matrix3 {
        val r = DoubleArray(9)
        for (i in 0 until 3) for (j in 0 until 3) {
            var s = 0.0
            for (k in 0 until 3) s += this[i, k] * o[k, j]
            r[i * 3 + j] = s
        }
        return Matrix3(r)
    }

    operator fun times(v: Vector3) = Vector3(
        m[0] * v.x + m[1] * v.y + m[2] * v.z,
        m[3] * v.x + m[4] * v.y + m[5] * v.z,
        m[6] * v.x + m[7] * v.y + m[8] * v.z
    )

    fun transpose() = Matrix3(doubleArrayOf(m[0], m[3], m[6], m[1], m[4], m[7], m[2], m[5], m[8]))

    fun determinant(): Double =
        m[0] * (m[4] * m[8] - m[5] * m[7]) -
            m[1] * (m[3] * m[8] - m[5] * m[6]) +
            m[2] * (m[3] * m[7] - m[4] * m[6])

    fun column(c: Int) = Vector3(this[0, c], this[1, c], this[2, c])

    fun approxEquals(o: Matrix3, eps: Double = 1e-9) = m.indices.all { abs(m[it] - o.m[it]) <= eps }

    override fun toString() = (0 until 3).joinToString("\n") { r -> (0 until 3).joinToString(" ") { "%.6f".format(this[r, it]) } }

    companion object {
        val IDENTITY = Matrix3(doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0))
        fun fromColumns(c0: Vector3, c1: Vector3, c2: Vector3) = Matrix3(
            doubleArrayOf(c0.x, c1.x, c2.x, c0.y, c1.y, c2.y, c0.z, c1.z, c2.z)
        )
        fun fromRows(r0: Vector3, r1: Vector3, r2: Vector3) = Matrix3(
            doubleArrayOf(r0.x, r0.y, r0.z, r1.x, r1.y, r1.z, r2.x, r2.y, r2.z)
        )
    }
}

/**
 * 4x4 homogeneous transform, stored column-major (OpenGL layout) so it can be handed directly
 * to GLES uniforms.
 */
class Matrix4(val m: DoubleArray = identityArray()) {
    init {
        require(m.size == 16)
    }

    /** Element at row r, column c. */
    operator fun get(r: Int, c: Int) = m[c * 4 + r]

    operator fun times(o: Matrix4): Matrix4 {
        val r = DoubleArray(16)
        for (c in 0 until 4) for (row in 0 until 4) {
            var s = 0.0
            for (k in 0 until 4) s += this[row, k] * o[k, c]
            r[c * 4 + row] = s
        }
        return Matrix4(r)
    }

    fun transformPoint(v: Vector3) = Vector3(
        this[0, 0] * v.x + this[0, 1] * v.y + this[0, 2] * v.z + this[0, 3],
        this[1, 0] * v.x + this[1, 1] * v.y + this[1, 2] * v.z + this[1, 3],
        this[2, 0] * v.x + this[2, 1] * v.y + this[2, 2] * v.z + this[2, 3]
    )

    fun translation() = Vector3(this[0, 3], this[1, 3], this[2, 3])

    fun rotation3() = Matrix3(
        doubleArrayOf(
            this[0, 0], this[0, 1], this[0, 2],
            this[1, 0], this[1, 1], this[1, 2],
            this[2, 0], this[2, 1], this[2, 2]
        )
    )

    /** Inverse of a rigid transform (rotation + translation only). */
    fun rigidInverse(): Matrix4 {
        val rt = rotation3().transpose()
        val t = rt * translation()
        return compose(rt, -t)
    }

    fun approxEquals(o: Matrix4, eps: Double = 1e-9) = m.indices.all { abs(m[it] - o.m[it]) <= eps }

    fun toFloatArray(): FloatArray = FloatArray(16) { m[it].toFloat() }

    companion object {
        fun identityArray() = doubleArrayOf(
            1.0, 0.0, 0.0, 0.0,
            0.0, 1.0, 0.0, 0.0,
            0.0, 0.0, 1.0, 0.0,
            0.0, 0.0, 0.0, 1.0
        )

        val IDENTITY = Matrix4()

        fun compose(r: Matrix3, t: Vector3): Matrix4 {
            val a = DoubleArray(16)
            for (row in 0 until 3) for (c in 0 until 3) a[c * 4 + row] = r[row, c]
            a[12] = t.x; a[13] = t.y; a[14] = t.z; a[15] = 1.0
            return Matrix4(a)
        }

        fun translation(t: Vector3) = compose(Matrix3.IDENTITY, t)
    }
}
