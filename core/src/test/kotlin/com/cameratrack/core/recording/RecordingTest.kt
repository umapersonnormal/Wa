package com.cameratrack.core.recording

import com.cameratrack.core.TestTrajectories
import com.cameratrack.core.math.Pose3D
import com.cameratrack.core.math.Quaternion
import com.cameratrack.core.math.Vector3
import com.cameratrack.core.tracking.SampleFlags
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.RandomAccessFile

class RecordingTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun writeReadPreservesEveryFieldAndOrder() {
        val samples = TestTrajectories.samples(120.0, 3.0, TestTrajectories.walkAndTurn)
        val f = tmp.newFile("a.ctrk")
        MotionFileWriter(f, 123L).use { w -> samples.forEach { w.append(it) } }
        val r = MotionFileFormat.readAll(f)
        assertEquals(samples.size, r.samples.size)
        assertEquals(0L, r.truncatedBytes)
        assertEquals(123L, r.header.createdEpochMs)
        assertEquals(samples, r.samples)
        for (i in 1 until r.samples.size) assertTrue(r.samples[i].timestampNs > r.samples[i - 1].timestampNs)
        assertEquals(MotionFileFormat.HEADER_SIZE + samples.size.toLong() * MotionFileFormat.RECORD_SIZE, f.length())
    }

    @Test
    fun crashMidRecordIsRecoverable() {
        val samples = TestTrajectories.samples(60.0, 2.0, TestTrajectories.forwardOnly)
        val f = tmp.newFile("b.ctrk")
        val w = MotionFileWriter(f, 1L)
        samples.forEach { w.append(it) }
        w.checkpoint() // all samples durable
        // simulate a crash in the middle of writing the next record
        RandomAccessFile(f, "rw").use { it.seek(it.length()); it.write(ByteArray(40) { 7 }) }
        val r = MotionFileFormat.readAll(f)
        assertEquals(samples.size, r.samples.size)
        assertEquals(40L, r.truncatedBytes)
        assertEquals(samples.size, MotionFileFormat.repair(f))
        // continue appending after recovery
        MotionFileWriter(f, 1L, append = true).use { aw ->
            assertEquals(samples.size.toLong(), aw.recordsWritten)
            aw.append(samples.last().copy(timestampNs = samples.last().timestampNs + 1, sessionTimeNs = samples.last().sessionTimeNs + 1, flags = SampleFlags.RECOVERED))
        }
        val r2 = MotionFileFormat.readAll(f)
        assertEquals(samples.size + 1, r2.samples.size)
        assertEquals(0L, r2.truncatedBytes)
    }

    @Test
    fun longRecordingThirtyMinutesAt120Hz() {
        // 30 min @120 Hz = 216000 samples (~20 MB); checks throughput and integrity.
        val f = tmp.newFile("long.ctrk")
        val n = 30 * 60 * 120
        val start = System.nanoTime()
        MotionFileWriter(f, 1L).use { w ->
            for (i in 0 until n) {
                val t = i / 120.0
                val s = MotionSample.create(i * 8_333_333L, i * 8_333_333L, Pose3D(Vector3(t * 0.01, 0.0, -t * 0.02), Quaternion.fromAxisAngle(Vector3.UNIT_Y, t * 0.01)),
                    Vector3.ZERO, Vector3.ZERO, 1, SampleFlags.AR_POSE, 1.0, i.toLong())
                w.append(s)
                if (i % 240 == 0) w.checkpoint()
            }
        }
        val writeMs = (System.nanoTime() - start) / 1e6
        val r = MotionFileFormat.readAll(f)
        assertEquals(n, r.samples.size)
        for (i in 1 until n) assertTrue(r.samples[i].sessionTimeNs > r.samples[i - 1].sessionTimeNs)
        println("30-min recording: ${f.length() / 1e6} MB written in $writeMs ms")
    }

    @Test
    fun metadataJsonRoundTrip() {
        val m = SessionMetadata(
            sessionId = "s1", name = "Take 1", createdEpochMs = 99, targetRateHz = 60, imuPropagation = true,
            initialReference = InitialReferenceDto(PoseDto(1.0, 2.0, 3.0, 0.0, 0.0, 0.0, 1.0), QuatDto(0.0, 0.0, 0.0, 1.0), listOf(0.0, 1.0, 0.0), 5, "VIO_6DOF"),
            intrinsics = CameraIntrinsicsDto(listOf(1000.0, 1000.0), listOf(960.0, 540.0), 1920, 1080),
            sampleCount = 10
        )
        val back = SessionMetadata.fromJson(m.toJson())
        assertEquals(m, back)
        assertEquals(87.66, m.intrinsics!!.horizontalFovDeg(), 0.01)
        // forward compatibility: unknown keys ignored
        val extended = m.toJson().replaceFirst("{", "{\"futureField\": 42,")
        assertEquals(m, SessionMetadata.fromJson(extended))
    }

    @Test
    fun rejectsForeignFiles() {
        val f = tmp.newFile("x.ctrk")
        f.writeBytes(ByteArray(100) { 1 })
        try {
            MotionFileFormat.readAll(f); throw AssertionError("expected failure")
        } catch (e: java.io.IOException) {
            assertTrue(e.message!!.contains("Not a CameraTrack"))
        }
    }
}
