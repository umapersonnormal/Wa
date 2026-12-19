package com.cameratrack.core.export

import com.cameratrack.core.playback.MotionTrack
import com.cameratrack.core.processing.MotionProcessor
import com.cameratrack.core.recording.MotionSample
import com.cameratrack.core.recording.SessionMetadata
import java.io.File

/**
 * Runs a full export: raw samples -> (optional non-destructive processing) -> frame resampling
 * -> format writers -> self-validation (FBX). Pure JVM: used on device and in unit tests.
 */
class ExportManager {

    data class Output(val format: ExportFormat, val file: File, val validation: BlenderValidator.Report?)

    fun export(
        meta: SessionMetadata,
        samples: List<MotionSample>,
        settings: ExportSettings,
        formats: Set<ExportFormat>,
        outDir: File,
        baseName: String
    ): List<Output> {
        require(samples.isNotEmpty()) { "The session contains no samples" }
        outDir.mkdirs()
        val raw = MotionTrack.fromSamples(samples)
        val processed = MotionProcessor.process(raw, settings.filter)
        val level = meta.initialReference?.levelRotation?.toQuaternion() ?: com.cameratrack.core.math.Quaternion.IDENTITY
        val frames = Resampler.frames(processed, settings, level)
        val hFov = settings.horizontalFovDeg ?: meta.intrinsics?.horizontalFovDeg() ?: DEFAULT_HFOV
        val aw = meta.intrinsics?.imageWidth ?: 1920
        val ah = meta.intrinsics?.imageHeight ?: 1080
        val conv = CoordinateConverter(settings.preset, settings.effectiveScale, settings.custom)
        val outputs = ArrayList<Output>()
        val safe = baseName.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "session" }
        for (fmt in formats) {
            val file = File(outDir, "$safe.${fmt.extension}")
            val tmp = File(outDir, "$safe.${fmt.extension}.tmp")
            var report: BlenderValidator.Report? = null
            when (fmt) {
                ExportFormat.FBX -> {
                    val res = FBXExporter().export(frames, settings, FBXExporter.CameraOptics(hFov, aw, ah))
                    report = BlenderValidator.validateFbx(res.bytes, frames, settings)
                    tmp.writeBytes(res.bytes)
                }
                ExportFormat.CSV -> tmp.bufferedWriter().use { w ->
                    CSVExporter.writeSamples(samples, conv, w, settings.rangeStartNs, settings.rangeEndNs)
                }
                ExportFormat.JSON -> tmp.bufferedWriter().use { w ->
                    JSONExporter.write(JSONExporter.build(meta, samples, frames, conv, settings), w)
                }
                ExportFormat.BVH -> tmp.bufferedWriter().use { w -> BVHExporter.write(frames, settings, w) }
                ExportFormat.BLENDER_PY -> tmp.bufferedWriter().use { w ->
                    BlenderScriptExporter.write(frames, settings, hFov, aw, ah, w)
                }
                ExportFormat.VMD -> {
                    // MMD plays at a fixed 30 fps: VMD keys are always resampled at 30 fps.
                    val mmdFrames = if (settings.fps == VMDExporter.MMD_FPS) frames
                    else Resampler.frames(processed, settings.copy(fps = VMDExporter.MMD_FPS), level)
                    val opts = VMDExporter.Options(
                        verticalFovDeg = VMDExporter.verticalFov(hFov, aw, ah),
                        mmdUnitMeters = settings.mmdUnitMeters,
                        targetDistanceMeters = settings.mmdTargetDistanceMeters,
                        scale = settings.scaleMultiplier
                    )
                    tmp.writeBytes(VMDExporter.export(mmdFrames, opts))
                }
            }
            if (file.exists()) file.delete()
            if (!tmp.renameTo(file)) throw java.io.IOException("Could not finalize ${file.name}")
            outputs.add(Output(fmt, file, report))
        }
        // Frames CSV in the chosen preset is always useful for compositing tools.
        if (ExportFormat.CSV in formats) {
            File(outDir, "$safe.frames.csv").bufferedWriter().use { CSVExporter.writeFrames(frames, conv, settings.fps, it) }
        }
        return outputs
    }

    companion object {
        const val DEFAULT_HFOV = 65.0
    }
}
