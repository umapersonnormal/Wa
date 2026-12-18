package com.cameratrack.core.tracking

import com.cameratrack.core.math.Quaternion
import com.cameratrack.core.math.Vector3
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * IMU orientation estimator operating in the Android device sensor frame
 * (X right, Y top of phone, Z out of the screen, in natural orientation).
 *
 * World frame: gravity-aligned, +Y up (same convention as the ARCore world frame); heading is
 * arbitrary (fixed at initialization) unless magnetometer heading aiding is enabled.
 *
 *  - Gyroscope rates are integrated with quaternion updates (no Euler integration).
 *  - Gyroscope bias is estimated whenever the device is detected stationary.
 *  - Roll/pitch drift is bounded with a complementary gravity correction from the
 *    accelerometer, applied only when the specific force magnitude is close to g.
 *  - Optional magnetometer heading aiding is applied only when the field looks undisturbed.
 *
 * Position is NOT estimated here: double-integrating accelerometer readings drifts by metres
 * within seconds and is deliberately not used as a position source.
 */
class OrientationTracker(
    /** Time constant of the gravity (tilt) correction, seconds. */
    var tiltCorrectionTau: Double = 2.0,
    /** Time constant of magnetometer heading correction, seconds. */
    var headingCorrectionTau: Double = 5.0,
    var useMagnetometer: Boolean = false
) {
    companion object {
        const val GRAVITY = 9.80665
        private const val STATIONARY_GYRO = 0.06       // rad/s
        private const val STATIONARY_ACC = 0.35        // m/s^2 deviation from g
        private const val STATIONARY_TIME_NS = 800_000_000L
        private const val MAX_DT_NS = 100_000_000L     // larger gaps are not integrated blindly
    }

    // Orientation device -> world, primitive storage to avoid allocation in the hot path.
    private var qx = 0.0; private var qy = 0.0; private var qz = 0.0; private var qw = 1.0
    var initialized = false
        private set

    var biasX = 0.0; private set
    var biasY = 0.0; private set
    var biasZ = 0.0; private set

    private var lastGyroNs = Long.MIN_VALUE
    private var stationarySinceNs = Long.MIN_VALUE
    var isStationary = false
        private set

    // latest accelerometer (device frame), m/s^2
    private var ax = 0.0; private var ay = 0.0; private var az = 0.0
    private var hasAccel = false

    // latest bias-corrected angular velocity (device frame), rad/s
    var wx = 0.0; private set
    var wy = 0.0; private set
    var wz = 0.0; private set

    private var refHeading = Double.NaN
    var magneticDisturbed = true
        private set

    /** Number of gyro intervals skipped because they exceeded MAX_DT (sensor interruptions). */
    var skippedIntervals = 0L
        private set

    fun orientation() = Quaternion(qx, qy, qz, qw)

    fun reset() {
        qx = 0.0; qy = 0.0; qz = 0.0; qw = 1.0
        initialized = false
        lastGyroNs = Long.MIN_VALUE
        stationarySinceNs = Long.MIN_VALUE
        refHeading = Double.NaN
    }

    fun onAccelerometer(x: Double, y: Double, z: Double) {
        ax = x; ay = y; az = z
        hasAccel = true
        if (!initialized) initializeFromGravity()
    }

    private fun initializeFromGravity() {
        val n = sqrt(ax * ax + ay * ay + az * az)
        if (n < 1.0) return
        // Rotation taking the measured "up" (device frame) onto world +Y.
        val q = Quaternion.fromTo(Vector3(ax / n, ay / n, az / n), Vector3.UNIT_Y)
        qx = q.x; qy = q.y; qz = q.z; qw = q.w
        initialized = true
    }

    /** Linear acceleration (gravity removed) in the device frame. */
    fun linearAccelerationDevice(): Vector3 {
        val up = orientation().conjugate().rotate(Vector3.UNIT_Y)
        return Vector3(ax - up.x * GRAVITY, ay - up.y * GRAVITY, az - up.z * GRAVITY)
    }

    /**
     * Integrates one gyroscope sample. Returns false when the interval was not integrated
     * (first sample, duplicate, out-of-order, or a gap larger than 100 ms).
     */
    fun onGyroscope(timestampNs: Long, rx: Double, ry: Double, rz: Double): Boolean {
        val prev = lastGyroNs
        if (prev != Long.MIN_VALUE && timestampNs <= prev) return false
        lastGyroNs = timestampNs
        wx = rx - biasX; wy = ry - biasY; wz = rz - biasZ
        if (prev == Long.MIN_VALUE) return false
        val dtNs = timestampNs - prev
        if (dtNs > MAX_DT_NS) {
            skippedIntervals++
            return false
        }
        val dt = dtNs * 1e-9
        updateStationary(timestampNs, rx, ry, rz, dt)

        // q <- q ⊗ exp(ω dt)
        val d = Quaternion.fromRotationVector(wx * dt, wy * dt, wz * dt)
        val nx = qw * d.x + qx * d.w + qy * d.z - qz * d.y
        val ny = qw * d.y - qx * d.z + qy * d.w + qz * d.x
        val nz = qw * d.z + qx * d.y - qy * d.x + qz * d.w
        val nw = qw * d.w - qx * d.x - qy * d.y - qz * d.z
        val inv = 1.0 / sqrt(nx * nx + ny * ny + nz * nz + nw * nw)
        qx = nx * inv; qy = ny * inv; qz = nz * inv; qw = nw * inv

        if (hasAccel) applyTiltCorrection(dt)
        return true
    }

    private fun updateStationary(t: Long, rx: Double, ry: Double, rz: Double, dt: Double) {
        val gx = rx - biasX; val gy = ry - biasY; val gz = rz - biasZ
        val gyroMag = sqrt(gx * gx + gy * gy + gz * gz)
        val accMag = sqrt(ax * ax + ay * ay + az * az)
        val calm = gyroMag < STATIONARY_GYRO && abs(accMag - GRAVITY) < STATIONARY_ACC
        if (!calm) {
            stationarySinceNs = Long.MIN_VALUE
            isStationary = false
            return
        }
        if (stationarySinceNs == Long.MIN_VALUE) stationarySinceNs = t
        isStationary = t - stationarySinceNs >= STATIONARY_TIME_NS
        if (isStationary) {
            val a = (dt / 2.0).coerceAtMost(0.05)
            biasX += (rx - biasX) * a
            biasY += (ry - biasY) * a
            biasZ += (rz - biasZ) * a
        }
    }

    private fun applyTiltCorrection(dt: Double) {
        val accMag = sqrt(ax * ax + ay * ay + az * az)
        if (abs(accMag - GRAVITY) > 1.5) return // dynamic motion: accelerometer is not a gravity reference
        val q = orientation()
        val predictedUp = q.conjugate().rotate(Vector3.UNIT_Y)
        val measuredUp = Vector3(ax / accMag, ay / accMag, az / accMag)
        val r = Quaternion.fromTo(measuredUp, predictedUp)
        val k = (dt / tiltCorrectionTau).coerceIn(0.0, 0.2)
        val partial = Quaternion.slerp(Quaternion.IDENTITY, r, k)
        val corrected = (q * partial).normalized()
        qx = corrected.x; qy = corrected.y; qz = corrected.z; qw = corrected.w
    }

    /**
     * Magnetometer aiding (µT, device frame). Only applied when enabled and the field magnitude
     * is within the plausible geomagnetic range; otherwise flagged as disturbed and ignored.
     */
    fun onMagnetometer(mx: Double, my: Double, mz: Double, dt: Double) {
        val mag = sqrt(mx * mx + my * my + mz * mz)
        magneticDisturbed = mag < 22.0 || mag > 70.0
        if (!useMagnetometer || magneticDisturbed || !initialized) return
        val q = orientation()
        val mw = q.rotate(Vector3(mx, my, mz))
        val horiz = sqrt(mw.x * mw.x + mw.z * mw.z)
        if (horiz < 5.0) return
        val heading = atan2(mw.x, -mw.z)
        if (refHeading.isNaN()) {
            refHeading = heading
            return
        }
        var err = heading - refHeading
        while (err > Math.PI) err -= 2 * Math.PI
        while (err < -Math.PI) err += 2 * Math.PI
        if (abs(err) > 0.6) return // implausible jump: likely local distortion
        val k = (dt / headingCorrectionTau).coerceIn(0.0, 0.1)
        // Rotate the estimate about world up so that the measured heading moves back toward the reference.
        val corr = Quaternion.fromAxisAngle(Vector3.UNIT_Y, err * k)
        val c = (corr * q).normalized()
        qx = c.x; qy = c.y; qz = c.z; qw = c.w
    }
}
