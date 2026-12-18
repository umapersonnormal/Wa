package com.cameratrack.core.playback

import com.cameratrack.core.TestTrajectories
import com.cameratrack.core.math.Quaternion
import com.cameratrack.core.math.Vector3
import com.cameratrack.core.processing.FilterMode
import com.cameratrack.core.processing.FilterSettings
import com.cameratrack.core.processing.MotionProcessor
import com.cameratrack.core.tracking.SampleFlags
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class PlaybackTest {
    private val track = MotionTrack.fromSamples(TestTrajectories.samples(60.0, 4.0, TestTrajectories.walkAndTurn))

    @Test
    fun poseAtSampleTimesIsExactAndInterpolatesBetween() {
        for (i in 0 until track.size step 17) assertTrue(track.poseAt(track.timeNs[i]).approxEquals(track.pose(i), 1e-12, 1e-12))
        val mid = (track.timeNs[10] + track.timeNs[11]) / 2
        val p = track.poseAt(mid)
        assertTrue(p.position.approxEquals(track.position(10).lerp(track.position(11), 0.5), 1e-6))
        assertTrue(p.rotation.approxEquals(Quaternion.slerp(track.rotation(10), track.rotation(11), 0.5), 1e-6))
        // clamping outside range
        assertTrue(track.poseAt(-1000).approxEquals(track.pose(0)))
        assertTrue(track.poseAt(track.endNs + 1_000_000_000).approxEquals(track.pose(track.size - 1)))
    }

    @Test
    fun cubicInterpolationPassesThroughSamples() {
        for (i in 0 until track.size - 1 step 13) {
            val p = InterpolationEngine.sample(track, track.timeNs[i], InterpolationEngine.Mode.CUBIC)
            assertTrue(p.position.approxEquals(track.position(i), 1e-9))
        }
    }

    @Test
    fun transportPlayPauseStopLoopSpeedMarkers() {
        val tc = TimelineController(track.startNs, track.endNs)
        tc.play()
        assertEquals(TimelineController.State.PLAYING, tc.state)
        tc.advance(1_000_000_000L)
        assertEquals(1_000_000_000L, tc.playheadNs)
        tc.speed = 0.25
        tc.advance(1_000_000_000L)
        assertEquals(1_250_000_000L, tc.playheadNs)
        tc.speed = 4.0
        tc.advance(1_000_000_000L) // would pass the end -> clamps and pauses
        assertEquals(track.endNs, tc.playheadNs)
        assertEquals(TimelineController.State.PAUSED, tc.state)
        tc.stop()
        assertEquals(track.startNs, tc.playheadNs)
        // markers + loop
        tc.setMarkers(1_000_000_000L, 2_000_000_000L)
        tc.loop = true
        tc.speed = 1.0
        tc.play()
        assertEquals(1_000_000_000L, tc.playheadNs)
        tc.advance(1_500_000_000L)
        assertEquals(1_500_000_000L, tc.playheadNs)
        assertEquals(TimelineController.State.PLAYING, tc.state)
        tc.pause()
        assertEquals(TimelineController.State.PAUSED, tc.state)
        tc.seek(10_000_000_000L)
        assertEquals(2_000_000_000L, tc.playheadNs)
    }

    @Test
    fun frameAndSampleStepping() {
        val tc = TimelineController(track.startNs, track.endNs)
        tc.seek(track.timeNs[5])
        tc.stepSample(track, 1)
        assertEquals(track.timeNs[6], tc.playheadNs)
        tc.stepSample(track, -1); tc.stepSample(track, -1)
        assertEquals(track.timeNs[4], tc.playheadNs)
        tc.seek(0); tc.stepFrame(24.0, 1)
        assertEquals((1e9 / 24).toLong(), tc.playheadNs)
    }

    @Test
    fun timelineTimesExcludeDuplicates() {
        val s = TestTrajectories.samples(30.0, 1.0, TestTrajectories.forwardOnly)
        val withDup = s + s.last()
        assertEquals(s.size, MotionTrack.fromSamples(withDup).size)
    }
}

class ProcessingTest {
    private val rnd = Random(7)

    private fun noisyTrack(): Pair<MotionTrack, MotionTrack> {
        val clean = TestTrajectories.samples(60.0, 6.0, TestTrajectories.walkAndTurn)
        val noisy = clean.mapIndexed { i, s ->
            if (i == 0) s else s.copy(px = s.px + rnd.nextFloat() * 0.01f - 0.005f, py = s.py + rnd.nextFloat() * 0.01f - 0.005f, pz = s.pz + rnd.nextFloat() * 0.01f - 0.005f)
        }
        return MotionTrack.fromSamples(clean) to MotionTrack.fromSamples(noisy)
    }

    private fun rmsError(a: MotionTrack, b: MotionTrack): Double {
        var s = 0.0
        for (i in 0 until a.size) s += a.position(i).distanceTo(b.position(i)).let { it * it }
        return kotlin.math.sqrt(s / a.size)
    }

    @Test
    fun rawModeIsIdentityAndInputUntouched() {
        val (_, noisy) = noisyTrack()
        val before = noisy.pos.copyOf()
        val out = MotionProcessor.process(noisy, FilterSettings.preset(FilterMode.RAW))
        assertArrayEquals(noisy.pos, out.pos, 0.0)
        assertArrayEquals(before, noisy.pos, 0.0)
    }

    @Test
    fun smoothingReducesNoiseAndPreservesTimingAndPosition1() {
        val (clean, noisy) = noisyTrack()
        val before = noisy.pos.copyOf()
        for (mode in listOf(FilterMode.SMOOTH, FilterMode.CINEMATIC)) {
            val out = MotionProcessor.process(noisy, FilterSettings.preset(mode))
            assertArrayEquals(noisy.timeNs, out.timeNs)          // timing preserved
            assertArrayEquals(before, noisy.pos, 0.0)              // non-destructive
            assertTrue(out.position(0).approxEquals(Vector3.ZERO, 1e-9)) // Position 1 preserved
            assertTrue(out.rotation(0).approxEquals(Quaternion.IDENTITY, 1e-6))
            val eNoisy = rmsError(clean, noisy)
            val eOut = rmsError(clean, out)
            println("$mode: rms noisy=$eNoisy filtered=$eOut")
            if (mode == FilterMode.SMOOTH) assertTrue(eOut < eNoisy * 0.7)
            // overall trajectory preserved: end point within a few cm
            assertTrue(out.position(out.size - 1).distanceTo(clean.position(clean.size - 1)) < 0.03)
        }
    }

    @Test
    fun smoothingDoesNotCrossDiscontinuities() {
        val s = TestTrajectories.samples(60.0, 2.0, TestTrajectories.forwardOnly).mapIndexed { i, x ->
            if (i >= 60) x.copy(px = x.px + 1f, flags = if (i == 60) SampleFlags.DISCONTINUITY else x.flags) else x
        }
        val t = MotionTrack.fromSamples(s)
        val out = MotionProcessor.process(t, FilterSettings(FilterMode.CINEMATIC, 300.0, 200.0))
        assertEquals(0.0, out.position(59).x, 1e-6)
        assertEquals(1.0, out.position(60).x, 1e-6)
    }

    @Test
    fun loopClosureReturnsToPosition1() {
        val s = TestTrajectories.samples(30.0, 4.0, { t ->
            com.cameratrack.core.math.Pose3D(Vector3(0.0, 0.0, -0.05 * t), Quaternion.fromAxisAngle(Vector3.UNIT_Y, 0.01 * t))
        })
        val out = MotionProcessor.process(MotionTrack.fromSamples(s), FilterSettings(loopClosure = true))
        assertTrue(out.position(out.size - 1).approxEquals(Vector3.ZERO, 1e-6))
        assertTrue(out.rotation(out.size - 1).approxEquals(Quaternion.IDENTITY, 1e-6))
        assertTrue(out.position(0).approxEquals(Vector3.ZERO, 1e-9))
    }
}
