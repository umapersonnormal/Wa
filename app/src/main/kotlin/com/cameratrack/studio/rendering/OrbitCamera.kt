package com.cameratrack.studio.rendering

import android.opengl.Matrix
import kotlin.math.cos
import kotlin.math.sin

/**
 * Viewport navigation camera (orbit / pan / zoom). Completely separate from the tracked virtual
 * camera: changing the view never touches tracking or recorded data.
 */
class OrbitCamera {
    enum class Preset { PERSPECTIVE, TOP, FRONT, SIDE }

    var yawDeg = 35f; private set
    var pitchDeg = 28f; private set
    var distance = 4f; private set
    private val target = floatArrayOf(0f, 0f, 0f)
    var follow = false

    val view = FloatArray(16)
    val proj = FloatArray(16)
    val eye = FloatArray(3)

    @Synchronized
    fun orbit(dxDeg: Float, dyDeg: Float) {
        yawDeg -= dxDeg
        pitchDeg = (pitchDeg + dyDeg).coerceIn(-89.5f, 89.5f)
    }

    @Synchronized
    fun zoom(factor: Float) {
        distance = (distance / factor).coerceIn(0.2f, 500f)
    }

    /** Pans in the view plane by screen-proportional amounts. */
    @Synchronized
    fun pan(dxNorm: Float, dyNorm: Float) {
        val yr = Math.toRadians(yawDeg.toDouble()); val pr = Math.toRadians(pitchDeg.toDouble())
        val rightX = cos(yr).toFloat(); val rightZ = (-sin(yr)).toFloat()
        val upX = (-sin(pr) * sin(yr)).toFloat(); val upY = cos(pr).toFloat(); val upZ = (-sin(pr) * cos(yr)).toFloat()
        val s = distance
        target[0] += (-dxNorm * rightX + dyNorm * upX) * s
        target[1] += (dyNorm * upY) * s
        target[2] += (-dxNorm * rightZ + dyNorm * upZ) * s
    }

    @Synchronized
    fun setTarget(x: Float, y: Float, z: Float) {
        target[0] = x; target[1] = y; target[2] = z
    }

    @Synchronized
    fun preset(p: Preset) {
        when (p) {
            Preset.PERSPECTIVE -> { yawDeg = 35f; pitchDeg = 28f }
            Preset.TOP -> { yawDeg = 0f; pitchDeg = 89.5f }
            Preset.FRONT -> { yawDeg = 0f; pitchDeg = 0f }
            Preset.SIDE -> { yawDeg = 90f; pitchDeg = 0f }
        }
    }

    @Synchronized
    fun reset() {
        yawDeg = 35f; pitchDeg = 28f; distance = 4f
        target[0] = 0f; target[1] = 0f; target[2] = 0f
    }

    /** Recomputes view/projection matrices; call on the GL thread each frame. */
    @Synchronized
    fun update(aspect: Float) {
        val yr = Math.toRadians(yawDeg.toDouble()); val pr = Math.toRadians(pitchDeg.toDouble())
        eye[0] = target[0] + (distance * cos(pr) * sin(yr)).toFloat()
        eye[1] = target[1] + (distance * sin(pr)).toFloat()
        eye[2] = target[2] + (distance * cos(pr) * cos(yr)).toFloat()
        Matrix.setLookAtM(view, 0, eye[0], eye[1], eye[2], target[0], target[1], target[2], 0f, 1f, 0f)
        Matrix.perspectiveM(proj, 0, 50f, aspect, (distance * 0.01f).coerceAtLeast(0.01f), distance * 200f + 100f)
    }
}
