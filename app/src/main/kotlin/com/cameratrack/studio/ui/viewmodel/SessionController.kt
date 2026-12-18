package com.cameratrack.studio.ui.viewmodel

import android.os.SystemClock
import com.cameratrack.core.export.ExportFormat
import com.cameratrack.core.export.ExportSettings
import com.cameratrack.core.math.Pose3D
import com.cameratrack.core.math.Quaternion
import com.cameratrack.core.math.TransformUtils
import com.cameratrack.core.math.Vector3
import com.cameratrack.core.playback.MotionTrack
import com.cameratrack.core.playback.TimelineController
import com.cameratrack.core.processing.FilterSettings
import com.cameratrack.core.processing.MotionProcessor
import com.cameratrack.core.recording.MotionSample
import com.cameratrack.core.recording.SessionMetadata
import com.cameratrack.core.tracking.SampleFlags
import com.cameratrack.studio.AppContainer
import com.cameratrack.studio.core.log.AppLog
import com.cameratrack.studio.export.ExportService
import com.cameratrack.studio.rendering.OrbitCamera
import com.cameratrack.studio.rendering.Palette
import com.cameratrack.studio.rendering.ViewportScene
import com.cameratrack.studio.storage.SessionEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Pre-computed curve data for the timeline (one value per sample, Euler unwrapped for continuity). */
class TimelineCurves(val timeNs: LongArray, val pos: Array<FloatArray>, val rot: Array<FloatArray>, val uncertain: List<LongRange>, val cuts: List<Long>)

data class PlaybackUi(
    val loaded: Boolean = false,
    val error: String? = null,
    val playheadNs: Long = 0,
    val state: TimelineController.State = TimelineController.State.STOPPED,
    val speed: Double = 1.0,
    val loop: Boolean = false,
    val inNs: Long = 0,
    val outNs: Long = 0,
    val sampleIndex: Int = 0,
    val processing: Boolean = false
)

/**
 * Playback / timeline / processing controller for one saved session. Owns its own viewport
 * scene + navigation camera (separate from the live capture viewport).
 */
class SessionController(private val c: AppContainer, val sessionId: String) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val scene = ViewportScene()
    val orbit = OrbitCamera()

    var entity: SessionEntity? = null; private set
    var meta: SessionMetadata? = null; private set
    var samples: List<MotionSample> = emptyList(); private set
    var raw: MotionTrack? = null; private set
    @Volatile var processed: MotionTrack? = null; private set
    var timeline: TimelineController? = null; private set
    private var display = Pose3D.IDENTITY

    private val _ui = MutableStateFlow(PlaybackUi())
    val ui: StateFlow<PlaybackUi> = _ui
    private val _curves = MutableStateFlow<TimelineCurves?>(null)
    val curves: StateFlow<TimelineCurves?> = _curves
    private val _rawCurves = MutableStateFlow<TimelineCurves?>(null)
    val rawCurves: StateFlow<TimelineCurves?> = _rawCurves
    private val _filter = MutableStateFlow(FilterSettings())
    val filter: StateFlow<FilterSettings> = _filter
    private val _compare = MutableStateFlow(false)
    val compare: StateFlow<Boolean> = _compare
    private val _name = MutableStateFlow("")
    val name: StateFlow<String> = _name

    private var loopJob: Job? = null
    private var processJob: Job? = null

    fun load() {
        scope.launch {
            try {
                val e = c.sessions.get(sessionId) ?: throw IllegalStateException("Session not found")
                entity = e
                _name.value = e.name
                val m = c.sessions.loadMetadata(e)
                meta = m
                val s = c.sessions.loadSamples(e)
                if (s.isEmpty()) throw IllegalStateException("This session contains no samples")
                samples = s
                val track = withContext(Dispatchers.Default) { MotionTrack.fromSamples(s) }
                raw = track
                val level = m.initialReference?.levelRotation?.toQuaternion() ?: Quaternion.IDENTITY
                display = if (c.settings.state.value.levelViewport) Pose3D(Vector3.ZERO, level) else Pose3D.IDENTITY
                m.intrinsics?.let { scene.horizontalFovDeg = it.horizontalFovDeg().toFloat(); scene.aspect = it.imageWidth.toFloat() / it.imageHeight }
                timeline = TimelineController(track.startNs, track.endNs)
                _rawCurves.value = withContext(Dispatchers.Default) { curvesOf(track) }
                _filter.value = c.settings.state.value.defaultFilter
                applyFilter(_filter.value)
                fillTrajectory(scene.compareTrajectory, track, grey = true)
                _ui.value = _ui.value.copy(loaded = true, inNs = track.startNs, outNs = track.endNs)
                updatePose()
                startLoop()
            } catch (t: Throwable) {
                AppLog.e("Session", "load failed", t)
                _ui.value = PlaybackUi(error = t.message ?: t.toString())
            }
        }
    }

    private fun curvesOf(t: MotionTrack): TimelineCurves {
        val n = t.size
        val px = FloatArray(n); val py = FloatArray(n); val pz = FloatArray(n)
        val pitch = FloatArray(n); val yaw = FloatArray(n); val roll = FloatArray(n)
        var prev: com.cameratrack.core.math.EulerAngles? = null
        for (i in 0 until n) {
            px[i] = t.pos[i * 3].toFloat(); py[i] = t.pos[i * 3 + 1].toFloat(); pz[i] = t.pos[i * 3 + 2].toFloat()
            var e = TransformUtils.toEuler(t.rotation(i), com.cameratrack.core.math.EulerOrder.ZXY)
            prev?.let { e = TransformUtils.compatibleEuler(e, it) }
            prev = e
            pitch[i] = Math.toDegrees(e.b).toFloat(); yaw[i] = Math.toDegrees(e.c).toFloat(); roll[i] = Math.toDegrees(e.a).toFloat()
        }
        val cuts = (0 until n).filter { t.flags[it] and (SampleFlags.DISCONTINUITY or SampleFlags.RESUME_CUT) != 0 }.map { t.timeNs[it] }
        return TimelineCurves(t.timeNs, arrayOf(px, py, pz), arrayOf(pitch, yaw, roll), t.uncertainIntervals(), cuts)
    }

    private fun fillTrajectory(buf: com.cameratrack.studio.rendering.TrajectoryBuffer, t: MotionTrack, grey: Boolean) {
        buf.clear()
        for (i in 0 until t.size) {
            val p = display.transformPoint(t.position(i))
            val unc = t.flags[i] and (SampleFlags.UNCERTAIN or SampleFlags.POSITION_HELD) != 0
            val col = if (grey) Palette.GREY else if (unc) Palette.AMBER else Palette.CYAN
            buf.add(p.x.toFloat(), p.y.toFloat(), p.z.toFloat(), col[0], col[1], col[2], 1f)
        }
    }

    /** Non-destructive processing: builds a new processed track; raw samples are never modified. */
    fun applyFilter(f: FilterSettings) {
        _filter.value = f
        val r = raw ?: return
        processJob?.cancel()
        processJob = scope.launch {
            _ui.value = _ui.value.copy(processing = true)
            val p = withContext(Dispatchers.Default) { MotionProcessor.process(r, f) }
            processed = p
            _curves.value = withContext(Dispatchers.Default) { curvesOf(p) }
            fillTrajectory(scene.trajectory, p, grey = false)
            _ui.value = _ui.value.copy(processing = false)
            updatePose()
        }
    }

    fun setCompare(on: Boolean) {
        _compare.value = on
        scene.showCompare = on
    }

    private fun startLoop() {
        loopJob?.cancel()
        loopJob = scope.launch {
            var last = SystemClock.elapsedRealtimeNanos()
            while (isActive) {
                val now = SystemClock.elapsedRealtimeNanos()
                val tl = timeline
                if (tl != null && tl.advance(now - last)) updatePose()
                else if (tl != null && _ui.value.state != tl.state) publish()
                last = now
                delay(16)
            }
        }
    }

    private fun updatePose() {
        val tl = timeline ?: return
        val t = processed ?: raw ?: return
        val pose = t.poseAt(tl.playheadNs)
        val idx = t.indexAtOrBefore(tl.playheadNs)
        scene.playbackPose = display * pose
        scene.playbackUncertain = t.flags[idx] and (SampleFlags.UNCERTAIN or SampleFlags.POSITION_HELD) != 0
        publish()
    }

    private fun publish() {
        val tl = timeline ?: return
        val t = raw ?: return
        _ui.value = _ui.value.copy(playheadNs = tl.playheadNs, state = tl.state, speed = tl.speed, loop = tl.loop,
            inNs = tl.inMarkerNs, outNs = tl.outMarkerNs, sampleIndex = t.indexAtOrBefore(tl.playheadNs))
    }

    fun play() { timeline?.play(); publish() }
    fun pause() { timeline?.pause(); publish() }
    fun stop() { timeline?.stop(); updatePose() }
    fun seek(t: Long) { timeline?.seek(t); updatePose() }
    fun stepSample(dir: Int) { raw?.let { timeline?.stepSample(it, dir) }; updatePose() }
    fun stepFrame(dir: Int) { timeline?.stepFrame(c.settings.state.value.defaultExport.fps, dir); updatePose() }
    fun setSpeed(s: Double) { timeline?.speed = s; publish() }
    fun toggleLoop() { timeline?.let { it.loop = !it.loop }; publish() }
    fun markIn() { timeline?.setInMarkerAtPlayhead(); publish() }
    fun markOut() { timeline?.setOutMarkerAtPlayhead(); publish() }
    fun clearMarkers() { timeline?.clearMarkers(); publish() }

    fun rename(n: String) {
        scope.launch {
            c.sessions.rename(sessionId, n)
            _name.value = n
        }
    }

    suspend fun export(settings: ExportSettings, formats: Set<ExportFormat>): ExportService.Result {
        val e = c.sessions.get(sessionId) ?: return ExportService.Result(emptyList(), emptyList(), "Session not found")
        return c.exporter.export(e, settings, formats)
    }

    fun dispose() {
        scope.cancel()
    }
}
