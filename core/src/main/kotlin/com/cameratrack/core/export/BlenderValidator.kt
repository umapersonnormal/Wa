package com.cameratrack.core.export

import com.cameratrack.core.math.EulerAngles
import com.cameratrack.core.math.EulerOrder
import com.cameratrack.core.math.TransformUtils
import com.cameratrack.core.math.Vector3

/**
 * On-device structural validation of a generated FBX file (re-parses the bytes):
 * camera model + camera attribute exist, translation and rotation curves are connected,
 * key counts and times match the frames, timing matches the frame rate, and the first key
 * equals Position 1 (origin + identity in the recording frame).
 *
 * This complements – it does not replace – the real Blender import test performed by
 * tools/blender_validate.py (see TEST_REPORT.md).
 */
object BlenderValidator {

    data class Report(val ok: Boolean, val checks: List<Pair<String, Boolean>>, val details: String) {
        override fun toString() = checks.joinToString("\n") { (n, ok) -> (if (ok) "PASS " else "FAIL ") + n } + "\n" + details
    }

    fun validateFbx(bytes: ByteArray, frames: List<ExportFrame>, settings: ExportSettings): Report {
        val checks = ArrayList<Pair<String, Boolean>>()
        val details = StringBuilder()
        val nodes = try {
            FbxBinary.read(bytes)
        } catch (e: Exception) {
            return Report(false, listOf("FBX parses" to false), e.toString())
        }
        checks += "FBX parses (binary 7400)" to true
        val objects = nodes.firstOrNull { it.name == "Objects" }
        val models = objects?.findAll("Model").orEmpty().filter { it.props.getOrNull(2) == "Camera" }
        checks += "Camera model exists" to (models.size == 1)
        val attrs = objects?.findAll("NodeAttribute").orEmpty().filter { it.props.getOrNull(2) == "Camera" }
        checks += "Camera attribute exists" to (attrs.size == 1)
        val conns = nodes.firstOrNull { it.name == "Connections" }?.children.orEmpty()
        val modelId = models.firstOrNull()?.props?.get(0) as? Long
        val tNode = conns.firstOrNull { it.props.getOrNull(0) == "OP" && it.props.getOrNull(2) == modelId && it.props.getOrNull(3) == "Lcl Translation" }?.props?.get(1)
        val rNode = conns.firstOrNull { it.props.getOrNull(0) == "OP" && it.props.getOrNull(2) == modelId && it.props.getOrNull(3) == "Lcl Rotation" }?.props?.get(1)
        checks += "Translation animation connected" to (tNode != null)
        checks += "Rotation animation connected" to (rNode != null)
        val curves = objects?.findAll("AnimationCurve").orEmpty().associateBy { it.props[0] as Long }
        fun curveFor(nodeId: Any?, ch: String): FbxNode? {
            val cid = conns.firstOrNull { it.props.getOrNull(0) == "OP" && it.props.getOrNull(2) == nodeId && it.props.getOrNull(3) == ch }?.props?.get(1)
            return curves[cid]
        }
        val tc = listOf("d|X", "d|Y", "d|Z").map { curveFor(tNode, it) }
        val rc = listOf("d|X", "d|Y", "d|Z").map { curveFor(rNode, it) }
        checks += "6 animation curves present" to (tc.all { it != null } && rc.all { it != null })
        if (tc.any { it == null } || rc.any { it == null }) return Report(false, checks, details.toString())
        val times = tc[0]!!.find("KeyTime")!!.props[0] as LongArray
        val tv = tc.map { it!!.find("KeyValueFloat")!!.props[0] as FloatArray }
        val rv = rc.map { it!!.find("KeyValueFloat")!!.props[0] as FloatArray }
        checks += "Key count equals frame count (${frames.size})" to (times.size == frames.size && tv.all { it.size == frames.size } && rv.all { it.size == frames.size })
        var timingOk = true
        for (i in times.indices) {
            val expected = FbxBinary.secondsToKTime(i / settings.fps)
            if (kotlin.math.abs(times[i] - expected) > 2) timingOk = false
        }
        checks += "Key times on ${settings.fps} fps frame boundaries" to timingOk
        val gs = nodes.firstOrNull { it.name == "GlobalSettings" }?.find("Properties70")?.children.orEmpty()
        val fpsProp = gs.firstOrNull { it.props[0] == "CustomFrameRate" }?.props?.get(4) as? Double
        checks += "Scene frame rate stored" to (fpsProp == settings.fps)

        // Start pose = Position 1 (unless the range was not rebased and starts later).
        val startsAtOrigin = settings.rangeStartNs == null || settings.rebaseRangeToOrigin
        val p0 = Vector3(tv[0][0].toDouble(), tv[1][0].toDouble(), tv[2][0].toDouble())
        val r0 = TransformUtils.fromEuler(EulerAngles(Math.toRadians(rv[0][0].toDouble()), Math.toRadians(rv[1][0].toDouble()), Math.toRadians(rv[2][0].toDouble()), EulerOrder.XYZ))
        val expectedR0 = FBXExporter.fbxNodeRotation(frames[0].pose.rotation)
        val expectedP0 = frames[0].pose.position * settings.effectiveScale
        val poseOk = p0.distanceTo(expectedP0) < 1e-3 * settings.effectiveScale + 1e-5 && r0.angleTo(expectedR0) < Math.toRadians(0.01)
        checks += "First key matches first frame" to poseOk
        if (startsAtOrigin && !settings.levelHorizon) {
            checks += "Animation starts at Position 1 (origin, identity)" to (p0.length() < 1e-4 && r0.angleTo(FBXExporter.fbxNodeRotation(com.cameratrack.core.math.Quaternion.IDENTITY)) < Math.toRadians(0.01))
        }
        // Compare every key with the expected frame pose.
        var maxPosErr = 0.0
        var maxRotErr = 0.0
        for (i in frames.indices) {
            val p = Vector3(tv[0][i].toDouble(), tv[1][i].toDouble(), tv[2][i].toDouble())
            val r = TransformUtils.fromEuler(EulerAngles(Math.toRadians(rv[0][i].toDouble()), Math.toRadians(rv[1][i].toDouble()), Math.toRadians(rv[2][i].toDouble()), EulerOrder.XYZ))
            maxPosErr = maxOf(maxPosErr, p.distanceTo(frames[i].pose.position * settings.effectiveScale))
            maxRotErr = maxOf(maxRotErr, Math.toDegrees(r.angleTo(FBXExporter.fbxNodeRotation(frames[i].pose.rotation))))
        }
        details.append("max position error %.6f units, max rotation error %.5f deg\n".format(maxPosErr, maxRotErr))
        checks += "All keys reproduce the trajectory (float precision)" to (maxPosErr < 1e-3 * settings.effectiveScale + 1e-5 && maxRotErr < 0.01)
        val moving = frames.size < 2 || frames.any { it.pose.position.distanceTo(frames[0].pose.position) > 1e-4 || it.pose.rotation.angleTo(frames[0].pose.rotation) > 1e-4 }
        checks += "Camera moves during the timeline" to moving
        return Report(checks.all { it.second }, checks, details.toString())
    }
}
