package com.cameratrack.core.tracking

import com.cameratrack.core.math.Pose3D

/** User-facing tracking quality states. */
enum class TrackingStatus(val code: Int, val label: String) {
    INITIALIZING(0, "INITIALIZING"),
    TRACKING(1, "TRACKING"),
    LIMITED(2, "LIMITED"),
    RELOCALIZING(3, "RELOCALIZING"),
    LOST(4, "LOST"),
    UNSUPPORTED(5, "UNSUPPORTED");

    companion object {
        fun fromCode(c: Int) = entries.firstOrNull { it.code == c } ?: LOST
    }
}

/** Mirrors com.google.ar.core.TrackingState, kept framework-free so logic is unit-testable. */
enum class ArTrackingState { TRACKING, PAUSED, STOPPED }

/** Mirrors com.google.ar.core.TrackingFailureReason. */
enum class ArFailureReason { NONE, BAD_STATE, INSUFFICIENT_LIGHT, EXCESSIVE_MOTION, INSUFFICIENT_FEATURES, CAMERA_UNAVAILABLE }

/** Which positional source produced the current estimate. */
enum class TrackingMode(val label: String) {
    /** ARCore visual-inertial odometry: full 6DOF. */
    VIO_6DOF("6DOF (ARCore VIO)"),
    /** No visual tracking available: orientation from the IMU only, position is NOT tracked. */
    ORIENTATION_ONLY("3DOF orientation only"),
    NONE("No tracking")
}

/**
 * An ARCore camera observation after conversion to framework-free types.
 * [timestampNs] is already converted to the common (elapsedRealtimeNanos) clock.
 */
data class ArObservation(
    val timestampNs: Long,
    val cameraPoseWorld: Pose3D,
    val state: ArTrackingState,
    val failureReason: ArFailureReason,
    /** Current pose of the Position-1 anchor, if one exists and it is tracking. */
    val anchorPoseWorld: Pose3D?,
    val frameSequence: Long
)

/** Bit flags stored with every recorded sample. */
object SampleFlags {
    /** Pose taken directly from an ARCore camera frame. */
    const val AR_POSE = 1
    /** Orientation propagated from gyroscope between camera frames; position extrapolated ≤ horizon. */
    const val IMU_PROPAGATED = 1 shl 1
    /** No positional tracking at all (3DOF fallback). Position is held at the last valid value. */
    const val ORIENTATION_ONLY = 1 shl 2
    /** Position is held constant because tracking is not providing it (never invented). */
    const val POSITION_HELD = 1 shl 3
    /** Sample lies in an uncertain interval (tracking lost / relocalizing / limited). */
    const val UNCERTAIN = 1 shl 4
    /** A discontinuity (pose jump that cannot be explained by motion) occurred at this sample. */
    const val DISCONTINUITY = 1 shl 5
    /** First sample after RESUME (timeline cut). */
    const val RESUME_CUT = 1 shl 6
    /** Sample was restored by session recovery after an interrupted recording. */
    const val RECOVERED = 1 shl 7

    fun describe(flags: Int): String = buildList {
        if (flags and AR_POSE != 0) add("AR")
        if (flags and IMU_PROPAGATED != 0) add("IMU")
        if (flags and ORIENTATION_ONLY != 0) add("3DOF")
        if (flags and POSITION_HELD != 0) add("HELD")
        if (flags and UNCERTAIN != 0) add("UNCERTAIN")
        if (flags and DISCONTINUITY != 0) add("JUMP")
        if (flags and RESUME_CUT != 0) add("CUT")
        if (flags and RECOVERED != 0) add("RECOVERED")
    }.joinToString("|")
}
