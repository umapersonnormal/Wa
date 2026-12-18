package com.cameratrack.studio.ui.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.cameratrack.core.tracking.TrackingEvent
import com.cameratrack.studio.CameraTrackApplication
import com.cameratrack.studio.core.recording.RecorderState
import com.cameratrack.studio.storage.ProjectEntity
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

sealed class Screen {
    data object Capture : Screen()
    data object Calibration : Screen()
    data object Projects : Screen()
    data class Session(val id: String) : Screen()
    data object Settings : Screen()
    data object Diagnostics : Screen()
}

/** Global UI state: navigation, capture workflow (POSITION 1, REC/PAUSE/STOP) and messages. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class CaptureViewModel(app: Application) : AndroidViewModel(app) {
    val c = (app as CameraTrackApplication).container
    val live = c.tracking.live
    val recorder = c.recorder.status
    val settings = c.settings.state

    private val _screen = MutableStateFlow<Screen>(Screen.Capture)
    val screen: StateFlow<Screen> = _screen
    private val backStack = ArrayDeque<Screen>()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message

    private val _p1Flash = MutableStateFlow(0L)
    /** Time of the last successful RECENTER (drives the "POSITION 1 ESTABLISHED" banner). */
    val p1Flash: StateFlow<Long> = _p1Flash

    val project: StateFlow<ProjectEntity?> = settings.map { it.projectId }
        .flatMapLatest { id -> c.projects.observe().map { list -> list.firstOrNull { it.id == id } ?: list.firstOrNull() } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    init {
        viewModelScope.launch {
            c.tracking.events.collect { e ->
                when (e) {
                    is TrackingEvent.Discontinuity -> _message.value = "Tracking discontinuity: ${e.reason}. The interval is marked."
                    is TrackingEvent.Recovered -> if (c.recorder.isActive) _message.value = "Tracking recovered"
                    else -> {}
                }
            }
        }
        viewModelScope.launch {
            while (isActive) {
                c.tracking.tick()
                delay(100)
            }
        }
        viewModelScope.launch {
            c.settings.state.collect { s ->
                c.tracking.configure(s.targetRateHz, s.imuPropagation, s.useMagnetometer)
                c.tracking.levelViewport = s.levelViewport
                c.liveScene.showTrajectory = s.showTrajectory
            }
        }
        viewModelScope.launch {
            c.recorder.status.collect { st -> st.message?.let { _message.value = it; c.recorder.clearMessage() } }
        }
    }

    fun navigate(s: Screen) {
        backStack.addLast(_screen.value)
        _screen.value = s
    }

    fun back(): Boolean {
        val prev = backStack.removeLastOrNull() ?: return false
        _screen.value = prev
        return true
    }

    fun home() {
        backStack.clear(); _screen.value = Screen.Capture
    }

    fun showMessage(m: String) { _message.value = m }
    fun consumeMessage() { _message.value = null }

    fun recenter() {
        c.initialPose.recenter { ok, msg ->
            _message.value = msg
            if (ok) _p1Flash.value = System.currentTimeMillis()
        }
    }

    fun resetPosition1() { _message.value = c.initialPose.reset() }

    fun record() {
        val st = recorder.value.state
        if (st != RecorderState.IDLE) return
        viewModelScope.launch {
            val s = settings.value
            val pid = c.projects.ensureDefault(s.projectId)
            val n = c.sessions.forProject(pid).size + 1
            val name = "Take %03d %s".format(n, SimpleDateFormat("yyyy-MM-dd HH-mm-ss", Locale.US).format(Date()))
            val err = c.recorder.start(pid, name, s.targetRateHz, s.imuPropagation)
            if (err != null) _message.value = err else c.projects.touch(pid)
        }
    }

    fun pauseOrResume() {
        when (recorder.value.state) {
            RecorderState.RECORDING -> c.recorder.pause()
            RecorderState.PAUSED -> c.recorder.resume()
            else -> {}
        }
    }

    /** STOP → saves the session; the returned id is offered for rename/open. */
    val lastStopped = MutableStateFlow<String?>(null)

    fun stop() {
        viewModelScope.launch {
            val id = c.recorder.stop()
            lastStopped.value = id
        }
    }

    fun renameSession(id: String, name: String) {
        viewModelScope.launch { c.sessions.rename(id, name) }
    }

    fun renameAndOpen(id: String, name: String) {
        viewModelScope.launch {
            if (name.isNotBlank()) c.sessions.rename(id, name)
            navigate(Screen.Session(id))
        }
    }

    fun deleteSession(id: String) {
        viewModelScope.launch { c.sessions.delete(id) }
    }

    fun playLast() {
        viewModelScope.launch {
            val s = c.sessions.latest()
            if (s == null) _message.value = "No recordings yet" else navigate(Screen.Session(s.id))
        }
    }

    fun onBackground() {
        if (c.recorder.status.value.state == RecorderState.RECORDING) c.recorder.pause(interruptedByLifecycle = true)
        c.recorder.checkpointNow()
    }
}
