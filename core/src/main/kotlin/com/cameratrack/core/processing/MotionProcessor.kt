package com.cameratrack.core.processing

import com.cameratrack.core.math.Quaternion
import com.cameratrack.core.playback.MotionTrack
import com.cameratrack.core.tracking.SampleFlags
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min

enum class FilterMode { RAW, SMOOTH, CINEMATIC }

@Serializable
data class FilterSettings(
    val mode: FilterMode = FilterMode.RAW,
    /** Gaussian sigma for position smoothing, milliseconds. */
    val positionSmoothingMs: Double = 0.0,
    /** Gaussian sigma for rotation smoothing, milliseconds. */
    val rotationSmoothingMs: Double = 0.0,
    /** Global strength multiplier applied to both sigmas (0..3). */
    val strength: Double = 1.0,
    /** Hampel outlier rejection on position (removes single-sample spikes). */
    val jitterReduction: Boolean = false,
    /**
     * Loop-closure drift correction: ONLY valid if the operator physically returned the phone to
     * Position 1 at the end of the take. Distributes the end-pose error linearly over time.
     */
    val loopClosure: Boolean = false
) {
    companion object {
        fun preset(mode: FilterMode) = when (mode) {
            FilterMode.RAW -> FilterSettings(FilterMode.RAW)
            FilterMode.SMOOTH -> FilterSettings(FilterMode.SMOOTH, 40.0, 30.0, 1.0, jitterReduction = true)
            FilterMode.CINEMATIC -> FilterSettings(FilterMode.CINEMATIC, 300.0, 220.0, 1.0, jitterReduction = true)
        }
    }
}

/**
 * Non-destructive motion processing: always returns a NEW [MotionTrack]; the raw track is never
 * modified. Timing (timestamps) and flags are preserved exactly.
 *
 * Smoothing is a zero-phase, timestamp-aware Gaussian whose radius shrinks towards the ends of
 * each continuous segment, so the first sample (Position 1) and segment boundaries
 * (discontinuities / resume cuts) are preserved exactly and no lag is introduced.
 */
object MotionProcessor {

    fun process(raw: MotionTrack, s: FilterSettings): MotionTrack {
        if (raw.size < 3) return raw.withPoses(raw.pos.copyOf(), raw.rot.copyOf())
        var pos = raw.pos.copyOf()
        var rot = raw.rot.copyOf()
        val segments = segments(raw)
        if (s.jitterReduction) pos = hampel(raw, pos, segments)
        val ps = s.positionSmoothingMs * s.strength
        val rs = s.rotationSmoothingMs * s.strength
        if (ps > 0.0) pos = gaussianPositions(raw, pos, segments, ps * 1e6)
        if (rs > 0.0) rot = gaussianRotations(raw, rot, segments, rs * 1e6)
        var out = raw.withPoses(pos, rot)
        if (s.loopClosure) out = loopClosure(out)
        return out
    }

    /** Continuous segments [start, endInclusive], split at discontinuities and resume cuts. */
    fun segments(t: MotionTrack): List<IntRange> {
        val out = ArrayList<IntRange>()
        var start = 0
        for (i in 1 until t.size) {
            if (t.flags[i] and (SampleFlags.DISCONTINUITY or SampleFlags.RESUME_CUT) != 0) {
                out.add(start until i); start = i
            }
        }
        out.add(start until t.size)
        return out
    }

    private fun gaussianPositions(t: MotionTrack, src: DoubleArray, segs: List<IntRange>, sigmaNs: Double): DoubleArray {
        val dst = src.copyOf()
        val time = t.timeNs
        for (seg in segs) {
            val a = seg.first; val b = seg.last
            for (i in seg) {
                val edge = min(time[i] - time[a], time[b] - time[i]).toDouble()
                val sig = min(sigmaNs, edge / 3.0)
                if (sig < 1.0) continue
                val radius = 3.0 * sig
                var j0 = i
                while (j0 > a && time[i] - time[j0 - 1] <= radius) j0--
                var j1 = i
                while (j1 < b && time[j1 + 1] - time[i] <= radius) j1++
                var wsum = 0.0; var x = 0.0; var y = 0.0; var z = 0.0
                val inv = 1.0 / (2.0 * sig * sig)
                for (j in j0..j1) {
                    val d = (time[j] - time[i]).toDouble()
                    val w = exp(-d * d * inv)
                    wsum += w; x += w * src[j * 3]; y += w * src[j * 3 + 1]; z += w * src[j * 3 + 2]
                }
                dst[i * 3] = x / wsum; dst[i * 3 + 1] = y / wsum; dst[i * 3 + 2] = z / wsum
            }
        }
        return dst
    }

    private fun gaussianRotations(t: MotionTrack, src: DoubleArray, segs: List<IntRange>, sigmaNs: Double): DoubleArray {
        val dst = src.copyOf()
        val time = t.timeNs
        for (seg in segs) {
            val a = seg.first; val b = seg.last
            for (i in seg) {
                val edge = min(time[i] - time[a], time[b] - time[i]).toDouble()
                val sig = min(sigmaNs, edge / 3.0)
                if (sig < 1.0) continue
                val radius = 3.0 * sig
                var j0 = i
                while (j0 > a && time[i] - time[j0 - 1] <= radius) j0--
                var j1 = i
                while (j1 < b && time[j1 + 1] - time[i] <= radius) j1++
                val cx = src[i * 4]; val cy = src[i * 4 + 1]; val cz = src[i * 4 + 2]; val cw = src[i * 4 + 3]
                var x = 0.0; var y = 0.0; var z = 0.0; var w = 0.0
                val inv = 1.0 / (2.0 * sig * sig)
                for (j in j0..j1) {
                    val d = (time[j] - time[i]).toDouble()
                    var wt = exp(-d * d * inv)
                    val qx = src[j * 4]; val qy = src[j * 4 + 1]; val qz = src[j * 4 + 2]; val qw = src[j * 4 + 3]
                    if (qx * cx + qy * cy + qz * cz + qw * cw < 0) wt = -wt // same hemisphere
                    x += wt * qx; y += wt * qy; z += wt * qz; w += wt * qw
                }
                val q = Quaternion(x, y, z, w).normalized()
                dst[i * 4] = q.x; dst[i * 4 + 1] = q.y; dst[i * 4 + 2] = q.z; dst[i * 4 + 3] = q.w
            }
        }
        return dst
    }

    /** Hampel filter (window ±3 samples, 3 MAD) per axis, inside segments only. */
    private fun hampel(t: MotionTrack, src: DoubleArray, segs: List<IntRange>): DoubleArray {
        val dst = src.copyOf()
        val half = 3
        val win = DoubleArray(2 * half + 1)
        val dev = DoubleArray(2 * half + 1)
        for (seg in segs) {
            if (seg.last - seg.first < 2 * half + 1) continue
            for (i in (seg.first + half)..(seg.last - half)) {
                if (i == 0) continue
                for (axis in 0 until 3) {
                    for (k in -half..half) win[k + half] = src[(i + k) * 3 + axis]
                    val med = median(win)
                    for (k in win.indices) dev[k] = abs(win[k] - med)
                    val mad = 1.4826 * median(dev)
                    val v = src[i * 3 + axis]
                    if (mad > 1e-6 && abs(v - med) > 3.0 * mad) dst[i * 3 + axis] = med
                }
            }
        }
        return dst
    }

    private fun median(a: DoubleArray): Double {
        val c = a.copyOf()
        c.sort()
        return c[c.size / 2]
    }

    /** Linear-in-time loop closure: forces the last pose back to Position 1 (identity). */
    fun loopClosure(t: MotionTrack): MotionTrack {
        val n = t.size
        val pos = t.pos.copyOf()
        val rot = t.rot.copyOf()
        val endP = t.position(n - 1)
        val endQ = t.rotation(n - 1)
        val dur = (t.endNs - t.startNs).toDouble()
        if (dur <= 0) return t
        // Rotation error correction R_c(f) = slerp(I, endQ^-1, f), applied on the left.
        val corrEnd = endQ.conjugate()
        for (i in 0 until n) {
            val f = (t.timeNs[i] - t.startNs) / dur
            pos[i * 3] -= endP.x * f; pos[i * 3 + 1] -= endP.y * f; pos[i * 3 + 2] -= endP.z * f
            val c = Quaternion.slerp(Quaternion.IDENTITY, corrEnd, f)
            val q = (c * t.rotation(i)).normalized()
            rot[i * 4] = q.x; rot[i * 4 + 1] = q.y; rot[i * 4 + 2] = q.z; rot[i * 4 + 3] = q.w
        }
        return t.withPoses(pos, rot)
    }
}
