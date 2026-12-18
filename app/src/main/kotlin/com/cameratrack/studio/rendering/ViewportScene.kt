package com.cameratrack.studio.rendering

import com.cameratrack.core.math.Pose3D
import com.cameratrack.core.tracking.SampleFlags

/**
 * Growable vertex buffer for trajectories: xyz + rgba per vertex. Points closer than
 * [minSpacing] to the previous one are skipped (rendering only – data is never decimated).
 */
class TrajectoryBuffer(private val minSpacing: Float = 0.003f) {
    var data = FloatArray(7 * 4096)
        private set
    var count = 0
        private set
    /** Incremented on every structural change (clear/replace) so the GPU copy can be rebuilt. */
    var generation = 0
        private set

    private var lx = Float.NaN; private var ly = 0f; private var lz = 0f

    @Synchronized
    fun clear() {
        count = 0; generation++; lx = Float.NaN
    }

    @Synchronized
    fun add(x: Float, y: Float, z: Float, r: Float, g: Float, b: Float, a: Float, force: Boolean = false) {
        if (!force && !lx.isNaN()) {
            val dx = x - lx; val dy = y - ly; val dz = z - lz
            if (dx * dx + dy * dy + dz * dz < minSpacing * minSpacing) return
        }
        if ((count + 1) * 7 > data.size) data = data.copyOf(data.size * 2)
        val o = count * 7
        data[o] = x; data[o + 1] = y; data[o + 2] = z; data[o + 3] = r; data[o + 4] = g; data[o + 5] = b; data[o + 6] = a
        count++
        lx = x; ly = y; lz = z
    }

    /** Copies vertices [from, count) into [dst] for upload; returns the new count. */
    @Synchronized
    fun copyNew(from: Int, dst: (FloatArray, Int, Int) -> Unit): Int {
        if (count > from) dst(data, from, count - from)
        return count
    }
}

/**
 * Thread-safe scene description shared between tracking/recording threads, the UI and the GL
 * renderer. Contains only what is displayed; it never feeds back into tracking or recording.
 */
class ViewportScene {
    @Volatile var livePose: Pose3D? = null
        private set
    @Volatile var liveFlags: Int = 0
        private set
    /** Pose shown for playback (overrides the live pose when non-null). */
    @Volatile var playbackPose: Pose3D? = null
    @Volatile var showTrajectory = true
    @Volatile var showPosition1 = true
    @Volatile var horizontalFovDeg = 65f
    @Volatile var aspect = 16f / 9f
    /** Whether the camera should be drawn in the "uncertain" colour. */
    @Volatile var playbackUncertain = false

    /** Trajectory recorded live (or the processed trajectory in playback). */
    val trajectory = TrajectoryBuffer()
    /** Secondary trajectory (RAW comparison in playback). */
    val compareTrajectory = TrajectoryBuffer()
    @Volatile var showCompare = false

    fun setLivePose(p: Pose3D, flags: Int) {
        livePose = p
        liveFlags = flags
    }

    fun clearLiveTrajectory() = trajectory.clear()

    fun appendLiveTrajectory(p: Pose3D, flags: Int) {
        val uncertain = flags and (SampleFlags.UNCERTAIN or SampleFlags.POSITION_HELD) != 0
        val c = if (uncertain) Palette.AMBER else Palette.CYAN
        trajectory.add(p.position.x.toFloat(), p.position.y.toFloat(), p.position.z.toFloat(), c[0], c[1], c[2], 1f)
    }

    fun currentPose(): Pose3D? = playbackPose ?: livePose
}

object Palette {
    val CYAN = floatArrayOf(0f, 0.9f, 1f, 1f)
    val BLUE = floatArrayOf(0.16f, 0.47f, 1f, 1f)
    val AMBER = floatArrayOf(1f, 0.72f, 0.1f, 1f)
    val GREEN = floatArrayOf(0.24f, 0.86f, 0.52f, 1f)
    val RED = floatArrayOf(1f, 0.3f, 0.3f, 1f)
    val WHITE = floatArrayOf(1f, 1f, 1f, 1f)
    val GREY = floatArrayOf(0.55f, 0.58f, 0.62f, 1f)
    val GRID = floatArrayOf(0.25f, 0.28f, 0.32f, 1f)
    val GRID_MAJOR = floatArrayOf(0.36f, 0.4f, 0.45f, 1f)
}
