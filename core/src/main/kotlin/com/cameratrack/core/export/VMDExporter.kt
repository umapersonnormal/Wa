package com.cameratrack.core.export

import com.cameratrack.core.math.EulerAngles
import com.cameratrack.core.math.EulerOrder
import com.cameratrack.core.math.Matrix3
import com.cameratrack.core.math.Quaternion
import com.cameratrack.core.math.TransformUtils
import com.cameratrack.core.math.Vector3
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.atan
import kotlin.math.roundToInt
import kotlin.math.tan

/**
 * VMD (Vocaloid Motion Data, MikuMikuDance) camera motion export.
 *
 * The conversion follows the MMD camera rig convention used by mmd_tools (Blender add-on,
 * `core/camera.py` + `core/vmd/exporter.py`), so a file written here imports in mmd_tools exactly
 * like a camera baked by mmd_tools itself, and plays in MikuMikuDance / MikuMikuMoving / nanoem:
 *
 *  - MMD camera = a pivot ("target") with Euler rotation (Blender order YXZ, i.e. R = Rz·Rx·Ry)
 *    and a camera placed at `distance` along the pivot's local Y axis (negative = behind),
 *    looking at the pivot.
 *  - From a camera pose in Blender space (Z-up):
 *      pivotRotation = R_cam · Rx(−90°)          → Euler YXZ (rx, ry, rz)
 *      pivot          = camPos − distance · (R_cam · (0,0,−1))
 *  - VMD stores Blender values with Y/Z swapped and divided by the MMD unit:
 *      location = (x, z, y) / unit,  rotation = (rx, rz, ry),  distance / unit
 *    with unit = 0.08 m per MMD unit (mmd_tools' default import scale).
 *  - View angle = vertical field of view in whole degrees (MMD's own resolution).
 *  - MMD runs at 30 fps: one key per MMD frame, linear interpolation (20,20)-(107,107).
 *
 * Recording → Blender: (x, y, z) → (x, −z, y); camera-local axes are identical (look −Z, up +Y).
 */
object VMDExporter {

    /** MMD animation rate; VMD frame numbers are always 30 fps frames. */
    const val MMD_FPS = 30.0
    /** Metres per MMD unit (mmd_tools default scale 0.08). */
    const val DEFAULT_MMD_UNIT_M = 0.08

    private val SIGNATURE = "Vocaloid Motion Data 0002".toByteArray(Charsets.US_ASCII)
    /** "カメラ・照明" (camera/light) in Shift-JIS (cp932): the model name MMD uses for camera motion. */
    private val CAMERA_MODEL_NAME = intArrayOf(131, 74, 131, 129, 131, 137, 129, 69, 143, 198, 150, 190).map { it.toByte() }.toByteArray()
    /** Linear interpolation curve for one channel, stored as x1, x2, y1, y2. */
    private val LINEAR = byteArrayOf(20, 107, 20, 107)
    const val HEADER_SIZE = 30 + 20
    const val CAMERA_KEY_SIZE = 4 + 4 + 12 + 12 + 24 + 4 + 1 // 61

    private val BLENDER_FROM_RECORDING = Matrix3.fromRows(Vector3(1.0, 0.0, 0.0), Vector3(0.0, 0.0, -1.0), Vector3(0.0, 1.0, 0.0))
    /** Rx(−90°): mmd_tools' `matrix_rotation` (camera → pivot frame). */
    private val RX_MINUS_90 = Matrix3.fromRows(Vector3(1.0, 0.0, 0.0), Vector3(0.0, 0.0, 1.0), Vector3(0.0, -1.0, 0.0))

    data class Key(
        val frame: Int,
        /** MMD units, VMD axis order (x, y-up, z). */
        val location: FloatArray,
        /** Radians, VMD order (rx, ry, rz). */
        val rotation: FloatArray,
        val distance: Float,
        val viewAngleDeg: Int,
        val perspective: Boolean = true,
        val interpolation: ByteArray = ByteArray(24) { LINEAR[it % 4] }
    )

    data class Options(
        /** Vertical field of view in degrees. */
        val verticalFovDeg: Double,
        /** Metres per MMD unit. */
        val mmdUnitMeters: Double = DEFAULT_MMD_UNIT_M,
        /** Camera-to-pivot distance in metres (0 = pivot at the camera). */
        val targetDistanceMeters: Double = 0.0,
        /** Additional world scale (ExportSettings.scaleMultiplier). */
        val scale: Double = 1.0
    )

    fun verticalFov(horizontalFovDeg: Double, aspectWidth: Int, aspectHeight: Int): Double {
        val aspect = aspectWidth.toDouble() / aspectHeight
        return Math.toDegrees(2.0 * atan(tan(Math.toRadians(horizontalFovDeg / 2.0)) / aspect))
    }

    /** Builds the VMD keys from frames that were resampled at [MMD_FPS]. */
    fun keys(frames: List<ExportFrame>, o: Options): List<Key> {
        require(o.mmdUnitMeters > 0) { "Invalid MMD unit" }
        val angle = o.verticalFovDeg.roundToInt().coerceIn(1, 179)
        val dist = -kotlin.math.abs(o.targetDistanceMeters)
        var prev: EulerAngles? = null
        return frames.map { f ->
            val rCam = BLENDER_FROM_RECORDING * f.pose.rotation.normalized().toMatrix3()
            val pos = (BLENDER_FROM_RECORDING * f.pose.position) * o.scale
            val look = rCam * Vector3(0.0, 0.0, -1.0)
            val pivot = pos - look * dist
            var e = TransformUtils.toEuler(rCam * RX_MINUS_90, EulerOrder.YXZ)
            prev?.let { e = TransformUtils.compatibleEuler(e, it) } // MMD interpolates Euler values: no ±180° jumps
            prev = e
            val xyz = e.toXYZ() // Blender rotation_euler (rx, ry, rz)
            val u = o.mmdUnitMeters
            Key(
                frame = f.frameIndex,
                location = floatArrayOf((pivot.x / u).toFloat(), (pivot.z / u).toFloat(), (pivot.y / u).toFloat()),
                rotation = floatArrayOf(xyz[0].toFloat(), xyz[2].toFloat(), xyz[1].toFloat()),
                distance = (dist / u).toFloat(),
                viewAngleDeg = angle
            )
        }
    }

    fun write(keys: List<Key>): ByteArray {
        val size = HEADER_SIZE + 4 + 4 + 4 + keys.size * CAMERA_KEY_SIZE + 4 + 4 + 4
        val b = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        b.put(SIGNATURE.copyOf(30))
        b.put(CAMERA_MODEL_NAME.copyOf(20))
        b.putInt(0) // bone keys
        b.putInt(0) // morph keys
        b.putInt(keys.size)
        for (k in keys) {
            b.putInt(k.frame)
            b.putFloat(k.distance)
            k.location.forEach { b.putFloat(it) }
            k.rotation.forEach { b.putFloat(it) }
            b.put(k.interpolation)
            b.putInt(k.viewAngleDeg)
            b.put(if (k.perspective) 0 else 1) // MMD: 0 = perspective ON
        }
        b.putInt(0) // light keys
        b.putInt(0) // self-shadow keys
        b.putInt(0) // property (visibility / IK) keys
        return b.array()
    }

    fun export(frames: List<ExportFrame>, o: Options): ByteArray = write(keys(frames, o))

    /** Parses the camera section of a VMD file (validation and tests). */
    fun readCameraKeys(bytes: ByteArray): List<Key> {
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val sig = ByteArray(30).also { b.get(it) }
        require(String(sig, Charsets.US_ASCII).startsWith("Vocaloid Motion Data 0002")) { "Not a VMD file" }
        b.position(b.position() + 20)
        val bones = b.int
        b.position(b.position() + bones * (15 + 4 + 12 + 16 + 64))
        val morphs = b.int
        b.position(b.position() + morphs * (15 + 4 + 4))
        val n = b.int
        return List(n) {
            val frame = b.int
            val dist = b.float
            val loc = FloatArray(3) { b.float }
            val rot = FloatArray(3) { b.float }
            val interp = ByteArray(24).also { b.get(it) }
            val angle = b.int
            val persp = b.get().toInt() == 0
            Key(frame, loc, rot, dist, angle, persp, interp)
        }
    }

    /** Reconstructs the camera pose (recording frame, metres) from a key: inverse of [keys]. */
    fun cameraPose(k: Key, o: Options): Pair<Vector3, Quaternion> {
        val u = o.mmdUnitMeters
        val pivot = Vector3(k.location[0] * u, k.location[2] * u, k.location[1] * u)
        val rPivot = TransformUtils.fromEuler(EulerAngles(k.rotation[2].toDouble(), k.rotation[0].toDouble(), k.rotation[1].toDouble(), EulerOrder.YXZ))
        val rCam = rPivot.toMatrix3() * RX_MINUS_90.transpose()
        val look = rCam * Vector3(0.0, 0.0, -1.0)
        val pos = pivot + look * (k.distance * u)
        val back = BLENDER_FROM_RECORDING.transpose()
        return Pair((back * pos) * (1.0 / o.scale), Quaternion.fromMatrix3(back * rCam))
    }
}
