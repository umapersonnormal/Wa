package com.cameratrack.core.math

/**
 * Rigid-body pose: maps points from the local (child) frame into the parent frame:
 *   p_parent = rotation * p_local + position
 *
 * For a camera pose expressed in a world frame, `position` is the optical centre in world
 * coordinates and `rotation` takes camera-local axes into world axes.
 */
data class Pose3D(val position: Vector3, val rotation: Quaternion) {

    /** this ∘ other : first apply [other], then this. Equivalent to Matrix(this) * Matrix(other). */
    operator fun times(other: Pose3D) = Pose3D(
        position + rotation.rotate(other.position),
        (rotation * other.rotation).normalized()
    )

    fun inverse(): Pose3D {
        val qi = rotation.conjugate().normalized()
        return Pose3D(qi.rotate(-position), qi)
    }

    fun transformPoint(p: Vector3) = rotation.rotate(p) + position

    fun toMatrix4() = Matrix4.compose(rotation.toMatrix3(), position)

    fun approxEquals(o: Pose3D, posEps: Double = 1e-9, rotEps: Double = 1e-9) =
        position.approxEquals(o.position, posEps) && rotation.approxEquals(o.rotation, rotEps)

    fun isFinite() = position.x.isFinite() && position.y.isFinite() && position.z.isFinite() && rotation.isFinite()

    companion object {
        val IDENTITY = Pose3D(Vector3.ZERO, Quaternion.IDENTITY)

        fun fromMatrix4(m: Matrix4) = Pose3D(m.translation(), Quaternion.fromMatrix3(m.rotation3()))

        fun interpolate(a: Pose3D, b: Pose3D, t: Double) =
            Pose3D(a.position.lerp(b.position, t), Quaternion.slerp(a.rotation, b.rotation, t))
    }
}
