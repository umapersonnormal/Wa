package com.cameratrack.core.export

import com.cameratrack.core.math.EulerAngles
import com.cameratrack.core.math.EulerOrder
import com.cameratrack.core.math.Quaternion
import com.cameratrack.core.math.TransformUtils
import com.cameratrack.core.math.Vector3
import kotlin.math.tan

/**
 * Writes a real animated camera as FBX 7.4 binary:
 *  - GlobalSettings: Y-up, right-handed (UpAxis=Y, FrontAxis=+Z parity, CoordAxis=+X) – the FBX
 *    default; importers convert to their own convention (Blender -> Z-up, Unreal, Unity, ...).
 *  - UnitScaleFactor matches the chosen unit (100 = metres, 1 = centimetres, 0.1 = millimetres),
 *    so physical size is preserved by every importer.
 *  - One Model (Camera) + NodeAttribute (Camera) with focal length / film back / FOV.
 *  - AnimationStack + AnimationLayer + Lcl Translation / Lcl Rotation curve nodes with one key per
 *    frame on X, Y, Z (Euler XYZ in degrees, unwrapped for continuity).
 *
 * World frame = recording frame (Y-up RH, camera −Z forward). FBX cameras look along their
 * local +X axis, so the node rotation is R_fbx = R_rec · Ry(+90°).
 */
class FBXExporter {

    data class CameraOptics(val horizontalFovDeg: Double, val aspectWidth: Int, val aspectHeight: Int)

    data class Result(val bytes: ByteArray, val frameCount: Int, val durationSec: Double)

    private var nextId = 1_000_000L
    private fun id() = nextId++

    fun export(frames: List<ExportFrame>, settings: ExportSettings, optics: CameraOptics, creator: String = "CameraTrack Studio"): Result {
        require(frames.isNotEmpty()) { "No frames to export" }
        val scale = settings.effectiveScale // metres -> chosen unit, times user scale multiplier
        val n = frames.size
        val times = LongArray(n) { FbxBinary.secondsToKTime(frames[it].timeSec) }
        val tx = FloatArray(n); val ty = FloatArray(n); val tz = FloatArray(n)
        val rx = FloatArray(n); val ry = FloatArray(n); val rz = FloatArray(n)
        var prev: EulerAngles? = null
        for (i in 0 until n) {
            val p = frames[i].pose
            val pos = p.position * scale
            tx[i] = pos.x.toFloat(); ty[i] = pos.y.toFloat(); tz[i] = pos.z.toFloat()
            val qFbx = (p.rotation.normalized() * CoordinateConverter.FBX_CAMERA_LOCAL).normalized()
            var e = TransformUtils.toEuler(qFbx, EulerOrder.XYZ)
            prev?.let { e = TransformUtils.compatibleEuler(e, it) }
            prev = e
            rx[i] = Math.toDegrees(e.a).toFloat(); ry[i] = Math.toDegrees(e.b).toFloat(); rz[i] = Math.toDegrees(e.c).toFloat()
        }
        val durationSec = frames.last().timeSec
        val stopTime = times.last()

        val nodes = ArrayList<FbxNode>()
        nodes.add(headerExtension(creator))
        nodes.add(FbxNode("FileId").prop(FbxRaw(FbxBinary.FILE_ID)))
        nodes.add(FbxNode("CreationTime").prop(FbxBinary.TIME_ID))
        nodes.add(FbxNode("Creator").prop(creator))
        nodes.add(globalSettings(settings, stopTime))

        val docId = id()
        val documents = FbxNode("Documents")
        documents.child("Count", 1)
        val doc = documents.child("Document", docId, "Scene", "Scene")
        props70(doc).apply {
            p("SourceObject", "object", "", "")
            p("ActiveAnimStackName", "KString", "", "", "Take 001")
        }
        doc.child("RootNode", 0L)
        nodes.add(documents)
        nodes.add(FbxNode("References"))

        nodes.add(definitions())

        val attrId = id(); val modelId = id(); val stackId = id(); val layerId = id()
        val tNodeId = id(); val rNodeId = id()
        val tCurves = LongArray(3) { id() }
        val rCurves = LongArray(3) { id() }

        val objects = FbxNode("Objects")
        // Camera attribute
        val fovH = optics.horizontalFovDeg
        val aspect = optics.aspectWidth.toDouble() / optics.aspectHeight
        val filmWidthMm = 36.0
        val filmHeightMm = filmWidthMm / aspect
        val focalMm = (filmWidthMm / 2.0) / tan(Math.toRadians(fovH / 2.0))
        val fovV = Math.toDegrees(2.0 * kotlin.math.atan(tan(Math.toRadians(fovH / 2)) / aspect))
        val attr = objects.child("NodeAttribute", attrId, FbxName(settings.cameraName, "NodeAttribute"), "Camera")
        props70(attr).apply {
            p("Position", "Vector", "", "A", 0.0, 0.0, 0.0)
            p("UpVector", "Vector", "", "A", 0.0, 1.0, 0.0)
            p("InterestPosition", "Vector", "", "A", 1.0, 0.0, 0.0)
            p("AspectRatioMode", "enum", "", "", 2)
            p("AspectWidth", "double", "Number", "", optics.aspectWidth.toDouble())
            p("AspectHeight", "double", "Number", "", optics.aspectHeight.toDouble())
            p("FilmWidth", "double", "Number", "", filmWidthMm / 25.4)
            p("FilmHeight", "double", "Number", "", filmHeightMm / 25.4)
            p("FilmAspectRatio", "double", "Number", "", aspect)
            p("ApertureMode", "enum", "", "", 3) // focal length
            p("GateFit", "enum", "", "", 2)      // horizontal
            p("FieldOfView", "FieldOfView", "", "A", fovH)
            p("FieldOfViewX", "FieldOfViewX", "", "A", fovH)
            p("FieldOfViewY", "FieldOfViewY", "", "A", fovV)
            p("FocalLength", "double", "Number", "A", focalMm)
            p("NearPlane", "double", "Number", "", 0.01 * settings.unit.perMetre)
            p("FarPlane", "double", "Number", "", 1000.0 * settings.unit.perMetre)
        }
        attr.child("TypeFlags", "Camera")
        attr.child("GeometryVersion", 124)
        attr.child("Position", 0.0, 0.0, 0.0)
        attr.child("Up", 0.0, 1.0, 0.0)
        attr.child("LookAt", 1.0, 0.0, 0.0)
        attr.child("ShowInfoOnMoving", 1)
        attr.child("ShowAudio", 0)
        attr.child("AudioColor", 0.0, 1.0, 0.0)
        attr.child("CameraOrthoZoom", 1.0)

        val model = objects.child("Model", modelId, FbxName(settings.cameraName, "Model"), "Camera")
        model.child("Version", 232)
        props70(model).apply {
            p("RotationOrder", "enum", "", "", 0)
            p("InheritType", "enum", "", "", 1)
            p("DefaultAttributeIndex", "int", "Integer", "", 0)
            p("Lcl Translation", "Lcl Translation", "", "A+", tx[0].toDouble(), ty[0].toDouble(), tz[0].toDouble())
            p("Lcl Rotation", "Lcl Rotation", "", "A+", rx[0].toDouble(), ry[0].toDouble(), rz[0].toDouble())
            p("Lcl Scaling", "Lcl Scaling", "", "A", 1.0, 1.0, 1.0)
        }
        model.child("MultiLayer", 0)
        model.child("MultiTake", 0)
        model.child("Shading", true)
        model.child("Culling", "CullingOff")

        val stack = objects.child("AnimationStack", stackId, FbxName("Take 001", "AnimStack"), "")
        props70(stack).apply {
            p("LocalStart", "KTime", "Time", "", 0L)
            p("LocalStop", "KTime", "Time", "", stopTime)
            p("ReferenceStart", "KTime", "Time", "", 0L)
            p("ReferenceStop", "KTime", "Time", "", stopTime)
        }
        objects.child("AnimationLayer", layerId, FbxName("BaseLayer", "AnimLayer"), "")

        fun curveNode(nodeId: Long, label: String, x: Float, y: Float, z: Float) {
            val cn = objects.child("AnimationCurveNode", nodeId, FbxName(label, "AnimCurveNode"), "")
            props70(cn).apply {
                p("d|X", "Number", "", "A", x.toDouble())
                p("d|Y", "Number", "", "A", y.toDouble())
                p("d|Z", "Number", "", "A", z.toDouble())
            }
        }
        fun curve(curveId: Long, values: FloatArray) {
            val c = objects.child("AnimationCurve", curveId, FbxName("", "AnimCurve"), "")
            c.child("Default", values[0].toDouble())
            c.child("KeyVer", 4008)
            c.child("KeyTime", times)
            c.child("KeyValueFloat", values)
            // One shared attribute block for all keys (same values Blender's exporter writes).
            c.child("KeyAttrFlags", intArrayOf(24836))
            c.child("KeyAttrDataFloat", floatArrayOf(0f, 0f, 9.419963346924634e-30f, 0f))
            c.child("KeyAttrRefCount", intArrayOf(n))
        }
        curveNode(tNodeId, "T", tx[0], ty[0], tz[0])
        curve(tCurves[0], tx); curve(tCurves[1], ty); curve(tCurves[2], tz)
        curveNode(rNodeId, "R", rx[0], ry[0], rz[0])
        curve(rCurves[0], rx); curve(rCurves[1], ry); curve(rCurves[2], rz)
        nodes.add(objects)

        val conn = FbxNode("Connections")
        fun oo(a: Long, b: Long) = conn.child("C", "OO", a, b)
        fun op(a: Long, b: Long, prop: String) = conn.child("C", "OP", a, b, prop)
        oo(modelId, 0L)
        oo(attrId, modelId)
        oo(layerId, stackId)
        oo(tNodeId, layerId)
        op(tNodeId, modelId, "Lcl Translation")
        op(tCurves[0], tNodeId, "d|X"); op(tCurves[1], tNodeId, "d|Y"); op(tCurves[2], tNodeId, "d|Z")
        oo(rNodeId, layerId)
        op(rNodeId, modelId, "Lcl Rotation")
        op(rCurves[0], rNodeId, "d|X"); op(rCurves[1], rNodeId, "d|Y"); op(rCurves[2], rNodeId, "d|Z")
        nodes.add(conn)

        val takes = FbxNode("Takes")
        takes.child("Current", "Take 001")
        val take = takes.child("Take", "Take 001")
        take.child("FileName", "Take_001.tak")
        take.child("LocalTime", 0L, stopTime)
        take.child("ReferenceTime", 0L, stopTime)
        nodes.add(takes)

        return Result(FbxBinary.write(nodes), n, durationSec)
    }

    private class P70(val node: FbxNode) {
        fun p(name: String, type: String, label: String, flags: String, vararg values: Any) {
            val c = node.child("P", name, type, label, flags)
            values.forEach { c.props.add(it) }
        }
    }

    private fun props70(parent: FbxNode) = P70(parent.child("Properties70"))

    private fun headerExtension(creator: String): FbxNode {
        val h = FbxNode("FBXHeaderExtension")
        h.child("FBXHeaderVersion", 1003)
        h.child("FBXVersion", FbxBinary.VERSION)
        h.child("EncryptionType", 0)
        val ts = h.child("CreationTimeStamp")
        ts.child("Version", 1000)
        ts.child("Year", 1970); ts.child("Month", 1); ts.child("Day", 1)
        ts.child("Hour", 10); ts.child("Minute", 0); ts.child("Second", 0); ts.child("Millisecond", 0)
        h.child("Creator", creator)
        val si = h.child("SceneInfo", FbxName("GlobalInfo", "SceneInfo"), "UserData")
        si.child("Type", "UserData")
        si.child("Version", 100)
        val md = si.child("MetaData")
        md.child("Version", 100)
        md.child("Title", "CameraTrack Studio camera")
        md.child("Subject", ""); md.child("Author", ""); md.child("Keywords", ""); md.child("Revision", ""); md.child("Comment", "")
        props70(si).apply {
            p("Original|ApplicationVendor", "KString", "", "", "CameraTrack Studio")
            p("Original|ApplicationName", "KString", "", "", "CameraTrack Studio")
            p("Original|ApplicationVersion", "KString", "", "", "1.0")
        }
        return h
    }

    private fun timeMode(fps: Double): Int = when (fps) {
        24.0 -> 11; 25.0 -> 10; 30.0 -> 6; 50.0 -> 4; 60.0 -> 3; 120.0 -> 1; 100.0 -> 2; 48.0 -> 5
        else -> 14
    }

    private fun globalSettings(s: ExportSettings, stopTime: Long): FbxNode {
        val g = FbxNode("GlobalSettings")
        g.child("Version", 1000)
        props70(g).apply {
            p("UpAxis", "int", "Integer", "", 1)
            p("UpAxisSign", "int", "Integer", "", 1)
            p("FrontAxis", "int", "Integer", "", 2)
            p("FrontAxisSign", "int", "Integer", "", 1)
            p("CoordAxis", "int", "Integer", "", 0)
            p("CoordAxisSign", "int", "Integer", "", 1)
            p("OriginalUpAxis", "int", "Integer", "", 1)
            p("OriginalUpAxisSign", "int", "Integer", "", 1)
            p("UnitScaleFactor", "double", "Number", "", s.unit.fbxUnitScaleFactor)
            p("OriginalUnitScaleFactor", "double", "Number", "", s.unit.fbxUnitScaleFactor)
            p("AmbientColor", "ColorRGB", "Color", "", 0.0, 0.0, 0.0)
            p("DefaultCamera", "KString", "", "", "Producer Perspective")
            p("TimeMode", "enum", "", "", timeMode(s.fps))
            p("TimeSpanStart", "KTime", "Time", "", 0L)
            p("TimeSpanStop", "KTime", "Time", "", stopTime)
            p("CustomFrameRate", "double", "Number", "", s.fps)
        }
        return g
    }

    private fun definitions(): FbxNode {
        val d = FbxNode("Definitions")
        d.child("Version", 100)
        d.child("Count", 7)
        fun type(name: String, count: Int, template: String? = null, fill: (P70.() -> Unit)? = null) {
            val t = d.child("ObjectType", name)
            t.child("Count", count)
            if (template != null) {
                val pt = t.child("PropertyTemplate", template)
                fill?.invoke(props70(pt))
            }
        }
        type("GlobalSettings", 1)
        type("NodeAttribute", 1, "FbxCamera") {
            p("Position", "Vector", "", "A", 0.0, 0.0, -50.0)
            p("UpVector", "Vector", "", "A", 0.0, 1.0, 0.0)
            p("InterestPosition", "Vector", "", "A", 0.0, 0.0, 0.0)
            p("FieldOfView", "FieldOfView", "", "A", 25.114999771118164)
            p("FocalLength", "Number", "", "A", 34.89327621672628)
            p("ApertureMode", "enum", "", "", 2)
            p("FilmWidth", "double", "Number", "", 0.816)
            p("FilmHeight", "double", "Number", "", 0.612)
        }
        type("Model", 1, "FbxNode") {
            p("RotationOrder", "enum", "", "", 0)
            p("InheritType", "enum", "", "", 0)
            p("Lcl Translation", "Lcl Translation", "", "A", 0.0, 0.0, 0.0)
            p("Lcl Rotation", "Lcl Rotation", "", "A", 0.0, 0.0, 0.0)
            p("Lcl Scaling", "Lcl Scaling", "", "A", 1.0, 1.0, 1.0)
            p("Visibility", "Visibility", "", "A", 1.0)
        }
        type("AnimationStack", 1, "FbxAnimStack") {
            p("Description", "KString", "", "", "")
            p("LocalStart", "KTime", "Time", "", 0L)
            p("LocalStop", "KTime", "Time", "", 0L)
            p("ReferenceStart", "KTime", "Time", "", 0L)
            p("ReferenceStop", "KTime", "Time", "", 0L)
        }
        type("AnimationLayer", 1, "FbxAnimLayer") {
            p("Weight", "Number", "", "A", 100.0)
            p("Mute", "bool", "", "", 0)
            p("Solo", "bool", "", "", 0)
            p("Lock", "bool", "", "", 0)
            p("BlendMode", "enum", "", "", 0)
        }
        type("AnimationCurveNode", 2, "FbxAnimCurveNode") {
            p("d", "Compound", "", "")
        }
        type("AnimationCurve", 6)
        return d
    }

    companion object {
        /** Expected FBX node rotation for a recording-frame camera rotation (used by validators/tests). */
        fun fbxNodeRotation(qRec: Quaternion): Quaternion = (qRec * CoordinateConverter.FBX_CAMERA_LOCAL).normalized()

        /** Camera look direction for a given FBX node rotation (FBX cameras look along +X). */
        fun fbxLookDirection(qNode: Quaternion): Vector3 = qNode.rotate(Vector3.UNIT_X)
    }
}
