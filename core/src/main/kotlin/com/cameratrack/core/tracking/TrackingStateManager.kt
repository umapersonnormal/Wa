package com.cameratrack.core.tracking

/**
 * Derives the user-facing [TrackingStatus] and a 0..1 confidence value from the raw inputs.
 * Pure logic: all times are passed in explicitly so the state machine is unit-testable.
 */
class TrackingStateManager(
    private val relocalizingWindowNs: Long = 3_000_000_000L,
    private val recoveryRampNs: Long = 1_500_000_000L,
    private val staleFrameNs: Long = 400_000_000L,
    private val lostFrameNs: Long = 1_500_000_000L
) {
    var arSupported: Boolean = true
    var arRunning: Boolean = false
    var gyroAvailable: Boolean = true

    var status: TrackingStatus = TrackingStatus.INITIALIZING
        private set
    var mode: TrackingMode = TrackingMode.NONE
        private set
    var confidence: Double = 0.0
        private set
    var lastFailureReason: ArFailureReason = ArFailureReason.NONE
        private set
    var hasEverTracked = false
        private set

    private var lastArState: ArTrackingState? = null
    private var lastArFrameNs = Long.MIN_VALUE
    private var lostSinceNs = Long.MIN_VALUE
    private var recoveredAtNs = Long.MIN_VALUE

    /** Number of TRACKING → not tracking transitions (diagnostics / session summary). */
    var lossCount = 0
        private set

    /** Returns true if this observation is a recovery (first TRACKING after a loss). */
    fun onArObservation(nowNs: Long, state: ArTrackingState, reason: ArFailureReason): Boolean {
        var recovered = false
        lastArFrameNs = nowNs
        lastFailureReason = reason
        val prev = lastArState
        if (state == ArTrackingState.TRACKING) {
            if (hasEverTracked && prev != null && prev != ArTrackingState.TRACKING) {
                recovered = true
                recoveredAtNs = nowNs
            }
            hasEverTracked = true
            lostSinceNs = Long.MIN_VALUE
        } else if (prev == ArTrackingState.TRACKING || (prev == null && hasEverTracked)) {
            lostSinceNs = nowNs
            lossCount++
        } else if (lostSinceNs == Long.MIN_VALUE && hasEverTracked) {
            lostSinceNs = nowNs
        }
        lastArState = state
        return recovered
    }

    /** Re-evaluates status at time [nowNs]. */
    fun evaluate(nowNs: Long): TrackingStatus {
        val newStatus: TrackingStatus
        var conf: Double
        if (!arSupported || !arRunning) {
            if (gyroAvailable) {
                mode = TrackingMode.ORIENTATION_ONLY
                // AR supported but not (yet) running: still initializing until it has ever tracked.
                newStatus = if (arSupported && !hasEverTracked) TrackingStatus.INITIALIZING else TrackingStatus.LIMITED
                conf = 0.3
            } else {
                mode = TrackingMode.NONE
                newStatus = TrackingStatus.UNSUPPORTED
                conf = 0.0
            }
        } else {
            mode = TrackingMode.VIO_6DOF
            val st = lastArState
            val frameAge = if (lastArFrameNs == Long.MIN_VALUE) Long.MAX_VALUE else nowNs - lastArFrameNs
            when {
                st == null || (!hasEverTracked && st != ArTrackingState.STOPPED) -> {
                    newStatus = TrackingStatus.INITIALIZING; conf = 0.0
                }
                st == ArTrackingState.STOPPED -> {
                    newStatus = TrackingStatus.LOST; conf = 0.0
                }
                st == ArTrackingState.TRACKING && frameAge > lostFrameNs -> {
                    newStatus = TrackingStatus.LOST; conf = 0.0
                }
                st == ArTrackingState.TRACKING && frameAge > staleFrameNs -> {
                    newStatus = TrackingStatus.LIMITED; conf = 0.3
                }
                st == ArTrackingState.TRACKING -> {
                    val sinceRecovery = if (recoveredAtNs == Long.MIN_VALUE) Long.MAX_VALUE else nowNs - recoveredAtNs
                    if (sinceRecovery < recoveryRampNs) {
                        newStatus = TrackingStatus.LIMITED
                        conf = 0.5 + 0.4 * sinceRecovery.toDouble() / recoveryRampNs
                    } else {
                        newStatus = TrackingStatus.TRACKING; conf = 1.0
                    }
                }
                else -> { // PAUSED after having tracked
                    val since = if (lostSinceNs == Long.MIN_VALUE) 0L else nowNs - lostSinceNs
                    if (since < relocalizingWindowNs) {
                        newStatus = TrackingStatus.RELOCALIZING; conf = 0.1
                    } else {
                        newStatus = TrackingStatus.LOST; conf = 0.0
                    }
                }
            }
        }
        status = newStatus
        confidence = conf
        return newStatus
    }

    fun reset() {
        lastArState = null; lastArFrameNs = Long.MIN_VALUE; lostSinceNs = Long.MIN_VALUE
        recoveredAtNs = Long.MIN_VALUE; hasEverTracked = false; status = TrackingStatus.INITIALIZING
        confidence = 0.0; lossCount = 0
    }
}
