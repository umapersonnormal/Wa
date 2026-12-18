package com.cameratrack.core.tracking

import com.cameratrack.core.math.Pose3D
import com.cameratrack.core.math.Quaternion
import com.cameratrack.core.math.TransformUtils
import com.cameratrack.core.math.Vector3

/**
 * Owns POSITION 1 – the initial reference pose of a recording session.
 *
 * T_relative = inverse(T_reference) * T_current
 *
 * T_reference is the camera pose captured when the user pressed RECENTER. While an ARCore
 * anchor created at that pose is tracking, T_reference follows the anchor, so when ARCore
 * re-estimates (relocalizes / refines) its world frame, the recording coordinate system stays
 * attached to the same physical place instead of jumping with the ARCore world origin.
 *
 * Once [lock] has been called (REC pressed) the reference can never be redefined until
 * [unlock] (session finished). Calls to [recenter] while locked are rejected.
 */
class ReferenceFrameManager {

    enum class State { NOT_SET, READY, LOCKED }

    data class Snapshot(
        val state: State,
        /** Camera pose in the tracking (ARCore world) frame at the moment of RECENTER. */
        val initialPoseWorld: Pose3D?,
        /** Leveling rotation L (pitch/roll of the camera at Position 1, heading removed). */
        val levelRotation: Quaternion,
        /** Gravity "up" direction expressed in the Position-1 frame. */
        val upInReferenceFrame: Vector3,
        val establishedAtNs: Long,
        val recenterCount: Int
    )

    @Volatile
    var state: State = State.NOT_SET
        private set

    private var initialPoseWorld: Pose3D? = null
    /** Offset from anchor pose to reference pose (identity when the anchor is created exactly at the camera pose). */
    private var anchorToReference: Pose3D = Pose3D.IDENTITY
    private var currentReferenceWorld: Pose3D? = null
    private var hasAnchor = false
    private var establishedAtNs = 0L
    private var recenterCount = 0

    /** Total magnitude of reference corrections applied by anchor updates (metres), for diagnostics. */
    var accumulatedAnchorCorrectionM: Double = 0.0
        private set

    @Synchronized
    fun recenter(cameraPoseWorld: Pose3D, timestampNs: Long, anchorPoseWorld: Pose3D? = null): Boolean {
        if (state == State.LOCKED) return false
        require(cameraPoseWorld.isFinite()) { "Non-finite pose" }
        initialPoseWorld = cameraPoseWorld
        currentReferenceWorld = cameraPoseWorld
        hasAnchor = anchorPoseWorld != null
        anchorToReference = if (anchorPoseWorld != null) anchorPoseWorld.inverse() * cameraPoseWorld else Pose3D.IDENTITY
        establishedAtNs = timestampNs
        recenterCount++
        accumulatedAnchorCorrectionM = 0.0
        state = State.READY
        return true
    }

    @Synchronized
    fun reset(): Boolean {
        if (state == State.LOCKED) return false
        initialPoseWorld = null
        currentReferenceWorld = null
        hasAnchor = false
        state = State.NOT_SET
        return true
    }

    @Synchronized
    fun lock(): Boolean {
        if (state != State.READY) return false
        state = State.LOCKED
        return true
    }

    @Synchronized
    fun unlock() {
        if (state == State.LOCKED) state = State.READY
    }

    /**
     * Updates the reference with the latest tracked anchor pose. Does nothing when the anchor is
     * not tracking: the last known reference is kept (never re-defined).
     */
    @Synchronized
    fun onAnchorUpdate(anchorPoseWorld: Pose3D?) {
        if (!hasAnchor || anchorPoseWorld == null || currentReferenceWorld == null) return
        val newRef = anchorPoseWorld * anchorToReference
        accumulatedAnchorCorrectionM += newRef.position.distanceTo(currentReferenceWorld!!.position)
        currentReferenceWorld = newRef
    }

    /** Converts a world camera pose into the Position-1 frame. Returns null if no reference set. */
    @Synchronized
    fun toRelative(cameraPoseWorld: Pose3D): Pose3D? {
        val ref = currentReferenceWorld ?: return null
        return TransformUtils.relativePose(ref, cameraPoseWorld)
    }

    @Synchronized
    fun referenceWorld(): Pose3D? = currentReferenceWorld

    @Synchronized
    fun snapshot(): Snapshot {
        val init = initialPoseWorld
        val level = init?.let { TransformUtils.levelingRotation(it.rotation) } ?: Quaternion.IDENTITY
        val up = init?.rotation?.conjugate()?.rotate(Vector3.UNIT_Y) ?: Vector3.UNIT_Y
        return Snapshot(state, init, level, up, establishedAtNs, recenterCount)
    }
}
