package com.cameratrack.core.playback

import com.cameratrack.core.math.Pose3D
import com.cameratrack.core.math.Quaternion
import com.cameratrack.core.math.Vector3

/**
 * Pose interpolation between recorded samples.
 *  - LINEAR: linear position + SLERP rotation (default, never overshoots).
 *  - CUBIC: centripetal-free uniform Catmull–Rom on position (time-aware tangents) + SLERP rotation.
 */
object InterpolationEngine {
    enum class Mode { LINEAR, CUBIC }

    fun sample(track: MotionTrack, t: Long, mode: Mode): Pose3D {
        require(!track.isEmpty) { "Empty track" }
        val i = track.indexAtOrBefore(t)
        if (i >= track.size - 1 || t <= track.timeNs[0]) return track.pose(i)
        val t0 = track.timeNs[i]
        val t1 = track.timeNs[i + 1]
        val f = ((t - t0).toDouble() / (t1 - t0)).coerceIn(0.0, 1.0)
        val rot = Quaternion.slerp(track.rotation(i), track.rotation(i + 1), f)
        val pos = when (mode) {
            Mode.LINEAR -> track.position(i).lerp(track.position(i + 1), f)
            Mode.CUBIC -> cubic(track, i, f)
        }
        return Pose3D(pos, rot)
    }

    private fun cubic(track: MotionTrack, i: Int, f: Double): Vector3 {
        val p1 = track.position(i)
        val p2 = track.position(i + 1)
        val t1 = track.timeNs[i].toDouble()
        val t2 = track.timeNs[i + 1].toDouble()
        val h = t2 - t1
        // Finite-difference tangents scaled to the segment duration (Hermite form, non-uniform safe).
        val m1 = if (i > 0) {
            val t0 = track.timeNs[i - 1].toDouble()
            (p2 - track.position(i - 1)) * (h / (t2 - t0))
        } else p2 - p1
        val m2 = if (i + 2 < track.size) {
            val t3 = track.timeNs[i + 2].toDouble()
            (track.position(i + 2) - p1) * (h / (t3 - t1))
        } else p2 - p1
        val f2 = f * f
        val f3 = f2 * f
        val h00 = 2 * f3 - 3 * f2 + 1
        val h10 = f3 - 2 * f2 + f
        val h01 = -2 * f3 + 3 * f2
        val h11 = f3 - f2
        return p1 * h00 + m1 * h10 + p2 * h01 + m2 * h11
    }
}
