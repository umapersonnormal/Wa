package com.cameratrack.core.export

import com.cameratrack.core.TestTrajectories
import com.cameratrack.core.math.Pose3D
import com.cameratrack.core.playback.MotionTrack
import com.cameratrack.core.recording.CameraIntrinsicsDto
import com.cameratrack.core.recording.SessionMetadata
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

class VMDExporterTest {

    private fun frames(traj: (Double) -> Pose3D, seconds: Double, fps: Double = 30.0): List<ExportFrame> =
        Resampler.frames(MotionTrack.fromSamples(TestTrajectories.samples(60.0, seconds, traj)), ExportSettings(fps = fps))

    @Test
    fun fileLayoutMatchesVmdSpec() {
        val f = frames(TestTrajectories.walkAndTurn, 4.0)
        val bytes = VMDExporter.export(f, VMDExporter.Options(verticalFovDeg = 40.0))
        assertEquals(VMDExporter.HEADER_SIZE + 12 + f.size * VMDExporter.CAMERA_KEY_SIZE + 12, bytes.size)
        assertEquals("Vocaloid Motion Data 0002", String(bytes, 0, 25, Charsets.US_ASCII))
        assertEquals(0, bytes[25].toInt())
        // "カメラ・照明" in Shift-JIS, zero padded to 20 bytes
        assertEquals("カメラ・照明", String(bytes.copyOfRange(30, 42), charset("windows-31j")))
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        b.position(50)
        assertEquals(0, b.int); assertEquals(0, b.int); assertEquals(f.size, b.int)
        b.position(bytes.size - 12)
        assertEquals(0, b.int); assertEquals(0, b.int); assertEquals(0, b.int)
        val keys = VMDExporter.readCameraKeys(bytes)
        assertEquals(f.size, keys.size)
        keys.forEachIndexed { i, k ->
            assertEquals(i, k.frame)
            assertEquals(40, k.viewAngleDeg)
            assertTrue(k.perspective)
            assertArrayEquals(byteArrayOf(20, 107, 20, 107, 20, 107, 20, 107, 20, 107, 20, 107, 20, 107, 20, 107, 20, 107, 20, 107, 20, 107, 20, 107), k.interpolation)
        }
    }

    @Test
    fun position1IsMmdOriginLookingForward() {
        val k = VMDExporter.keys(frames(TestTrajectories.forwardOnly, 1.0), VMDExporter.Options(40.0))
        // Position 1: pivot at origin, rotation zero (MMD default camera orientation looks along +Z in MMD = forward)
        k[0].location.forEach { assertEquals(0f, it, 1e-6f) }
        k[0].rotation.forEach { assertEquals(0f, it, 1e-6f) }
        // 0.5 m/s forward for 1 s = 0.5 m = 6.25 MMD units along MMD +Z
        val last = k.last()
        assertEquals(0f, last.location[0], 1e-4f); assertEquals(0f, last.location[1], 1e-4f)
        assertEquals(6.25f, last.location[2], 1e-3f)
    }

    @Test
    fun axesUpAndRight() {
        val up = VMDExporter.keys(frames(TestTrajectories.upOnly, 2.0), VMDExporter.Options(40.0)).last()
        assertEquals(0.5 / 0.08, up.location[1].toDouble(), 1e-3) // MMD Y is up
        val right = VMDExporter.keys(frames(TestTrajectories.rightOnly, 2.0), VMDExporter.Options(40.0)).last()
        assertEquals(1.0 / 0.08, right.location[0].toDouble(), 1e-3) // MMD X
    }

    @Test
    fun roundTripReproducesEveryPose() {
        for ((traj, secs) in listOf(TestTrajectories.walkAndTurn to 4.0, TestTrajectories.spin to 4.0, TestTrajectories.tiltUp to 2.0, TestTrajectories.rollRight to 2.0)) {
            for (dist in listOf(0.0, 3.6)) {
                val f = frames(traj, secs)
                val o = VMDExporter.Options(40.0, targetDistanceMeters = dist, scale = 1.0)
                val keys = VMDExporter.readCameraKeys(VMDExporter.export(f, o))
                for (i in f.indices) {
                    val (p, q) = VMDExporter.cameraPose(keys[i], o)
                    assertTrue("pos $i", p.distanceTo(f[i].pose.position) < 1e-4)
                    assertTrue("rot $i", q.angleTo(f[i].pose.rotation) < Math.toRadians(0.01))
                }
            }
        }
    }

    @Test
    fun eulerIsContinuousForFullSpin() {
        val keys = VMDExporter.keys(frames(TestTrajectories.spin, 4.0), VMDExporter.Options(40.0))
        for (i in 1 until keys.size) for (a in 0..2) assertTrue(abs(keys[i].rotation[a] - keys[i - 1].rotation[a]) < 0.5f)
        // two full turns accumulate instead of wrapping
        assertTrue(abs(keys.last().rotation[1]) > 3 * Math.PI)
    }

    @Test
    fun managerResamplesAt30FpsAndUsesVerticalFov() {
        val dir = File(System.getProperty("ctrk.testOutputDir") ?: "build/test-exports").also { it.mkdirs() }
        val meta = SessionMetadata(sessionId = "v", name = "v", createdEpochMs = 0, targetRateHz = 60, imuPropagation = true,
            intrinsics = CameraIntrinsicsDto(listOf(1500.0, 1500.0), listOf(960.0, 540.0), 1920, 1080))
        val samples = TestTrajectories.samples(60.0, 2.0, TestTrajectories.walkAndTurn)
        val out = ExportManager().export(meta, samples, ExportSettings(fps = 60.0), setOf(ExportFormat.VMD), dir, "vmd_check")
        val keys = VMDExporter.readCameraKeys(out.single().file.readBytes())
        assertEquals(61, keys.size) // 2 s at 30 fps, frames 0..60
        val hFov = meta.intrinsics!!.horizontalFovDeg()
        assertEquals(Math.round(VMDExporter.verticalFov(hFov, 1920, 1080)).toInt(), keys[0].viewAngleDeg)
    }
}
