package com.cameratrack.core.recording

import com.cameratrack.core.tracking.SampleFlags
import com.cameratrack.core.tracking.TrackingStatus

/** Incremental session statistics (tracking quality summary), usable live and after the fact. */
class SessionStats {
    private var count = 0L
    private var firstSessionNs = Long.MIN_VALUE
    private var lastSessionNs = Long.MIN_VALUE
    private val secondsByStatus = DoubleArray(TrackingStatus.entries.size)
    private var orientationOnly = 0.0
    private var discontinuities = 0
    private var losses = 0
    private var imu = 0L
    private var ar = 0L
    private var uncertain = 0L
    private var confSum = 0.0
    private var lastStatus = -1

    fun add(s: MotionSample) {
        if (lastSessionNs != Long.MIN_VALUE && s.sessionTimeNs > lastSessionNs && s.flags and SampleFlags.RESUME_CUT == 0) {
            val dt = (s.sessionTimeNs - lastSessionNs) * 1e-9
            val idx = TrackingStatus.fromCode(s.trackingState).ordinal
            secondsByStatus[idx] += dt
            if (s.flags and SampleFlags.ORIENTATION_ONLY != 0) orientationOnly += dt
        }
        if (firstSessionNs == Long.MIN_VALUE) firstSessionNs = s.sessionTimeNs
        lastSessionNs = s.sessionTimeNs
        count++
        if (s.flags and SampleFlags.DISCONTINUITY != 0) discontinuities++
        if (lastStatus == TrackingStatus.TRACKING.code && s.trackingState != TrackingStatus.TRACKING.code &&
            s.trackingState != TrackingStatus.LIMITED.code) losses++
        lastStatus = s.trackingState
        if (s.flags and SampleFlags.IMU_PROPAGATED != 0) imu++
        if (s.flags and SampleFlags.AR_POSE != 0) ar++
        if (s.flags and SampleFlags.UNCERTAIN != 0) uncertain++
        confSum += s.confidence
    }

    val sampleCount get() = count
    val durationNs get() = if (count < 2) 0L else lastSessionNs - firstSessionNs
    val measuredRateHz get() = if (count < 2 || durationNs <= 0) 0.0 else (count - 1) * 1e9 / durationNs

    fun summary() = TrackingSummaryDto(
        secondsTracking = secondsByStatus[TrackingStatus.TRACKING.ordinal],
        secondsLimited = secondsByStatus[TrackingStatus.LIMITED.ordinal],
        secondsRelocalizing = secondsByStatus[TrackingStatus.RELOCALIZING.ordinal],
        secondsLost = secondsByStatus[TrackingStatus.LOST.ordinal] + secondsByStatus[TrackingStatus.INITIALIZING.ordinal],
        secondsOrientationOnly = orientationOnly,
        discontinuities = discontinuities,
        trackingLosses = losses,
        imuPropagatedSamples = imu,
        arPoseSamples = ar,
        uncertainSamples = uncertain,
        meanConfidence = if (count == 0L) 0.0 else confSum / count
    )

    companion object {
        fun of(samples: List<MotionSample>) = SessionStats().apply { samples.forEach { add(it) } }
    }
}
