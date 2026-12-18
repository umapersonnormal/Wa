package com.cameratrack.studio.calibration

import com.cameratrack.core.math.Pose3D
import com.cameratrack.core.tracking.ReferenceFrameManager
import com.cameratrack.core.tracking.TrackingMode
import com.cameratrack.core.tracking.TrackingStatus
import com.cameratrack.studio.core.tracking.TrackingEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Guided calibration sequence. Every step has an objective, automatically evaluated condition
 * (except the two that need the operator's judgement).
 */
class CalibrationWizard(private val engine: TrackingEngine) {

    enum class Step(val title: String, val instruction: String) {
        HOLD_STILL("1. Keep the phone stable", "Hold the phone still for a moment so the gyroscope bias can be estimated and gravity measured."),
        OBSERVE("2. Let the camera see the environment", "Point the camera at a well-lit area with visible texture (furniture, posters, edges). Plain walls, darkness, glass and mirrors prevent visual tracking."),
        WAIT_TRACKING("3. Wait for ARCore tracking", "Move the phone slightly side to side until the status shows TRACKING."),
        GENTLE_MOVE("4. Perform a gentle movement", "Slowly move the phone about 30 cm and turn it a little."),
        CHECK_FOLLOW("5. Check that the virtual camera follows", "Watch the viewport: the virtual camera must move and rotate the same way as the phone."),
        RETURN_START("6. Return to the desired starting pose", "Hold the phone exactly where the shot should begin."),
        RECENTER("7. Press RECENTER", "This captures POSITION 1: the origin of the recording."),
        DONE("8. Position 1 established", "Calibration complete. Press REC on the capture screen to start recording.")
    }

    data class State(
        val step: Step = Step.HOLD_STILL,
        val progress: Float = 0f,
        val satisfied: Boolean = false,
        val detail: String = "",
        val gravityDevice: String = "",
        val gyroBias: String = ""
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state
    private var stepStartMs = 0L
    private var movementStart: Pose3D? = null
    private var maxMove = 0.0
    private var maxTurn = 0.0

    fun restart() {
        stepStartMs = System.currentTimeMillis()
        movementStart = null; maxMove = 0.0; maxTurn = 0.0
        _state.value = State()
    }

    fun next() {
        val s = _state.value.step
        if (s == Step.DONE) return
        val n = Step.entries[s.ordinal + 1]
        stepStartMs = System.currentTimeMillis()
        if (n == Step.GENTLE_MOVE) { movementStart = null; maxMove = 0.0; maxTurn = 0.0 }
        _state.value = _state.value.copy(step = n, progress = 0f, satisfied = false, detail = "")
    }

    /** Evaluate the current step; call ~10 Hz. */
    fun update() {
        val p = engine.pipeline
        val st = _state.value
        val now = System.currentTimeMillis()
        val orient = p.orientation
        val g = orient.orientation().conjugate().rotate(com.cameratrack.core.math.Vector3.UNIT_Y)
        val gravityStr = "up(device) = (%.2f, %.2f, %.2f)".format(g.x, g.y, g.z)
        val biasStr = "gyro bias = (%.4f, %.4f, %.4f) rad/s".format(orient.biasX, orient.biasY, orient.biasZ)
        val status = p.state.status
        val sixDof = p.state.mode == TrackingMode.VIO_6DOF
        var satisfied = false
        var progress = 0f
        var detail = ""
        when (st.step) {
            Step.HOLD_STILL -> {
                if (!engine.sensors.hasGyroscope) { satisfied = true; detail = "No gyroscope: skipped" }
                else {
                    progress = if (orient.isStationary) 1f else ((now - stepStartMs) / 3000f).coerceAtMost(0.9f)
                    satisfied = orient.isStationary
                    detail = if (satisfied) "Stable – bias estimated" else "Hold still…"
                }
            }
            Step.OBSERVE -> {
                satisfied = now - stepStartMs > 2000 || !sixDof
                progress = ((now - stepStartMs) / 2000f).coerceAtMost(1f)
                detail = if (!sixDof) "ARCore not available: only orientation (3DOF) can be tracked" else "Camera observing (${engine.arcore.cameraConfigDescription})"
            }
            Step.WAIT_TRACKING -> {
                satisfied = !sixDof || status == TrackingStatus.TRACKING
                progress = if (satisfied) 1f else 0.5f
                detail = if (!sixDof) "3DOF mode" else "Status: ${status.label}" + engine.arcore.lastFailureReason?.let { if (it.name != "NONE") " ($it)" else "" }.orEmpty()
            }
            Step.GENTLE_MOVE -> {
                val pose = p.currentWorldPose(android.os.SystemClock.elapsedRealtimeNanos())
                if (pose != null) {
                    val start = movementStart ?: pose.also { movementStart = it }
                    maxMove = maxOf(maxMove, pose.position.distanceTo(start.position))
                    maxTurn = maxOf(maxTurn, Math.toDegrees(pose.rotation.angleTo(start.rotation)))
                }
                val moveOk = !sixDof || maxMove > 0.2
                satisfied = moveOk && maxTurn > 10
                progress = (((if (sixDof) (maxMove / 0.2).coerceAtMost(1.0) else 1.0) + (maxTurn / 10).coerceAtMost(1.0)) / 2).toFloat()
                detail = "moved %.2f m, turned %.0f°".format(maxMove, maxTurn)
            }
            Step.CHECK_FOLLOW -> {
                satisfied = false // operator confirms with the button
                detail = "IMU/visual rotation agreement: %.2f°/frame".format(p.fusion.imuArDisagreementDeg)
            }
            Step.RETURN_START -> { satisfied = false; detail = "Press NEXT when in position" }
            Step.RECENTER -> {
                satisfied = p.reference.state != ReferenceFrameManager.State.NOT_SET
                detail = if (satisfied) "POSITION 1 ESTABLISHED" else "Waiting for RECENTER"
                if (satisfied) { next(); return }
            }
            Step.DONE -> { satisfied = true; progress = 1f }
        }
        _state.value = st.copy(progress = progress, satisfied = satisfied, detail = detail, gravityDevice = gravityStr, gyroBias = biasStr)
    }
}

/** Wraps the POSITION 1 workflow and its user-facing messages. */
class InitialPoseManager(private val engine: TrackingEngine) {
    fun recenter(onDone: (Boolean, String) -> Unit) = engine.recenter(onDone)
    fun reset(): String = if (engine.resetPosition1()) "Position 1 cleared" else "Position 1 is locked while recording"
    fun state() = engine.pipeline.reference.state
    fun describe(): String = when (state()) {
        ReferenceFrameManager.State.NOT_SET -> "POSITION 1: NOT SET"
        ReferenceFrameManager.State.READY -> "POSITION 1: READY"
        ReferenceFrameManager.State.LOCKED -> "POSITION 1: LOCKED (recording)"
    }
}
