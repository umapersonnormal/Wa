package com.cameratrack.core.export

import com.cameratrack.core.math.Pose3D
import com.cameratrack.core.math.Quaternion
import com.cameratrack.core.playback.InterpolationEngine
import com.cameratrack.core.playback.MotionTrack
import com.cameratrack.core.processing.FilterSettings
import kotlinx.serialization.Serializable

@Serializable
enum class ExportUnit(val label: String, val perMetre: Double, val fbxUnitScaleFactor: Double) {
    METERS("Meters", 1.0, 100.0),
    CENTIMETERS("Centimeters", 100.0, 1.0),
    MILLIMETERS("Millimeters", 1000.0, 0.1)
}

@Serializable
enum class ExportFormat(val extension: String, val label: String) {
    FBX("fbx", "FBX 7.4 binary (animated camera)"),
    BLENDER_PY("py", "Blender Python script (animated camera)"),
    CSV("csv", "CSV samples"),
    JSON("json", "JSON session + samples"),
    BVH("bvh", "BVH (single-joint, see limitations)"),
    VMD("vmd", "VMD camera motion (MikuMikuDance, 30 fps)")
}

@Serializable
data class ExportSettings(
    val fps: Double = 30.0,
    val unit: ExportUnit = ExportUnit.METERS,
    /** Additional world scale multiplier (e.g. 0.1 for a 1:10 miniature set). */
    val scaleMultiplier: Double = 1.0,
    val preset: CoordinatePreset = CoordinatePreset.BLENDER,
    val custom: CustomMapping = CustomMapping(),
    /** Optional export range in timeline ns; null = entire recording. */
    val rangeStartNs: Long? = null,
    val rangeEndNs: Long? = null,
    /** Re-express motion in a gravity-levelled frame (keeps heading, removes initial pitch/roll). */
    val levelHorizon: Boolean = false,
    val interpolation: InterpolationEngine.Mode = InterpolationEngine.Mode.LINEAR,
    val filter: FilterSettings = FilterSettings(),
    /** Horizontal FOV (deg) for exported cameras; null = from ARCore intrinsics or 60°. */
    val horizontalFovDeg: Double? = null,
    val cameraName: String = "CameraTrack_Cam",
    /** Re-base the exported range so that its first frame is the origin (when exporting a sub-range). */
    val rebaseRangeToOrigin: Boolean = false,
    /** VMD: metres per MMD unit (mmd_tools default 0.08). */
    val mmdUnitMeters: Double = VMDExporter.DEFAULT_MMD_UNIT_M,
    /** VMD: distance from the camera to the MMD camera pivot, metres (0 = pivot at the camera). */
    val mmdTargetDistanceMeters: Double = 0.0
) {
    val effectiveScale get() = unit.perMetre * scaleMultiplier

    companion object {
        val FRAME_RATES = doubleArrayOf(24.0, 25.0, 30.0, 50.0, 60.0)
    }
}

/** One exported frame: recording-frame pose (metres) and its time. */
data class ExportFrame(val frameIndex: Int, val timeSec: Double, val pose: Pose3D, val flags: Int)

/**
 * Resamples a recording to a fixed animation frame rate. Animation formats (FBX, Blender) need
 * keys on frame boundaries; this is an explicit, documented interpolation step performed only
 * at export time. The recorded samples themselves are never resampled or modified.
 */
object Resampler {
    fun frames(track: MotionTrack, s: ExportSettings, levelRotation: Quaternion = Quaternion.IDENTITY): List<ExportFrame> {
        require(!track.isEmpty) { "Nothing to export: the recording has no samples" }
        require(s.fps > 0) { "Invalid frame rate" }
        val start = (s.rangeStartNs ?: track.startNs).coerceIn(track.startNs, track.endNs)
        val end = (s.rangeEndNs ?: track.endNs).coerceIn(start, track.endNs)
        val duration = (end - start) * 1e-9
        val n = (duration * s.fps + 1e-6).toInt() + 1
        val level = if (s.levelHorizon) Pose3D(com.cameratrack.core.math.Vector3.ZERO, levelRotation) else Pose3D.IDENTITY
        var rebase: Pose3D? = null
        val out = ArrayList<ExportFrame>(n)
        for (k in 0 until n) {
            val tSec = k / s.fps
            val t = start + (tSec * 1e9).toLong()
            var pose = InterpolationEngine.sample(track, t, s.interpolation)
            if (s.rebaseRangeToOrigin) {
                if (rebase == null) rebase = pose.inverse()
                pose = rebase * pose
            }
            pose = level * pose
            val idx = track.indexAtOrBefore(t)
            out.add(ExportFrame(k, tSec, pose, track.flags[idx]))
        }
        return out
    }
}
