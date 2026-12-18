package com.cameratrack.studio.core.recording

import android.os.Build
import android.os.SystemClock
import com.cameratrack.core.recording.DeviceInfoDto
import com.cameratrack.core.recording.InitialReferenceDto
import com.cameratrack.core.recording.MotionFileWriter
import com.cameratrack.core.recording.MotionSample
import com.cameratrack.core.recording.PauseIntervalDto
import com.cameratrack.core.recording.PoseDto
import com.cameratrack.core.recording.QuatDto
import com.cameratrack.core.recording.SessionMetadata
import com.cameratrack.core.recording.SessionStats
import com.cameratrack.core.tracking.ReferenceFrameManager
import com.cameratrack.core.tracking.SampleFlags
import com.cameratrack.core.tracking.TrackedSample
import com.cameratrack.core.tracking.TrackingStatus
import com.cameratrack.studio.BuildConfig
import com.cameratrack.studio.core.log.AppLog
import com.cameratrack.studio.core.tracking.TrackingEngine
import com.cameratrack.studio.storage.SessionRepository
import com.cameratrack.studio.storage.SessionStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

enum class RecorderState { IDLE, RECORDING, PAUSED, SAVING }

data class RecorderStatus(
    val state: RecorderState = RecorderState.IDLE,
    val sessionId: String? = null,
    val sessionName: String = "",
    val elapsedNs: Long = 0,
    val sampleCount: Long = 0,
    val measuredRateHz: Double = 0.0,
    val uncertainSamples: Long = 0,
    val interrupted: Boolean = false,
    val lastSavedSessionId: String? = null,
    val message: String? = null
)

/**
 * Motion recording engine.
 *
 *  - REC: locks POSITION 1, creates a session (DB row + directory) and starts accepting samples.
 *  - Samples arrive on tracking threads and are handed to a dedicated writer thread (no disk I/O
 *    on producer threads, none on the main thread). The writer appends to the binary file and
 *    checkpoints (fsync) every second, so a crash loses at most ~1 s.
 *  - PAUSE/RESUME: paused time is excluded from the timeline; the first sample after RESUME is
 *    flagged RESUME_CUT. Timestamps stay the true capture timestamps.
 *  - STOP: flushes, computes statistics, writes session.json and marks the session COMPLETE;
 *    POSITION 1 is unlocked afterwards.
 *  - Interruption (app to background): automatic PAUSE + checkpoint, flagged so the UI can warn.
 */
class MotionRecorder(
    private val tracking: TrackingEngine,
    private val sessions: SessionRepository,
    private val scope: CoroutineScope
) {
    companion object {
        private const val TAG = "Recorder"
        private const val CHECKPOINT_NS = 1_000_000_000L
    }

    private val _status = MutableStateFlow(RecorderStatus())
    val status: StateFlow<RecorderStatus> = _status

    private val writerExec = Executors.newSingleThreadExecutor { r -> Thread(r, "RecorderWriter").apply { priority = Thread.NORM_PRIORITY + 1 } }

    @Volatile private var state = RecorderState.IDLE
    private var writer: MotionFileWriter? = null
    private var meta: SessionMetadata? = null
    private var projectId = 0L
    private var stats = SessionStats()
    private val pauses = ArrayList<PauseIntervalDto>()

    // timing (accessed from producer threads under lock)
    private val lock = Any()
    private var firstTs = Long.MIN_VALUE
    private var pausedTotalNs = 0L
    private var pauseStartTs = Long.MIN_VALUE
    private var lastTs = Long.MIN_VALUE
    private var resumeCutPending = false
    private var lastCheckpointNs = 0L
    private var lastUiNs = 0L
    private var interrupted = false

    init {
        tracking.sampleSink = ::onTrackedSample
    }

    val isActive get() = state == RecorderState.RECORDING || state == RecorderState.PAUSED

    /** Starts a new recording. Returns an error message or null on success. */
    suspend fun start(projectId: Long, name: String, targetRateHz: Int, imuPropagation: Boolean): String? {
        if (state != RecorderState.IDLE) return "Recorder busy"
        val ref = tracking.pipeline.reference
        if (ref.state == ReferenceFrameManager.State.NOT_SET) return "Press RECENTER to establish POSITION 1 first"
        val ts = tracking.pipeline.state.status
        if (ts == TrackingStatus.UNSUPPORTED) return "Tracking is not supported on this device"
        if (!ref.lock()) return "Could not lock Position 1"
        val snap = ref.snapshot()
        val id = UUID.randomUUID().toString()
        val m = SessionMetadata(
            sessionId = id,
            name = name,
            createdEpochMs = System.currentTimeMillis(),
            targetRateHz = targetRateHz,
            imuPropagation = imuPropagation,
            initialReference = snap.initialPoseWorld?.let {
                InitialReferenceDto(PoseDto.of(it), QuatDto.of(snap.levelRotation), listOf(snap.upInReferenceFrame.x, snap.upInReferenceFrame.y, snap.upInReferenceFrame.z), snap.establishedAtNs, tracking.pipeline.state.mode.name)
            },
            intrinsics = tracking.arcore.intrinsics,
            device = DeviceInfoDto(Build.MANUFACTURER, Build.MODEL, Build.VERSION.RELEASE, Build.VERSION.SDK_INT,
                tracking.arcore.arCoreApkVersion, BuildConfig.VERSION_NAME, tracking.sensors.sensors.filter { it.available }.map { "${it.label}: ${it.name}" })
        )
        return try {
            val entity = sessions.create(projectId, m)
            val file = sessions.samplesFile(entity)
            val w = writerExec.submit<MotionFileWriter> { MotionFileWriter(file, m.createdEpochMs) }.get(5, TimeUnit.SECONDS)
            synchronized(lock) {
                writer = w
                meta = m
                this.projectId = projectId
                stats = SessionStats()
                pauses.clear()
                firstTs = Long.MIN_VALUE; pausedTotalNs = 0; pauseStartTs = Long.MIN_VALUE; lastTs = Long.MIN_VALUE
                resumeCutPending = false; lastCheckpointNs = 0; interrupted = false
                state = RecorderState.RECORDING
            }
            tracking.scene.clearLiveTrajectory()
            _status.value = RecorderStatus(RecorderState.RECORDING, id, name)
            AppLog.i(TAG, "REC started session=$id name=$name rate=$targetRateHz")
            null
        } catch (t: Throwable) {
            ref.unlock()
            state = RecorderState.IDLE
            AppLog.e(TAG, "could not start recording", t)
            "Could not start recording: ${t.message}"
        }
    }

    private fun onTrackedSample(s: TrackedSample) {
        val rel = s.relativePose ?: return
        val sample: MotionSample
        synchronized(lock) {
            if (state != RecorderState.RECORDING) {
                if (state == RecorderState.PAUSED) lastTs = s.timestampNs
                return
            }
            if (firstTs == Long.MIN_VALUE) firstTs = s.timestampNs
            if (s.timestampNs <= lastTs && lastTs != Long.MIN_VALUE && pauseStartTs == Long.MIN_VALUE) return // never record out of order
            var flags = s.flags
            if (resumeCutPending) {
                flags = flags or SampleFlags.RESUME_CUT
                resumeCutPending = false
            }
            lastTs = s.timestampNs
            val sessionTime = s.timestampNs - firstTs - pausedTotalNs
            sample = MotionSample.create(s.timestampNs, sessionTime, rel, s.linearAcceleration, s.angularVelocity,
                s.status.code, flags, s.confidence, s.frameSequence)
        }
        tracking.scene.appendLiveTrajectory(tracking.displayTransform() * rel, s.flags)
        writerExec.execute { writeSample(sample) }
    }

    /** Runs on the writer thread. */
    private fun writeSample(s: MotionSample) {
        val w = writer ?: return
        try {
            w.append(s)
            stats.add(s)
            val now = SystemClock.elapsedRealtimeNanos()
            if (now - lastCheckpointNs > CHECKPOINT_NS) {
                w.checkpoint()
                lastCheckpointNs = now
            }
            if (now - lastUiNs > 100_000_000L) {
                lastUiNs = now
                _status.value = _status.value.copy(elapsedNs = s.sessionTimeNs, sampleCount = stats.sampleCount,
                    measuredRateHz = stats.measuredRateHz, uncertainSamples = stats.summary().uncertainSamples)
            }
        } catch (t: Throwable) {
            AppLog.e(TAG, "write failed", t)
            _status.value = _status.value.copy(message = "Storage error: ${t.message}")
        }
    }

    fun pause(interruptedByLifecycle: Boolean = false) {
        synchronized(lock) {
            if (state != RecorderState.RECORDING) return
            state = RecorderState.PAUSED
            pauseStartTs = if (lastTs != Long.MIN_VALUE) lastTs else SystemClock.elapsedRealtimeNanos()
            if (interruptedByLifecycle) interrupted = true
        }
        writerExec.execute { runCatching { writer?.checkpoint() } }
        val id = _status.value.sessionId
        if (id != null) scope.launch { sessions.setStatus(id, SessionStatus.PAUSED) }
        _status.value = _status.value.copy(state = RecorderState.PAUSED, interrupted = interruptedByLifecycle,
            message = if (interruptedByLifecycle) "Recording paused: the app left the foreground. Data is saved; RESUME or STOP." else null)
        AppLog.i(TAG, "PAUSE (interrupted=$interruptedByLifecycle)")
    }

    fun resume() {
        synchronized(lock) {
            if (state != RecorderState.PAUSED) return
            val now = SystemClock.elapsedRealtimeNanos()
            val pauseDur = (now - pauseStartTs).coerceAtLeast(0)
            if (firstTs != Long.MIN_VALUE) {
                pauses.add(PauseIntervalDto(pauseStartTs - firstTs - pausedTotalNs, pauseDur))
                pausedTotalNs += pauseDur
            }
            pauseStartTs = Long.MIN_VALUE
            resumeCutPending = firstTs != Long.MIN_VALUE
            lastTs = now
            state = RecorderState.RECORDING
        }
        val id = _status.value.sessionId
        if (id != null) scope.launch { sessions.setStatus(id, SessionStatus.RECORDING) }
        _status.value = _status.value.copy(state = RecorderState.RECORDING, interrupted = false, message = null)
        AppLog.i(TAG, "RESUME")
    }

    /** STOP: finalizes the session. Returns the saved session id. */
    suspend fun stop(): String? {
        val m: SessionMetadata
        synchronized(lock) {
            if (state != RecorderState.RECORDING && state != RecorderState.PAUSED) return null
            state = RecorderState.SAVING
            m = meta ?: return null
        }
        _status.value = _status.value.copy(state = RecorderState.SAVING)
        val (finalMeta, wasInterrupted) = writerExec.submit<Pair<SessionMetadata, Boolean>> {
            try { writer?.close() } catch (t: Throwable) { AppLog.e(TAG, "close failed", t) }
            writer = null
            val st = stats
            m.copy(
                durationNs = st.durationNs, sampleCount = st.sampleCount, measuredRateHz = st.measuredRateHz,
                trackingSummary = st.summary().copy(trackingLosses = tracking.pipeline.state.lossCount.coerceAtLeast(st.summary().trackingLosses)),
                pauses = ArrayList(pauses)
            ) to interrupted
        }.get(10, TimeUnit.SECONDS)
        sessions.saveMetadata(m.sessionId, finalMeta, SessionStatus.COMPLETE)
        tracking.pipeline.reference.unlock()
        synchronized(lock) { state = RecorderState.IDLE; meta = null }
        _status.value = RecorderStatus(lastSavedSessionId = m.sessionId,
            message = "Saved '${finalMeta.name}': ${finalMeta.sampleCount} samples, %.1f s".format(finalMeta.durationNs / 1e9) +
                if (wasInterrupted) " (was interrupted)" else "")
        AppLog.i(TAG, "STOP session=${m.sessionId} samples=${finalMeta.sampleCount} rate=${"%.1f".format(finalMeta.measuredRateHz)}Hz")
        return m.sessionId
    }

    /** Emergency checkpoint (low battery, trim memory). */
    fun checkpointNow() {
        if (!isActive) return
        writerExec.execute { runCatching { writer?.checkpoint() } }
    }

    /** Called when the process is about to die; best-effort synchronous flush. */
    fun flushBlocking() {
        if (!isActive) return
        runCatching { writerExec.submit { writer?.checkpoint() }.get(2, TimeUnit.SECONDS) }
    }

    fun activeSessionId(): String? = if (isActive) _status.value.sessionId else null

    fun clearMessage() {
        _status.value = _status.value.copy(message = null)
    }

    @Suppress("unused")
    private fun blockingStop() = runBlocking { stop() }
}
