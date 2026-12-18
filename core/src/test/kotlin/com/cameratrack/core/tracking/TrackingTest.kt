package com.cameratrack.core.tracking

import com.cameratrack.core.math.Pose3D
import com.cameratrack.core.math.Quaternion
import com.cameratrack.core.math.TransformUtils
import com.cameratrack.core.math.Vector3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

class ReferenceFrameManagerTest {

    private val start = Pose3D(Vector3(0.4, 1.3, -2.0), TransformUtils.fromPitchYawRoll(-10.0, 35.0, 3.0))

    @Test
    fun position1EstablishedAtOriginWithIdentity() {
        val r = ReferenceFrameManager()
        assertNull(r.toRelative(start))
        assertTrue(r.recenter(start, 1L))
        assertEquals(ReferenceFrameManager.State.READY, r.state)
        val rel = r.toRelative(start)!!
        assertTrue(rel.position.approxEquals(Vector3.ZERO, 1e-12))
        assertTrue(rel.rotation.approxEquals(Quaternion.IDENTITY, 1e-12))
    }

    @Test
    fun movementAfterRecenterIsInCameraFrame() {
        val r = ReferenceFrameManager()
        r.recenter(start, 1L)
        val q = start.rotation
        fun moved(local: Vector3) = Pose3D(start.position + q.rotate(local), q)
        assertTrue(r.toRelative(moved(Vector3(0.0, 0.0, -1.0)))!!.position.approxEquals(Vector3(0.0, 0.0, -1.0), 1e-9)) // forward
        assertTrue(r.toRelative(moved(Vector3(0.0, 0.0, 1.0)))!!.position.approxEquals(Vector3(0.0, 0.0, 1.0), 1e-9))   // backward
        assertTrue(r.toRelative(moved(Vector3(-0.5, 0.0, 0.0)))!!.position.approxEquals(Vector3(-0.5, 0.0, 0.0), 1e-9)) // left
        assertTrue(r.toRelative(moved(Vector3(0.5, 0.0, 0.0)))!!.position.approxEquals(Vector3(0.5, 0.0, 0.0), 1e-9))   // right
        assertTrue(r.toRelative(moved(Vector3(0.0, 0.3, 0.0)))!!.position.approxEquals(Vector3(0.0, 0.3, 0.0), 1e-9))   // up
        assertTrue(r.toRelative(moved(Vector3(0.0, -0.3, 0.0)))!!.position.approxEquals(Vector3(0.0, -0.3, 0.0), 1e-9)) // down
    }

    @Test
    fun rotationAfterRecenter() {
        val r = ReferenceFrameManager()
        r.recenter(start, 1L)
        val yawLeft = Pose3D(start.position, start.rotation * Quaternion.fromAxisAngle(Vector3.UNIT_Y, Math.toRadians(20.0)))
        assertEquals(20.0, TransformUtils.toPitchYawRoll(r.toRelative(yawLeft)!!.rotation).yawDeg, 1e-9)
        val tiltUp = Pose3D(start.position, start.rotation * Quaternion.fromAxisAngle(Vector3.UNIT_X, Math.toRadians(15.0)))
        assertEquals(15.0, TransformUtils.toPitchYawRoll(r.toRelative(tiltUp)!!.rotation).pitchDeg, 1e-9)
        val tiltDown = Pose3D(start.position, start.rotation * Quaternion.fromAxisAngle(Vector3.UNIT_X, Math.toRadians(-15.0)))
        assertEquals(-15.0, TransformUtils.toPitchYawRoll(r.toRelative(tiltDown)!!.rotation).pitchDeg, 1e-9)
    }

    @Test
    fun lockedReferenceCannotBeRecenteredOrReset() {
        val r = ReferenceFrameManager()
        assertFalse(r.lock()) // cannot lock without Position 1
        r.recenter(start, 1L)
        assertTrue(r.recenter(start, 2L)) // multiple recenters allowed before recording
        assertTrue(r.lock())
        val other = Pose3D(Vector3(5.0, 0.0, 0.0), Quaternion.IDENTITY)
        assertFalse(r.recenter(other, 3L))
        assertFalse(r.reset())
        assertTrue(r.toRelative(start)!!.position.approxEquals(Vector3.ZERO, 1e-12))
        r.unlock()
        assertTrue(r.recenter(other, 4L))
    }

    @Test
    fun anchorKeepsReferenceAttachedWhenWorldFrameShifts() {
        // ARCore relocalizes: the whole world frame is re-expressed by a rigid transform W.
        val r = ReferenceFrameManager()
        r.recenter(start, 1L, anchorPoseWorld = start)
        r.lock()
        val physicalCam = Pose3D(start.position + start.rotation.rotate(Vector3(0.2, 0.0, -1.0)), start.rotation)
        val relBefore = r.toRelative(physicalCam)!!
        val w = Pose3D(Vector3(0.3, -0.1, 0.25), Quaternion.fromAxisAngle(Vector3.UNIT_Y, 0.15))
        r.onAnchorUpdate(w * start)            // anchor reported in the new world frame
        val relAfter = r.toRelative(w * physicalCam)!! // camera also reported in the new frame
        assertTrue(relAfter.approxEquals(relBefore, 1e-9, 1e-9))
        assertEquals(ReferenceFrameManager.State.LOCKED, r.state)
        // Anchor not tracking -> reference kept, never re-defined
        r.onAnchorUpdate(null)
        assertTrue(r.toRelative(w * physicalCam)!!.approxEquals(relBefore, 1e-9, 1e-9))
    }

    @Test
    fun levelRotationCapturesInitialTilt() {
        val r = ReferenceFrameManager()
        r.recenter(start, 1L)
        val snap = r.snapshot()
        val pyr = TransformUtils.toPitchYawRoll(snap.levelRotation)
        assertEquals(-10.0, pyr.pitchDeg, 1e-6)
        assertEquals(3.0, pyr.rollDeg, 1e-6)
        assertEquals(0.0, pyr.yawDeg, 1e-6)
        // up vector in the reference frame rotated by L gives world up
        assertTrue(snap.levelRotation.rotate(snap.upInReferenceFrame).approxEquals(Vector3.UNIT_Y, 1e-9))
    }
}

class OrientationTrackerTest {
    @Test
    fun integratesConstantRateWithQuaternions() {
        val t = OrientationTracker()
        t.onAccelerometer(0.0, 9.80665, 0.0) // upright phone: device +Y up
        val rate = Math.toRadians(90.0) // rad/s about device Y (= world up here)
        var ts = 0L
        t.onGyroscope(ts, 0.0, rate, 0.0)
        repeat(400) { ts += 2_500_000L; t.onGyroscope(ts, 0.0, rate, 0.0) } // 1 s at 400 Hz
        val angle = Quaternion.yawAngleAboutY(t.orientation())
        assertEquals(PI / 2, angle, 1e-3)
    }

    @Test
    fun estimatesGyroBiasWhenStationary() {
        val t = OrientationTracker()
        t.onAccelerometer(0.0, 9.80665, 0.0)
        var ts = 0L
        repeat(4000) { ts += 2_500_000L; t.onGyroscope(ts, 0.01, -0.005, 0.002) } // 10 s stationary with bias
        assertTrue(t.isStationary)
        assertEquals(0.01, t.biasX, 1e-3)
        assertEquals(-0.005, t.biasY, 1e-3)
    }

    @Test
    fun gravityInitialisationAndTiltCorrection() {
        val t = OrientationTracker()
        // phone lying flat, screen up: device +Z is up
        t.onAccelerometer(0.0, 0.0, 9.80665)
        assertTrue(t.orientation().rotate(Vector3.UNIT_Z).approxEquals(Vector3.UNIT_Y, 1e-9))
        // perturb with a spurious gyro rotation; accelerometer correction pulls it back
        var ts = 0L
        t.onGyroscope(ts, 0.5, 0.0, 0.0)
        repeat(100) { ts += 2_500_000L; t.onGyroscope(ts, 0.5, 0.0, 0.0) } // 0.25 s of fake rotation
        val tilted = t.orientation().rotate(Vector3.UNIT_Z).angleBetweenUp()
        repeat(4000) { ts += 2_500_000L; t.onGyroscope(ts, 0.0, 0.0, 0.0) }
        val after = t.orientation().rotate(Vector3.UNIT_Z).angleBetweenUp()
        assertTrue("tilted=$tilted after=$after", after < tilted * 0.1)
    }

    @Test
    fun largeGapsAreNotIntegrated() {
        val t = OrientationTracker()
        t.onAccelerometer(0.0, 9.80665, 0.0)
        t.onGyroscope(0L, 0.0, 1.0, 0.0)
        assertFalse(t.onGyroscope(500_000_000L, 0.0, 1.0, 0.0)) // 0.5 s gap: sensor interruption
        assertEquals(1, t.skippedIntervals)
        assertFalse(t.onGyroscope(500_000_000L, 0.0, 1.0, 0.0)) // duplicate timestamp
    }

    private fun Vector3.angleBetweenUp() = kotlin.math.acos((this.normalized() dot Vector3.UNIT_Y).coerceIn(-1.0, 1.0))
}

class TimestampAndStreamTest {
    @Test
    fun sameClockStreamsAreNotShifted() {
        val m = SensorTimestampManager("imu")
        var arrival = 1_000_000_000_000L
        repeat(100) {
            val ts = arrival - 3_000_000L
            assertEquals(ts, m.convert(ts, arrival))
            arrival += 2_500_000L
        }
        assertTrue(m.sameClock)
    }

    @Test
    fun differentClockIsOffset() {
        val m = SensorTimestampManager("cam")
        val base = 50_000_000_000_000L // stream uses another epoch
        var arrival = 1_000_000_000_000L
        var last = 0L
        repeat(100) { i ->
            val ts = base + i * 33_000_000L
            arrival = 1_000_000_000_000L + i * 33_000_000L + 5_000_000L + (i % 3) * 1_000_000L
            last = m.convert(ts, arrival)
        }
        assertFalse(m.sameClock)
        val expected = 1_000_000_000_000L + 99 * 33_000_000L + 5_000_000L
        assertTrue("converted $last expected ~$expected", kotlin.math.abs(last - expected) < 3_000_000L)
    }

    @Test
    fun streamMonitorDetectsGapsDuplicatesAndOrder() {
        val s = StreamMonitor("gyro")
        var t = 0L
        repeat(100) { s.onSample(t); t += 5_000_000L }
        assertEquals(200.0, s.rateHz, 1.0)
        assertEquals(StreamMonitor.Result.DUPLICATE, s.onSample(t - 5_000_000L))
        assertEquals(StreamMonitor.Result.NON_MONOTONIC, s.onSample(t - 20_000_000L))
        assertEquals(StreamMonitor.Result.GAP, s.onSample(t + 100_000_000L))
        assertEquals(1, s.gaps); assertEquals(1, s.duplicates); assertEquals(1, s.nonMonotonic)
    }
}

class TrackingStateManagerTest {
    @Test
    fun stateMachine() {
        val m = TrackingStateManager()
        m.arSupported = true; m.arRunning = true
        assertEquals(TrackingStatus.INITIALIZING, m.evaluate(0))
        m.onArObservation(0, ArTrackingState.PAUSED, ArFailureReason.INSUFFICIENT_FEATURES)
        assertEquals(TrackingStatus.INITIALIZING, m.evaluate(10))
        m.onArObservation(100_000_000, ArTrackingState.TRACKING, ArFailureReason.NONE)
        assertEquals(TrackingStatus.TRACKING, m.evaluate(100_000_000))
        assertEquals(1.0, m.confidence, 0.0)
        // loss
        m.onArObservation(200_000_000, ArTrackingState.PAUSED, ArFailureReason.EXCESSIVE_MOTION)
        assertEquals(TrackingStatus.RELOCALIZING, m.evaluate(300_000_000))
        assertEquals(1, m.lossCount)
        assertEquals(TrackingStatus.LOST, m.evaluate(4_000_000_000))
        // recovery -> LIMITED during ramp, then TRACKING
        assertTrue(m.onArObservation(4_100_000_000, ArTrackingState.TRACKING, ArFailureReason.NONE))
        assertEquals(TrackingStatus.LIMITED, m.evaluate(4_100_000_000))
        m.onArObservation(6_000_000_000, ArTrackingState.TRACKING, ArFailureReason.NONE)
        assertEquals(TrackingStatus.TRACKING, m.evaluate(6_000_000_000))
        // frames stop arriving
        assertEquals(TrackingStatus.LIMITED, m.evaluate(6_500_000_000))
        assertEquals(TrackingStatus.LOST, m.evaluate(8_000_000_000))
        m.onArObservation(8_100_000_000, ArTrackingState.STOPPED, ArFailureReason.BAD_STATE)
        assertEquals(TrackingStatus.LOST, m.evaluate(8_100_000_000))
    }

    @Test
    fun unsupportedAndOrientationOnly() {
        val m = TrackingStateManager()
        m.arSupported = false; m.gyroAvailable = true
        assertEquals(TrackingStatus.LIMITED, m.evaluate(0))
        assertEquals(TrackingMode.ORIENTATION_ONLY, m.mode)
        m.gyroAvailable = false
        assertEquals(TrackingStatus.UNSUPPORTED, m.evaluate(0))
    }
}

/** Simulated ARCore + IMU input driving the full pipeline. */
class TrackingPipelineTest {

    private class Sim(val pipeline: TrackingPipeline) {
        val samples = ArrayList<TrackedSample>()
        val events = ArrayList<TrackingEvent>()
        var t = 1_000_000_000L
        var frameSeq = 0L
        init {
            pipeline.sampleListener = { samples.add(it) }
            pipeline.eventListener = { events.add(it) }
            pipeline.state.arSupported = true
            pipeline.state.arRunning = true
            pipeline.state.gyroAvailable = true
            pipeline.setDisplayRotationDegrees(0)
            pipeline.onAccelerometer(0.0, 9.80665, 0.0)
        }

        /** Advances 1/400 s; truth pose function of time (camera world pose). */
        fun run(seconds: Double, truth: (Double) -> Pose3D, arState: (Double) -> ArTrackingState = { ArTrackingState.TRACKING }, yawRate: (Double) -> Double = { 0.0 }) {
            val steps = (seconds * 400).toInt()
            repeat(steps) {
                t += 2_500_000L
                val ts = t * 1e-9
                pipeline.onGyroscope(t, 0.0, yawRate(ts), 0.0)
                if (it % 13 == 0) { // ~30 Hz camera frames
                    val st = arState(ts)
                    pipeline.onArObservation(ArObservation(t, truth(ts), st, if (st == ArTrackingState.TRACKING) ArFailureReason.NONE else ArFailureReason.INSUFFICIENT_FEATURES, null, frameSeq++))
                }
            }
        }
    }

    @Test
    fun outputRateAndPosition1() {
        val p = TrackingPipeline(targetRateHz = 60)
        val sim = Sim(p)
        val start = Pose3D(Vector3(1.0, 1.4, 0.5), Quaternion.fromAxisAngle(Vector3.UNIT_Y, 0.4))
        sim.run(1.0, { start })
        assertNotNull(p.recenter(sim.t, null))
        assertTrue(p.reference.lock())
        sim.samples.clear()
        // walk 1 m forward over 2 s along the camera's forward axis
        val t0 = sim.t * 1e-9
        sim.run(2.0, { ts -> Pose3D(start.position + start.rotation.rotate(Vector3(0.0, 0.0, -0.5 * (ts - t0)).times(1.0)), start.rotation) })
        val n = sim.samples.size
        assertTrue("got $n samples for 2 s @60 Hz", n in 110..125)
        val last = sim.samples.last().relativePose!!
        assertEquals(-1.0, last.position.z, 0.05)
        assertEquals(0.0, last.position.x, 1e-6)
        assertTrue(sim.samples.all { it.status == TrackingStatus.TRACKING })
        assertTrue(sim.samples.count { it.flags and SampleFlags.IMU_PROPAGATED != 0 } > n / 2)
        // timestamps strictly increasing
        for (i in 1 until n) assertTrue(sim.samples[i].timestampNs > sim.samples[i - 1].timestampNs)
    }

    @Test
    fun gyroPropagatesRotationBetweenFrames() {
        val p = TrackingPipeline(targetRateHz = 120)
        val sim = Sim(p)
        val rate = 1.0 // rad/s yaw
        var t0 = 0.0
        sim.run(0.5, { Pose3D(Vector3.ZERO, Quaternion.IDENTITY) })
        t0 = sim.t * 1e-9
        p.recenter(sim.t, null)
        sim.samples.clear()
        sim.run(1.0, { ts -> Pose3D(Vector3.ZERO, Quaternion.fromAxisAngle(Vector3.UNIT_Y, rate * (ts - t0))) }, yawRate = { rate })
        // every output (including those between camera frames) must match truth closely
        var maxErr = 0.0
        for (s in sim.samples) {
            val truth = Quaternion.fromAxisAngle(Vector3.UNIT_Y, rate * (s.timestampNs * 1e-9 - t0))
            maxErr = maxOf(maxErr, Math.toDegrees(s.relativePose!!.rotation.angleTo(truth)))
        }
        assertTrue("max err $maxErr deg", maxErr < 0.5)
        assertTrue(sim.samples.size in 110..125)
    }

    @Test
    fun trackingLossHoldsPositionAndMarksUncertain() {
        val p = TrackingPipeline(targetRateHz = 60)
        val sim = Sim(p)
        sim.run(0.5, { Pose3D(Vector3.ZERO, Quaternion.IDENTITY) })
        p.recenter(sim.t, null)
        p.reference.lock()
        val t0 = sim.t * 1e-9
        val walk = { ts: Double -> Pose3D(Vector3(0.0, 0.0, -0.5 * (ts - t0)), Quaternion.IDENTITY) }
        sim.run(1.0, walk)
        val beforeLoss = sim.samples.last().relativePose!!.position
        sim.samples.clear()
        // 1.5 s of lost tracking while the phone keeps moving; ARCore still reports stale poses
        sim.run(1.5, walk, arState = { ArTrackingState.PAUSED })
        assertTrue(sim.samples.isNotEmpty())
        for (s in sim.samples.drop(3)) {
            assertTrue(s.flags and SampleFlags.UNCERTAIN != 0)
            assertTrue(s.flags and SampleFlags.POSITION_HELD != 0)
            // never invents motion: position held near the last tracked value
            assertTrue(s.relativePose!!.position.distanceTo(beforeLoss) < 0.05)
        }
        assertTrue(sim.events.any { it is TrackingEvent.StatusChanged && it.to == TrackingStatus.RELOCALIZING })
        // recovery: truth has moved 0.75 m -> discontinuity reported
        sim.samples.clear()
        sim.run(0.5, walk)
        assertTrue(sim.events.any { it is TrackingEvent.Recovered })
        assertTrue(sim.events.any { it is TrackingEvent.Discontinuity })
        assertTrue(sim.samples.any { it.flags and SampleFlags.DISCONTINUITY != 0 })
        // Position 1 unchanged
        assertEquals(ReferenceFrameManager.State.LOCKED, p.reference.state)
    }

    @Test
    fun orientationOnlyFallbackNeverReportsPosition() {
        val p = TrackingPipeline(targetRateHz = 60)
        val samples = ArrayList<TrackedSample>()
        p.sampleListener = { samples.add(it) }
        p.state.arSupported = false
        p.onAccelerometer(0.0, 9.80665, 0.0)
        var t = 0L
        repeat(800) { t += 2_500_000L; p.onGyroscope(t, 0.0, 0.5, 0.0) }
        assertTrue(samples.size > 100)
        assertTrue(samples.all { it.flags and SampleFlags.ORIENTATION_ONLY != 0 && it.worldPose.position == Vector3.ZERO })
        assertEquals(TrackingMode.ORIENTATION_ONLY, samples.last().mode)
    }

    @Test
    fun displayRotationMapsDeviceToCameraFrame() {
        val p = TrackingPipeline()
        p.setDisplayRotationDegrees(90)
        // In landscape (ROTATION_90) the screen's right is device -Y and screen up is device +X
        val q = p.fusion.deviceToCamera
        assertTrue(q.rotate(Vector3.UNIT_X).approxEquals(Vector3(0.0, -1.0, 0.0), 1e-12))
        assertTrue(q.rotate(Vector3.UNIT_Y).approxEquals(Vector3(1.0, 0.0, 0.0), 1e-12))
    }
}
