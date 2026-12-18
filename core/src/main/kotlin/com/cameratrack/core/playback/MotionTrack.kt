package com.cameratrack.core.playback

import com.cameratrack.core.math.Pose3D
import com.cameratrack.core.math.Quaternion
import com.cameratrack.core.math.Vector3
import com.cameratrack.core.recording.MotionSample
import com.cameratrack.core.tracking.SampleFlags
import com.cameratrack.core.tracking.TrackingStatus

/**
 * Immutable struct-of-arrays motion track (timeline time, positions, quaternions, flags).
 * Used by playback, the timeline editor, filtering and export. Quaternions are made
 * hemisphere-continuous on construction so that interpolation never takes the long way round.
 */
class MotionTrack private constructor(
    /** Timeline time (ns), strictly increasing. */
    val timeNs: LongArray,
    val pos: DoubleArray,   // 3 per sample
    val rot: DoubleArray,   // 4 per sample (x,y,z,w)
    val flags: IntArray,
    val status: IntArray,
    val confidence: FloatArray
) {
    val size get() = timeNs.size
    val isEmpty get() = size == 0
    val startNs get() = if (isEmpty) 0L else timeNs[0]
    val endNs get() = if (isEmpty) 0L else timeNs[size - 1]
    val durationNs get() = endNs - startNs

    fun position(i: Int) = Vector3(pos[i * 3], pos[i * 3 + 1], pos[i * 3 + 2])
    fun rotation(i: Int) = Quaternion(rot[i * 4], rot[i * 4 + 1], rot[i * 4 + 2], rot[i * 4 + 3])
    fun pose(i: Int) = Pose3D(position(i), rotation(i))

    /** Index of the last sample with time <= t (clamped to [0, size-1]). */
    fun indexAtOrBefore(t: Long): Int {
        if (isEmpty) return -1
        if (t <= timeNs[0]) return 0
        if (t >= timeNs[size - 1]) return size - 1
        var lo = 0
        var hi = size - 1
        while (hi - lo > 1) {
            val mid = (lo + hi) ushr 1
            if (timeNs[mid] <= t) lo = mid else hi = mid
        }
        return lo
    }

    /** Pose at timeline time [t] using linear position and SLERP rotation interpolation. */
    fun poseAt(t: Long): Pose3D = InterpolationEngine.sample(this, t, InterpolationEngine.Mode.LINEAR)

    /** Builds a copy with replaced pose arrays (used by filters; timing and flags are preserved). */
    fun withPoses(newPos: DoubleArray, newRot: DoubleArray): MotionTrack {
        require(newPos.size == pos.size && newRot.size == rot.size)
        return MotionTrack(timeNs, newPos, newRot, flags, status, confidence)
    }

    fun subRange(startNs: Long, endNs: Long): MotionTrack {
        val i0 = indexAtOrBefore(startNs).coerceAtLeast(0)
        var i1 = indexAtOrBefore(endNs)
        if (i1 < i0) i1 = i0
        val n = i1 - i0 + 1
        return MotionTrack(
            timeNs.copyOfRange(i0, i0 + n), pos.copyOfRange(i0 * 3, (i0 + n) * 3), rot.copyOfRange(i0 * 4, (i0 + n) * 4),
            flags.copyOfRange(i0, i0 + n), status.copyOfRange(i0, i0 + n), confidence.copyOfRange(i0, i0 + n)
        )
    }

    /** Time intervals (ns) where tracking was not fully reliable (uncertain samples). */
    fun uncertainIntervals(): List<LongRange> {
        val out = ArrayList<LongRange>()
        var start = -1L
        for (i in 0 until size) {
            val bad = flags[i] and (SampleFlags.UNCERTAIN or SampleFlags.POSITION_HELD) != 0 ||
                status[i] != TrackingStatus.TRACKING.code
            if (bad && start < 0) start = timeNs[i]
            if (!bad && start >= 0) {
                out.add(start..timeNs[i]); start = -1
            }
        }
        if (start >= 0) out.add(start..endNs)
        return out
    }

    fun indicesWithFlag(flag: Int): List<Int> = (0 until size).filter { flags[it] and flag != 0 }

    /** Measured mean sample rate (Hz). */
    fun measuredRateHz(): Double = if (size < 2 || durationNs <= 0) 0.0 else (size - 1) * 1e9 / durationNs

    companion object {
        fun fromSamples(samples: List<MotionSample>): MotionTrack {
            // Keep strictly increasing timeline times; drop exact duplicates (never reorder silently).
            val kept = ArrayList<MotionSample>(samples.size)
            var last = Long.MIN_VALUE
            for (s in samples) {
                if (s.sessionTimeNs > last) {
                    kept.add(s); last = s.sessionTimeNs
                }
            }
            val n = kept.size
            val t = LongArray(n)
            val p = DoubleArray(n * 3)
            val r = DoubleArray(n * 4)
            val f = IntArray(n)
            val st = IntArray(n)
            val c = FloatArray(n)
            var prev: Quaternion? = null
            for (i in 0 until n) {
                val s = kept[i]
                t[i] = s.sessionTimeNs
                p[i * 3] = s.px.toDouble(); p[i * 3 + 1] = s.py.toDouble(); p[i * 3 + 2] = s.pz.toDouble()
                var q = Quaternion(s.qx.toDouble(), s.qy.toDouble(), s.qz.toDouble(), s.qw.toDouble()).normalized()
                if (prev != null) q = q.alignedWith(prev)
                prev = q
                r[i * 4] = q.x; r[i * 4 + 1] = q.y; r[i * 4 + 2] = q.z; r[i * 4 + 3] = q.w
                f[i] = s.flags; st[i] = s.trackingState; c[i] = s.confidence
            }
            return MotionTrack(t, p, r, f, st, c)
        }

        fun of(
            timeNs: LongArray, pos: DoubleArray, rot: DoubleArray,
            flags: IntArray = IntArray(timeNs.size), status: IntArray = IntArray(timeNs.size) { TrackingStatus.TRACKING.code },
            confidence: FloatArray = FloatArray(timeNs.size) { 1f }
        ): MotionTrack {
            require(pos.size == timeNs.size * 3 && rot.size == timeNs.size * 4)
            for (i in 1 until timeNs.size) require(timeNs[i] > timeNs[i - 1]) { "Times must be strictly increasing" }
            return MotionTrack(timeNs, pos, rot, flags, status, confidence)
        }
    }
}
