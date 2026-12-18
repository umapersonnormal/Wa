package com.cameratrack.core.export

import com.cameratrack.core.math.EulerOrder
import com.cameratrack.core.math.Quaternion
import com.cameratrack.core.math.TransformUtils
import com.cameratrack.core.playback.MotionTrack
import com.cameratrack.core.recording.MotionSample
import com.cameratrack.core.recording.SessionMetadata
import com.cameratrack.core.tracking.SampleFlags
import com.cameratrack.core.tracking.TrackingStatus
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.Writer
import java.util.Locale

private fun f(v: Double) = String.format(Locale.US, "%.6f", v)
private fun f(v: Float) = String.format(Locale.US, "%.6f", v)

/**
 * CSV export. Two flavours:
 *  - raw samples (every recorded sample, original timestamps, recording frame + preset frame);
 *  - frames (animation frames resampled at the export frame rate, preset frame).
 */
object CSVExporter {

    fun writeSamples(samples: List<MotionSample>, conv: CoordinateConverter, w: Writer, startNs: Long? = null, endNs: Long? = null) {
        w.write("# CameraTrack Studio raw samples; recording frame: ${SessionMetadata.RECORDING_FRAME_DESCRIPTION}\n")
        w.write("# export frame: ${conv.describe()}\n")
        w.write(
            "index,timestamp_ns,session_time_s,pos_x_m,pos_y_m,pos_z_m,quat_x,quat_y,quat_z,quat_w," +
                "pitch_deg,yaw_deg,roll_deg,lin_acc_x,lin_acc_y,lin_acc_z,ang_vel_x,ang_vel_y,ang_vel_z," +
                "tracking_state,confidence,frame_seq,flags,flag_names," +
                "out_pos_x,out_pos_y,out_pos_z,out_quat_x,out_quat_y,out_quat_z,out_quat_w,out_rot_a_deg,out_rot_b_deg,out_rot_c_deg\n"
        )
        var prevEuler: com.cameratrack.core.math.EulerAngles? = null
        samples.forEachIndexed { i, s ->
            if (startNs != null && s.sessionTimeNs < startNs) return@forEachIndexed
            if (endNs != null && s.sessionTimeNs > endNs) return@forEachIndexed
            val p = conv.convertPosition(s.position)
            val q = conv.convertRotation(s.rotation)
            var e = conv.euler(s.rotation)
            prevEuler?.let { e = TransformUtils.compatibleEuler(e, it) }
            prevEuler = e
            val sb = StringBuilder(320)
            sb.append(i).append(',').append(s.timestampNs).append(',').append(f(s.sessionTimeNs / 1e9)).append(',')
            sb.append(f(s.px)).append(',').append(f(s.py)).append(',').append(f(s.pz)).append(',')
            sb.append(f(s.qx)).append(',').append(f(s.qy)).append(',').append(f(s.qz)).append(',').append(f(s.qw)).append(',')
            sb.append(f(s.pitchDeg)).append(',').append(f(s.yawDeg)).append(',').append(f(s.rollDeg)).append(',')
            sb.append(f(s.linAccX)).append(',').append(f(s.linAccY)).append(',').append(f(s.linAccZ)).append(',')
            sb.append(f(s.angVelX)).append(',').append(f(s.angVelY)).append(',').append(f(s.angVelZ)).append(',')
            sb.append(TrackingStatus.fromCode(s.trackingState).label).append(',').append(f(s.confidence)).append(',')
            sb.append(s.frameSequence).append(',').append(s.flags).append(',').append(SampleFlags.describe(s.flags)).append(',')
            sb.append(f(p.x)).append(',').append(f(p.y)).append(',').append(f(p.z)).append(',')
            sb.append(f(q.x)).append(',').append(f(q.y)).append(',').append(f(q.z)).append(',').append(f(q.w)).append(',')
            sb.append(f(Math.toDegrees(e.a))).append(',').append(f(Math.toDegrees(e.b))).append(',').append(f(Math.toDegrees(e.c))).append('\n')
            w.write(sb.toString())
        }
        w.flush()
    }

    fun writeFrames(frames: List<ExportFrame>, conv: CoordinateConverter, fps: Double, w: Writer) {
        w.write("# CameraTrack Studio animation frames @ ${fps} fps; ${conv.describe()}\n")
        val order = conv.eulerOrder
        val axes = "XYZ"
        w.write(
            "frame,time_s,pos_x,pos_y,pos_z,quat_x,quat_y,quat_z,quat_w," +
                "rot_${axes[order.first]}_deg,rot_${axes[order.second]}_deg,rot_${axes[order.third]}_deg,flags\n"
        )
        var prevEuler: com.cameratrack.core.math.EulerAngles? = null
        for (fr in frames) {
            val p = conv.convertPosition(fr.pose.position)
            val q = conv.convertRotation(fr.pose.rotation)
            var e = conv.euler(fr.pose.rotation)
            prevEuler?.let { e = TransformUtils.compatibleEuler(e, it) }
            prevEuler = e
            w.write(
                "${fr.frameIndex},${f(fr.timeSec)},${f(p.x)},${f(p.y)},${f(p.z)},${f(q.x)},${f(q.y)},${f(q.z)},${f(q.w)}," +
                    "${f(Math.toDegrees(e.a))},${f(Math.toDegrees(e.b))},${f(Math.toDegrees(e.c))},${fr.flags}\n"
            )
        }
        w.flush()
    }
}

/** JSON export: complete session metadata, export settings, converted frames and every raw sample. */
object JSONExporter {
    private val json = Json { prettyPrint = false; encodeDefaults = true }

    fun build(
        meta: SessionMetadata,
        samples: List<MotionSample>,
        frames: List<ExportFrame>,
        conv: CoordinateConverter,
        settings: ExportSettings
    ): JsonObject = buildJsonObject {
        put("format", "CameraTrackStudio.Session")
        put("formatVersion", SessionMetadata.CURRENT_FORMAT_VERSION)
        put("session", json.parseToJsonElement(meta.toJson()))
        put("exportSettings", json.encodeToJsonElement(ExportSettings.serializer(), settings))
        putJsonObject("exportFrame") {
            put("preset", conv.preset.name)
            put("description", conv.describe())
            put("leftHanded", conv.isLeftHanded)
            put("eulerOrder", conv.eulerOrder.name)
            put("unitScale", conv.unitScale)
        }
        putJsonArray("frames") {
            var prevEuler: com.cameratrack.core.math.EulerAngles? = null
            for (fr in frames) {
                val p = conv.convertPosition(fr.pose.position)
                val q = conv.convertRotation(fr.pose.rotation)
                var e = conv.euler(fr.pose.rotation)
                prevEuler?.let { e = TransformUtils.compatibleEuler(e, it) }
                prevEuler = e
                add(buildJsonObject {
                    put("frame", fr.frameIndex)
                    put("time", fr.timeSec)
                    put("position", JsonArray(listOf(p.x, p.y, p.z).map { JsonPrimitive(it) }))
                    put("quaternion", JsonArray(listOf(q.x, q.y, q.z, q.w).map { JsonPrimitive(it) }))
                    put("eulerDeg", JsonArray(listOf(e.a, e.b, e.c).map { JsonPrimitive(Math.toDegrees(it)) }))
                    put("recPosition", JsonArray(listOf(fr.pose.position.x, fr.pose.position.y, fr.pose.position.z).map { JsonPrimitive(it) }))
                    put("recQuaternion", JsonArray(listOf(fr.pose.rotation.x, fr.pose.rotation.y, fr.pose.rotation.z, fr.pose.rotation.w).map { JsonPrimitive(it) }))
                    put("flags", fr.flags)
                })
            }
        }
        put("sampleFields", buildJsonArray {
            listOf(
                "timestampNs", "sessionTimeNs", "px", "py", "pz", "qx", "qy", "qz", "qw", "pitchDeg", "yawDeg", "rollDeg",
                "linAccX", "linAccY", "linAccZ", "angVelX", "angVelY", "angVelZ", "trackingState", "confidence", "frameSequence", "flags"
            ).forEach { add(JsonPrimitive(it)) }
        })
        putJsonArray("samples") {
            for (s in samples) add(
                JsonArray(
                    listOf(
                        JsonPrimitive(s.timestampNs), JsonPrimitive(s.sessionTimeNs),
                        JsonPrimitive(s.px), JsonPrimitive(s.py), JsonPrimitive(s.pz),
                        JsonPrimitive(s.qx), JsonPrimitive(s.qy), JsonPrimitive(s.qz), JsonPrimitive(s.qw),
                        JsonPrimitive(s.pitchDeg), JsonPrimitive(s.yawDeg), JsonPrimitive(s.rollDeg),
                        JsonPrimitive(s.linAccX), JsonPrimitive(s.linAccY), JsonPrimitive(s.linAccZ),
                        JsonPrimitive(s.angVelX), JsonPrimitive(s.angVelY), JsonPrimitive(s.angVelZ),
                        JsonPrimitive(s.trackingState), JsonPrimitive(s.confidence), JsonPrimitive(s.frameSequence), JsonPrimitive(s.flags)
                    )
                )
            )
        }
    }

    fun write(obj: JsonObject, w: Writer) {
        w.write(json.encodeToString(JsonObject.serializer(), obj))
        w.flush()
    }

    /** Parses a JSON export back into metadata + raw samples (project import). */
    fun parse(text: String): Pair<SessionMetadata, List<MotionSample>> {
        val root = Json.parseToJsonElement(text) as JsonObject
        val fmt = (root["format"] as? JsonPrimitive)?.content
        require(fmt == "CameraTrackStudio.Session") { "Not a CameraTrack Studio JSON export" }
        val meta = SessionMetadata.json.decodeFromJsonElement(SessionMetadata.serializer(), root["session"]!!)
        val arr = root["samples"] as JsonArray
        val samples = arr.map { el ->
            val a = el as JsonArray
            fun d(i: Int) = (a[i] as JsonPrimitive).content.toDouble()
            fun l(i: Int) = (a[i] as JsonPrimitive).content.toLong()
            MotionSample(
                l(0), l(1), d(2).toFloat(), d(3).toFloat(), d(4).toFloat(),
                d(5).toFloat(), d(6).toFloat(), d(7).toFloat(), d(8).toFloat(),
                d(9).toFloat(), d(10).toFloat(), d(11).toFloat(),
                d(12).toFloat(), d(13).toFloat(), d(14).toFloat(),
                d(15).toFloat(), d(16).toFloat(), d(17).toFloat(),
                l(18).toInt(), l(21).toInt(), d(19).toFloat(), l(20)
            )
        }
        return meta to samples
    }
}

/**
 * BVH export (limitations, documented): BVH is a skeletal mocap format, not a camera format.
 * We write a single root joint "CameraTrack" whose transform is the camera transform in the
 * recording frame (Y-up, right-handed, camera looks along the joint's −Z). Importers create an
 * armature/bone, not a camera; to use it, parent or constrain a camera to that joint.
 * Rotation channels are Z X Y (R = Ry * Rx * Rz).
 */
object BVHExporter {
    fun write(frames: List<ExportFrame>, settings: ExportSettings, w: Writer) {
        val scale = settings.effectiveScale
        w.write("HIERARCHY\nROOT CameraTrack\n{\n\tOFFSET 0.000000 0.000000 0.000000\n")
        w.write("\tCHANNELS 6 Xposition Yposition Zposition Zrotation Xrotation Yrotation\n")
        w.write("\tEnd Site\n\t{\n\t\tOFFSET 0.000000 0.000000 ${f(-0.1 * scale)}\n\t}\n}\n")
        w.write("MOTION\nFrames: ${frames.size}\nFrame Time: ${f(1.0 / settings.fps)}\n")
        var prev: com.cameratrack.core.math.EulerAngles? = null
        for (fr in frames) {
            val p = fr.pose.position * scale
            var e = TransformUtils.toEuler(fr.pose.rotation, EulerOrder.ZXY)
            prev?.let { e = TransformUtils.compatibleEuler(e, it) }
            prev = e
            // order ZXY: a = Z, b = X, c = Y
            w.write("${f(p.x)} ${f(p.y)} ${f(p.z)} ${f(Math.toDegrees(e.a))} ${f(Math.toDegrees(e.b))} ${f(Math.toDegrees(e.c))}\n")
        }
        w.flush()
    }
}

/**
 * Blender Python script: creates an animated camera directly with bpy (exact quaternion keys,
 * scene fps, frame range, focal length). Run in Blender: Scripting workspace -> Open -> Run, or
 * `blender --python file.py`. Independent of the FBX importer, so it is a robust fallback.
 */
object BlenderScriptExporter {
    fun write(frames: List<ExportFrame>, settings: ExportSettings, hFovDeg: Double, aspectW: Int, aspectH: Int, w: Writer) {
        val conv = CoordinateConverter(CoordinatePreset.BLENDER, settings.scaleMultiplier) // Blender scene units: metres
        val fpsInt = Math.round(settings.fps).toInt()
        w.write("# Generated by CameraTrack Studio. Creates an animated camera in the current Blender scene.\n")
        w.write("# Coordinate frame: Blender Z-up; Position 1 at the world origin. Units: metres.\n")
        w.write("import bpy, math\n\n")
        w.write("FPS = $fpsInt\nFPS_BASE = ${settings.fps / fpsInt}\nNAME = ${pyStr(settings.cameraName)}\n")
        w.write("H_FOV_DEG = ${f(hFovDeg)}\nRES = ($aspectW, $aspectH)\n")
        w.write("FRAMES = [\n")
        var prev: Quaternion? = null
        for (fr in frames) {
            val p = conv.convertPosition(fr.pose.position)
            var q = conv.convertRotation(fr.pose.rotation)
            prev?.let { q = q.alignedWith(it) }
            prev = q
            // Blender quaternion order is (w, x, y, z)
            w.write("    (${fr.frameIndex}, (${f(p.x)}, ${f(p.y)}, ${f(p.z)}), (${f(q.w)}, ${f(q.x)}, ${f(q.y)}, ${f(q.z)})),\n")
        }
        w.write("]\n\n")
        w.write(
            """
            |def build():
            |    scene = bpy.context.scene
            |    scene.render.fps = FPS
            |    scene.render.fps_base = FPS_BASE
            |    scene.render.resolution_x, scene.render.resolution_y = RES
            |    cam_data = bpy.data.cameras.new(NAME)
            |    cam_data.sensor_fit = 'HORIZONTAL'
            |    cam_data.sensor_width = 36.0
            |    cam_data.lens = 18.0 / math.tan(math.radians(H_FOV_DEG) / 2.0)
            |    cam = bpy.data.objects.new(NAME, cam_data)
            |    scene.collection.objects.link(cam)
            |    cam.rotation_mode = 'QUATERNION'
            |    first = 1
            |    for idx, loc, quat in FRAMES:
            |        frame = first + idx
            |        cam.location = loc
            |        cam.rotation_quaternion = quat
            |        cam.keyframe_insert(data_path="location", frame=frame)
            |        cam.keyframe_insert(data_path="rotation_quaternion", frame=frame)
            |    scene.frame_start = first
            |    scene.frame_end = first + FRAMES[-1][0]
            |    scene.camera = cam
            |    return cam
            |
            |build()
            |""".trimMargin()
        )
        w.flush()
    }

    private fun pyStr(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}
