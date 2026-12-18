package com.cameratrack.core.recording

import com.cameratrack.core.math.Pose3D
import com.cameratrack.core.math.Quaternion
import com.cameratrack.core.math.Vector3
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class PoseDto(val px: Double, val py: Double, val pz: Double, val qx: Double, val qy: Double, val qz: Double, val qw: Double) {
    fun toPose() = Pose3D(Vector3(px, py, pz), Quaternion(qx, qy, qz, qw))

    companion object {
        fun of(p: Pose3D) = PoseDto(p.position.x, p.position.y, p.position.z, p.rotation.x, p.rotation.y, p.rotation.z, p.rotation.w)
    }
}

@Serializable
data class QuatDto(val x: Double, val y: Double, val z: Double, val w: Double) {
    fun toQuaternion() = Quaternion(x, y, z, w)

    companion object {
        fun of(q: Quaternion) = QuatDto(q.x, q.y, q.z, q.w)
    }
}

/** POSITION 1 as stored with each session. */
@Serializable
data class InitialReferenceDto(
    /** Camera pose in the ARCore/IMU world frame (gravity-aligned, +Y up) at RECENTER. */
    val initialPoseWorld: PoseDto,
    /** Leveling rotation L: the camera's pitch/roll at Position 1 (heading removed). */
    val levelRotation: QuatDto,
    /** Gravity up vector expressed in the Position-1 frame. */
    val upInReferenceFrame: List<Double>,
    val establishedAtNs: Long,
    val trackingMode: String
)

@Serializable
data class CameraIntrinsicsDto(
    val focalLengthPx: List<Double>,
    val principalPointPx: List<Double>,
    val imageWidth: Int,
    val imageHeight: Int
) {
    /** Horizontal field of view in degrees, for the display-oriented (landscape) image. */
    fun horizontalFovDeg(): Double = Math.toDegrees(2.0 * kotlin.math.atan(imageWidth / (2.0 * focalLengthPx[0])))
    fun verticalFovDeg(): Double = Math.toDegrees(2.0 * kotlin.math.atan(imageHeight / (2.0 * focalLengthPx[1])))
}

@Serializable
data class TrackingSummaryDto(
    val secondsTracking: Double = 0.0,
    val secondsLimited: Double = 0.0,
    val secondsRelocalizing: Double = 0.0,
    val secondsLost: Double = 0.0,
    val secondsOrientationOnly: Double = 0.0,
    val discontinuities: Int = 0,
    val trackingLosses: Int = 0,
    val imuPropagatedSamples: Long = 0,
    val arPoseSamples: Long = 0,
    val uncertainSamples: Long = 0,
    val meanConfidence: Double = 0.0
)

@Serializable
data class DeviceInfoDto(
    val manufacturer: String,
    val model: String,
    val androidVersion: String,
    val sdkInt: Int,
    val arCoreVersion: String,
    val appVersion: String,
    val sensors: List<String> = emptyList()
)

@Serializable
data class PauseIntervalDto(val pausedAtSessionNs: Long, val pausedDurationNs: Long)

/** Sidecar metadata (session.json) written next to samples.ctrk. Versioned. */
@Serializable
data class SessionMetadata(
    val formatVersion: Int = CURRENT_FORMAT_VERSION,
    val sessionId: String,
    val name: String,
    val createdEpochMs: Long,
    val targetRateHz: Int,
    val imuPropagation: Boolean,
    val coordinateSystem: String = RECORDING_FRAME_DESCRIPTION,
    val initialReference: InitialReferenceDto? = null,
    val intrinsics: CameraIntrinsicsDto? = null,
    val device: DeviceInfoDto? = null,
    val durationNs: Long = 0,
    val sampleCount: Long = 0,
    val measuredRateHz: Double = 0.0,
    val trackingSummary: TrackingSummaryDto = TrackingSummaryDto(),
    val pauses: List<PauseIntervalDto> = emptyList(),
    val recovered: Boolean = false,
    val notes: String = ""
) {
    companion object {
        const val CURRENT_FORMAT_VERSION = 1
        const val RECORDING_FRAME_DESCRIPTION =
            "Position-1 camera frame: origin at the camera optical centre at RECENTER; +X right, +Y up, -Z forward " +
                "(camera looks along -Z); right-handed; metres; rotation = camera-to-reference quaternion (x,y,z,w)."

        val json = Json {
            prettyPrint = true
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        fun fromJson(text: String): SessionMetadata = json.decodeFromString(serializer(), text)
    }

    fun toJson(): String = json.encodeToString(serializer(), this)
}
