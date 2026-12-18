package com.cameratrack.core.export

import com.cameratrack.core.math.EulerAngles
import com.cameratrack.core.math.EulerOrder
import com.cameratrack.core.math.Matrix3
import com.cameratrack.core.math.Pose3D
import com.cameratrack.core.math.Quaternion
import com.cameratrack.core.math.TransformUtils
import com.cameratrack.core.math.Vector3
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * Coordinate systems used by CameraTrack Studio
 * ============================================
 *
 * 1. Android device frame (SensorEvent): +X right, +Y top of the phone, +Z out of the screen,
 *    in the device's natural (portrait) orientation.
 * 2. ARCore world frame: right-handed, +Y up (opposite gravity), arbitrary heading, metres.
 *    Camera poses use the OpenGL camera convention (+X right, +Y up, looking along −Z).
 *    We use Camera.getDisplayOrientedPose() so camera axes match the (landscape) screen.
 * 3. Recording frame (Position 1): the camera frame at RECENTER. Right-handed, +X right,
 *    +Y up, −Z forward, metres. Samples store T_rel = inverse(T_P1) * T_current.
 *    Optional "level horizon": pre-multiplied by L (pitch/roll at Position 1) so +Y is
 *    gravity-up while keeping the heading.
 * 4. Export frames (this class): a signed axis permutation M (world axes) and a camera-local
 *    remap L (target camera-local axes -> recording camera-local axes):
 *        p_target = M * p_rec * unitScale
 *        R_target = M * R_rec * L
 *    det(M)·det(L) must be +1 so that R_target is a proper rotation.
 */
@Serializable
enum class CoordinatePreset(val label: String) {
    /** Blender: Z-up, right-handed, −Y "front"; camera looks along local −Z, up +Y. */
    BLENDER("Blender (Z-up, right-handed)"),
    /** Unreal Engine: Z-up, left-handed, X forward, Y right; camera looks along +X; centimetres native. */
    UNREAL("Unreal Engine (Z-up, left-handed, X forward)"),
    /** Unity: Y-up, left-handed, Z forward; camera looks along +Z. */
    UNITY("Unity (Y-up, left-handed, Z forward)"),
    /** The recording frame itself (OpenGL / FBX-style Y-up, right-handed, camera looks −Z). */
    RECORDING_Y_UP("Y-up right-handed (OpenGL / recording frame)"),
    CUSTOM("Custom axis mapping")
}

/** Signed axis selector: which recording axis (0=X,1=Y,2=Z) and sign feeds an output axis. */
@Serializable
data class SignedAxis(val axis: Int, val sign: Int) {
    init {
        require(axis in 0..2 && (sign == 1 || sign == -1))
    }

    override fun toString() = (if (sign > 0) "+" else "-") + "XYZ"[axis]
}

@Serializable
data class CustomMapping(
    val outX: SignedAxis = SignedAxis(0, 1),
    val outY: SignedAxis = SignedAxis(1, 1),
    val outZ: SignedAxis = SignedAxis(2, 1),
    /** Target camera-local look direction, expressed as a target camera-local axis. */
    val cameraLook: SignedAxis = SignedAxis(2, -1),
    /** Target camera-local up direction. */
    val cameraUp: SignedAxis = SignedAxis(1, 1),
    val eulerOrder: EulerOrder = EulerOrder.XYZ
)

class CoordinateConverter(
    val preset: CoordinatePreset,
    /** Metres -> output unit multiplier (1 = m, 100 = cm, 1000 = mm), times any user scale. */
    val unitScale: Double = 1.0,
    custom: CustomMapping = CustomMapping()
) {
    val m: Matrix3
    val l: Matrix3
    val eulerOrder: EulerOrder

    init {
        when (preset) {
            CoordinatePreset.BLENDER -> {
                // (x, y, z)_rec -> (x, -z, y)_blender ; camera-local identical (look -Z, up +Y)
                m = Matrix3.fromRows(Vector3(1.0, 0.0, 0.0), Vector3(0.0, 0.0, -1.0), Vector3(0.0, 1.0, 0.0))
                l = Matrix3.IDENTITY
                eulerOrder = EulerOrder.XYZ
            }
            CoordinatePreset.UNREAL -> {
                // forward(-Z_rec) -> +X, right(+X_rec) -> +Y, up(+Y_rec) -> +Z
                m = Matrix3.fromRows(Vector3(0.0, 0.0, -1.0), Vector3(1.0, 0.0, 0.0), Vector3(0.0, 1.0, 0.0))
                // UE camera-local: X look, Y right, Z up  -> rec-local: -Z, +X, +Y
                l = Matrix3.fromColumns(Vector3(0.0, 0.0, -1.0), Vector3(1.0, 0.0, 0.0), Vector3(0.0, 1.0, 0.0))
                eulerOrder = EulerOrder.XYZ
            }
            CoordinatePreset.UNITY -> {
                m = Matrix3.fromRows(Vector3(1.0, 0.0, 0.0), Vector3(0.0, 1.0, 0.0), Vector3(0.0, 0.0, -1.0))
                // Unity camera-local: +Z look, +Y up, +X right -> rec-local: -Z, +Y, +X
                l = Matrix3.fromColumns(Vector3(1.0, 0.0, 0.0), Vector3(0.0, 1.0, 0.0), Vector3(0.0, 0.0, -1.0))
                eulerOrder = EulerOrder.ZXY
            }
            CoordinatePreset.RECORDING_Y_UP -> {
                m = Matrix3.IDENTITY
                l = Matrix3.IDENTITY
                eulerOrder = EulerOrder.ZXY
            }
            CoordinatePreset.CUSTOM -> {
                fun row(a: SignedAxis): Vector3 {
                    val v = DoubleArray(3); v[a.axis] = a.sign.toDouble()
                    return Vector3(v[0], v[1], v[2])
                }
                m = Matrix3.fromRows(row(custom.outX), row(custom.outY), row(custom.outZ))
                require(abs(abs(m.determinant()) - 1.0) < 1e-9) { "Custom mapping must use each axis exactly once" }
                // Build L from the target camera conventions: target look axis -> rec (0,0,-1), target up -> rec (0,1,0).
                val cols = arrayOfNulls<Vector3>(3)
                cols[custom.cameraLook.axis] = Vector3(0.0, 0.0, -1.0) * custom.cameraLook.sign.toDouble()
                require(custom.cameraUp.axis != custom.cameraLook.axis) { "Camera up and look must use different axes" }
                cols[custom.cameraUp.axis] = Vector3(0.0, 1.0, 0.0) * custom.cameraUp.sign.toDouble()
                val remaining = (0..2).first { cols[it] == null }
                // Choose the remaining column so that det(M)·det(L) = +1.
                val candidate = Vector3(1.0, 0.0, 0.0)
                cols[remaining] = candidate
                var lm = Matrix3.fromColumns(cols[0]!!, cols[1]!!, cols[2]!!)
                if (lm.determinant() * m.determinant() < 0) {
                    cols[remaining] = -candidate
                    lm = Matrix3.fromColumns(cols[0]!!, cols[1]!!, cols[2]!!)
                }
                l = lm
                eulerOrder = custom.eulerOrder
            }
        }
        require(abs(m.determinant() * l.determinant() - 1.0) < 1e-9) { "Improper conversion (mirror) for $preset" }
    }

    val isLeftHanded: Boolean get() = m.determinant() < 0

    fun convertPosition(p: Vector3): Vector3 = (m * p) * unitScale

    fun convertRotationMatrix(q: Quaternion): Matrix3 = m * q.normalized().toMatrix3() * l

    fun convertRotation(q: Quaternion): Quaternion = Quaternion.fromMatrix3(convertRotationMatrix(q))

    fun convert(p: Pose3D): Pose3D = Pose3D(convertPosition(p.position), convertRotation(p.rotation))

    /** Euler angles (radians) in the preset's rotation order. */
    fun euler(q: Quaternion): EulerAngles = TransformUtils.toEuler(convertRotationMatrix(q), eulerOrder)

    /**
     * Unreal FRotator (pitch, yaw, roll in degrees), computed exactly like UE's FMatrix::Rotator()
     * from the converted rotation matrix columns (X = forward, Y = right, Z = up).
     */
    fun unrealRotator(q: Quaternion): DoubleArray {
        require(preset == CoordinatePreset.UNREAL)
        val r = convertRotationMatrix(q)
        val xa = r.column(0); val ya = r.column(1); val za = r.column(2)
        val pitch = atan2(xa.z, sqrt(xa.x * xa.x + xa.y * xa.y))
        val yaw = atan2(xa.y, xa.x)
        val syAxis = Vector3(-kotlin.math.sin(yaw), kotlin.math.cos(yaw), 0.0)
        val roll = atan2(za dot syAxis, ya dot syAxis)
        return doubleArrayOf(Math.toDegrees(pitch), Math.toDegrees(yaw), Math.toDegrees(roll))
    }

    fun describe(): String = buildString {
        append(preset.label)
        append("; position = M·p·").append(unitScale)
        append("; M rows = [")
        append((0..2).joinToString("; ") { r -> (0..2).joinToString(",") { c -> "%.0f".format(m[r, c]) } })
        append("]; rotation = M·R·L, Euler order ").append(eulerOrder.name)
    }

    companion object {
        /** FBX world = recording frame (Y-up RH). FBX camera looks along local +X: L = Ry(+90°). */
        val FBX_CAMERA_LOCAL: Quaternion = Quaternion.fromAxisAngle(Vector3.UNIT_Y, Math.PI / 2)
    }
}
