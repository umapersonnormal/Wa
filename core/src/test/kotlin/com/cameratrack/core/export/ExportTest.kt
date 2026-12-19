package com.cameratrack.core.export

import com.cameratrack.core.TestTrajectories
import com.cameratrack.core.math.Pose3D
import com.cameratrack.core.math.Quaternion
import com.cameratrack.core.math.TransformUtils
import com.cameratrack.core.math.Vector3
import com.cameratrack.core.playback.MotionTrack
import com.cameratrack.core.recording.CameraIntrinsicsDto
import com.cameratrack.core.recording.InitialReferenceDto
import com.cameratrack.core.recording.PoseDto
import com.cameratrack.core.recording.QuatDto
import com.cameratrack.core.recording.SessionMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.StringWriter

class CoordinateConverterTest {

    private fun lookDir(conv: CoordinateConverter, q: Quaternion, targetLocalLook: Vector3) = conv.convertRotationMatrix(q) * targetLocalLook

    @Test
    fun blenderAxes() {
        val c = CoordinateConverter(CoordinatePreset.BLENDER)
        assertTrue(c.convertPosition(Vector3(1.0, 0.0, 0.0)).approxEquals(Vector3(1.0, 0.0, 0.0)))   // right -> +X
        assertTrue(c.convertPosition(Vector3(0.0, 1.0, 0.0)).approxEquals(Vector3(0.0, 0.0, 1.0)))   // up -> +Z
        assertTrue(c.convertPosition(Vector3(0.0, 0.0, -1.0)).approxEquals(Vector3(0.0, 1.0, 0.0))) // forward -> +Y
        assertTrue(!c.isLeftHanded)
        // identity camera looks along Blender +Y, up +Z; Euler XYZ = (90, 0, 0)
        assertTrue(lookDir(c, Quaternion.IDENTITY, Vector3(0.0, 0.0, -1.0)).approxEquals(Vector3(0.0, 1.0, 0.0), 1e-12))
        val e = c.euler(Quaternion.IDENTITY)
        assertEquals(90.0, Math.toDegrees(e.a), 1e-9); assertEquals(0.0, Math.toDegrees(e.b), 1e-9); assertEquals(0.0, Math.toDegrees(e.c), 1e-9)
        // yaw left 30° in the recording -> +30° about Blender Z (counter-clockwise seen from above)
        val e2 = c.euler(Quaternion.fromAxisAngle(Vector3.UNIT_Y, Math.toRadians(30.0)))
        assertEquals(30.0, Math.toDegrees(e2.c), 1e-9)
        // look direction after yaw left: towards -X in Blender
        assertTrue(lookDir(c, Quaternion.fromAxisAngle(Vector3.UNIT_Y, Math.PI / 2), Vector3(0.0, 0.0, -1.0)).approxEquals(Vector3(-1.0, 0.0, 0.0), 1e-12))
        // tilt up -> looks up (+Z)
        assertTrue(lookDir(c, Quaternion.fromAxisAngle(Vector3.UNIT_X, Math.PI / 2), Vector3(0.0, 0.0, -1.0)).approxEquals(Vector3(0.0, 0.0, 1.0), 1e-12))
    }

    @Test
    fun unityAxes() {
        val c = CoordinateConverter(CoordinatePreset.UNITY)
        assertTrue(c.convertPosition(Vector3(1.0, 0.0, 0.0)).approxEquals(Vector3(1.0, 0.0, 0.0)))
        assertTrue(c.convertPosition(Vector3(0.0, 1.0, 0.0)).approxEquals(Vector3(0.0, 1.0, 0.0)))
        assertTrue(c.convertPosition(Vector3(0.0, 0.0, -1.0)).approxEquals(Vector3(0.0, 0.0, 1.0)))
        assertTrue(c.isLeftHanded)
        assertTrue(c.convertRotation(Quaternion.IDENTITY).approxEquals(Quaternion.IDENTITY)) // camera at rest looks +Z
        // yaw left (counter-clockwise from above) = negative Unity Y rotation (Unity yaw is clockwise-positive)
        val q = c.convertRotation(Quaternion.fromAxisAngle(Vector3.UNIT_Y, Math.toRadians(30.0)))
        val look = q.rotate(Vector3.UNIT_Z)
        assertTrue(look.x < 0) // turned to the left (-X)
        val e = c.euler(Quaternion.fromAxisAngle(Vector3.UNIT_Y, Math.toRadians(30.0)))
        assertEquals(-30.0, Math.toDegrees(e.c), 1e-9) // order ZXY: c is the Y angle
    }

    @Test
    fun unrealAxes() {
        val c = CoordinateConverter(CoordinatePreset.UNREAL, 100.0)
        assertTrue(c.convertPosition(Vector3(0.0, 0.0, -1.0)).approxEquals(Vector3(100.0, 0.0, 0.0))) // forward -> +X cm
        assertTrue(c.convertPosition(Vector3(1.0, 0.0, 0.0)).approxEquals(Vector3(0.0, 100.0, 0.0)))  // right -> +Y
        assertTrue(c.convertPosition(Vector3(0.0, 1.0, 0.0)).approxEquals(Vector3(0.0, 0.0, 100.0)))  // up -> +Z
        assertTrue(c.isLeftHanded)
        val rest = c.unrealRotator(Quaternion.IDENTITY)
        rest.forEach { assertEquals(0.0, it, 1e-9) }
        // yaw left 30° -> UE yaw -30 (UE yaw positive turns right)
        val yl = c.unrealRotator(Quaternion.fromAxisAngle(Vector3.UNIT_Y, Math.toRadians(30.0)))
        assertEquals(-30.0, yl[1], 1e-9); assertEquals(0.0, yl[0], 1e-9); assertEquals(0.0, yl[2], 1e-9)
        // tilt up 20° -> UE pitch +20
        val tu = c.unrealRotator(Quaternion.fromAxisAngle(Vector3.UNIT_X, Math.toRadians(20.0)))
        assertEquals(20.0, tu[0], 1e-9)
        // look direction column 0 = forward
        val m = c.convertRotationMatrix(Quaternion.fromAxisAngle(Vector3.UNIT_X, Math.toRadians(20.0)))
        assertTrue(m.column(0).z > 0)
    }

    @Test
    fun customMappingEqualsBlenderPresetWhenConfiguredSo() {
        val custom = CustomMapping(SignedAxis(0, 1), SignedAxis(2, -1), SignedAxis(1, 1), SignedAxis(2, -1), SignedAxis(1, 1))
        val a = CoordinateConverter(CoordinatePreset.CUSTOM, 1.0, custom)
        val b = CoordinateConverter(CoordinatePreset.BLENDER)
        val q = TransformUtils.fromPitchYawRoll(12.0, -40.0, 7.0)
        assertTrue(a.convertRotation(q).approxEquals(b.convertRotation(q), 1e-12))
        assertTrue(a.convertPosition(Vector3(1.0, 2.0, 3.0)).approxEquals(b.convertPosition(Vector3(1.0, 2.0, 3.0))))
    }

    @Test
    fun conversionPreservesRigidMotion() {
        // distances and relative angles are invariant under conversion
        for (preset in listOf(CoordinatePreset.BLENDER, CoordinatePreset.UNITY, CoordinatePreset.UNREAL, CoordinatePreset.RECORDING_Y_UP)) {
            val c = CoordinateConverter(preset)
            val a = Pose3D(Vector3(0.3, -0.2, 1.0), TransformUtils.fromPitchYawRoll(10.0, 20.0, 30.0))
            val b = Pose3D(Vector3(-1.0, 0.5, 0.2), TransformUtils.fromPitchYawRoll(-5.0, 80.0, 0.0))
            assertEquals(a.position.distanceTo(b.position), c.convertPosition(a.position).distanceTo(c.convertPosition(b.position)), 1e-12)
            assertEquals(a.rotation.angleTo(b.rotation), c.convertRotation(a.rotation).angleTo(c.convertRotation(b.rotation)), 1e-9)
        }
    }
}

class ExportTest {
    private val outDir = File(System.getProperty("ctrk.testOutputDir") ?: "build/test-exports").also { it.mkdirs() }

    private fun meta(name: String) = SessionMetadata(
        sessionId = name, name = name, createdEpochMs = 0, targetRateHz = 60, imuPropagation = true,
        initialReference = InitialReferenceDto(PoseDto(0.0, 1.5, 0.0, 0.0, 0.0, 0.0, 1.0), QuatDto(0.0, 0.0, 0.0, 1.0), listOf(0.0, 1.0, 0.0), 0, "VIO_6DOF"),
        intrinsics = CameraIntrinsicsDto(listOf(1500.0, 1500.0), listOf(960.0, 540.0), 1920, 1080)
    )

    @Test
    fun fbxRoundTripAndSelfValidation() {
        val samples = TestTrajectories.samples(60.0, 4.0, TestTrajectories.walkAndTurn)
        val settings = ExportSettings(fps = 30.0)
        val frames = Resampler.frames(MotionTrack.fromSamples(samples), settings)
        assertEquals(121, frames.size)
        val res = FBXExporter().export(frames, settings, FBXExporter.CameraOptics(65.0, 1920, 1080))
        assertTrue(res.bytes.size > 2000)
        val report = BlenderValidator.validateFbx(res.bytes, frames, settings)
        println(report)
        assertTrue(report.toString(), report.ok)
        // a static camera must be flagged by the validator's "moves" check
        val still = Resampler.frames(MotionTrack.fromSamples(TestTrajectories.samples(60.0, 1.0, { Pose3D.IDENTITY })), settings)
        val r2 = BlenderValidator.validateFbx(FBXExporter().export(still, settings, FBXExporter.CameraOptics(65.0, 1920, 1080)).bytes, still, settings)
        assertTrue(!r2.ok)
    }

    @Test
    fun resamplerRespectsFpsRangeAndLevel() {
        val track = MotionTrack.fromSamples(TestTrajectories.samples(60.0, 4.0, TestTrajectories.forwardOnly))
        for (fps in ExportSettings.FRAME_RATES) {
            val fr = Resampler.frames(track, ExportSettings(fps = fps))
            assertEquals((4.0 * fps).toInt() + 1, fr.size)
            assertEquals(4.0, fr.last().timeSec, 1e-9)
            assertEquals(-2.0, fr.last().pose.position.z, 1e-6)
        }
        val range = Resampler.frames(track, ExportSettings(fps = 25.0, rangeStartNs = 1_000_000_000, rangeEndNs = 2_000_000_000))
        assertEquals(26, range.size)
        assertEquals(-0.5, range.first().pose.position.z, 1e-6)
        val rebased = Resampler.frames(track, ExportSettings(fps = 25.0, rangeStartNs = 1_000_000_000, rangeEndNs = 2_000_000_000, rebaseRangeToOrigin = true))
        assertTrue(rebased.first().pose.position.approxEquals(Vector3.ZERO, 1e-9))
        val l = Quaternion.fromAxisAngle(Vector3.UNIT_X, Math.toRadians(-20.0))
        val leveled = Resampler.frames(track, ExportSettings(levelHorizon = true), l)
        assertTrue(leveled.first().pose.rotation.approxEquals(l, 1e-12))
    }

    @Test
    fun csvAndJsonExports() {
        val samples = TestTrajectories.samples(60.0, 2.0, TestTrajectories.walkAndTurn)
        val conv = CoordinateConverter(CoordinatePreset.BLENDER)
        val sw = StringWriter()
        CSVExporter.writeSamples(samples, conv, sw)
        val lines = sw.toString().trim().lines()
        val header = lines.first { !it.startsWith("#") }
        val cols = header.split(',').size
        val data = lines.filter { !it.startsWith("#") }.drop(1)
        assertEquals(samples.size, data.size)
        assertTrue(data.all { it.split(',').size == cols })
        // JSON
        val settings = ExportSettings(fps = 24.0)
        val frames = Resampler.frames(MotionTrack.fromSamples(samples), settings)
        val obj = JSONExporter.build(meta("j"), samples, frames, conv, settings)
        val jw = StringWriter()
        JSONExporter.write(obj, jw)
        val (m2, s2) = JSONExporter.parse(jw.toString())
        assertEquals("j", m2.name)
        assertEquals(samples, s2)
    }

    @Test
    fun bvhAndBlenderScriptStructure() {
        val samples = TestTrajectories.samples(60.0, 1.0, TestTrajectories.yawLeft)
        val settings = ExportSettings(fps = 25.0)
        val frames = Resampler.frames(MotionTrack.fromSamples(samples), settings)
        val bw = StringWriter()
        BVHExporter.write(frames, settings, bw)
        val bvh = bw.toString()
        assertTrue(bvh.contains("Frames: ${frames.size}"))
        assertTrue(bvh.contains("Frame Time: 0.040000"))
        val motion = bvh.substringAfter("Frame Time: 0.040000\n").trim().lines()
        assertEquals(frames.size, motion.size)
        assertTrue(motion.all { it.trim().split(' ').size == 6 })
        val pw = StringWriter()
        BlenderScriptExporter.write(frames, settings, 65.0, 1920, 1080, pw)
        assertTrue(pw.toString().contains("keyframe_insert"))
    }

    /** Generates FBX/py/JSON files consumed by tools/blender_validate.py (real Blender import test). */
    @Test
    fun generateBlenderValidationSet() {
        data class Case(val name: String, val traj: (Double) -> Pose3D, val seconds: Double, val settings: ExportSettings)
        val cases = listOf(
            Case("walk_turn_30fps_m", TestTrajectories.walkAndTurn, 4.0, ExportSettings(fps = 30.0)),
            Case("walk_turn_24fps_cm", TestTrajectories.walkAndTurn, 4.0, ExportSettings(fps = 24.0, unit = ExportUnit.CENTIMETERS)),
            Case("walk_turn_25fps_mm", TestTrajectories.walkAndTurn, 4.0, ExportSettings(fps = 25.0, unit = ExportUnit.MILLIMETERS)),
            Case("spin_60fps", TestTrajectories.spin, 4.0, ExportSettings(fps = 60.0)),
            Case("forward_50fps", TestTrajectories.forwardOnly, 2.0, ExportSettings(fps = 50.0)),
            Case("right_30fps", TestTrajectories.rightOnly, 2.0, ExportSettings(fps = 30.0)),
            Case("up_30fps", TestTrajectories.upOnly, 2.0, ExportSettings(fps = 30.0)),
            Case("yaw_left_30fps", TestTrajectories.yawLeft, 2.0, ExportSettings(fps = 30.0)),
            Case("tilt_up_30fps", TestTrajectories.tiltUp, 2.0, ExportSettings(fps = 30.0)),
            Case("roll_right_30fps", TestTrajectories.rollRight, 2.0, ExportSettings(fps = 30.0)),
            Case("walk_turn_30fps_vmd_pivot", TestTrajectories.walkAndTurn, 4.0, ExportSettings(fps = 30.0, mmdTargetDistanceMeters = 3.6))
        )
        val mgr = ExportManager()
        for (c in cases) {
            val samples = TestTrajectories.samples(60.0, c.seconds, c.traj)
            val s = c.settings.copy(preset = CoordinatePreset.BLENDER, cameraName = c.name)
            val outs = mgr.export(meta(c.name), samples, s, setOf(ExportFormat.FBX, ExportFormat.JSON, ExportFormat.BLENDER_PY, ExportFormat.CSV, ExportFormat.BVH, ExportFormat.VMD), outDir, c.name)
            val fbx = outs.first { it.format == ExportFormat.FBX }
            assertTrue(fbx.validation!!.toString(), fbx.validation!!.ok)
        }
        println("Blender validation set written to ${outDir.absolutePath}")
    }
}
