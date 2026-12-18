package com.cameratrack.studio

import android.app.Application
import android.content.ComponentCallbacks2
import com.cameratrack.studio.calibration.CalibrationWizard
import com.cameratrack.studio.calibration.InitialPoseManager
import com.cameratrack.studio.core.log.AppLog
import com.cameratrack.studio.core.recording.MotionRecorder
import com.cameratrack.studio.core.settings.SettingsStore
import com.cameratrack.studio.core.tracking.TrackingEngine
import com.cameratrack.studio.export.ExportService
import com.cameratrack.studio.rendering.OrbitCamera
import com.cameratrack.studio.rendering.ViewportScene
import com.cameratrack.studio.storage.AppDatabase
import com.cameratrack.studio.storage.ProjectRepository
import com.cameratrack.studio.storage.SessionRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

/** Manual dependency container (one instance per process). */
class AppContainer(app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val settings = SettingsStore(app)
    val db = AppDatabase.create(app)
    val projects = ProjectRepository(db)
    val sessions = SessionRepository(app, db)
    val liveScene = ViewportScene()
    val liveOrbit = OrbitCamera()
    val tracking = TrackingEngine(app, liveScene)
    val recorder = MotionRecorder(tracking, sessions, scope)
    val exporter = ExportService(app, sessions)
    val calibration = CalibrationWizard(tracking)
    val initialPose = InitialPoseManager(tracking)
}

class CameraTrackApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        AppLog.init(File(filesDir, "logs"))
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            // Last-chance: persist the recording checkpoint and log before the process dies.
            try {
                AppLog.e("Crash", "Uncaught exception on ${t.name}", e)
                if (::container.isInitialized) container.recorder.flushBlocking()
            } catch (_: Throwable) {
            }
            previous?.uncaughtException(t, e)
        }
        container = AppContainer(this)
        // Recover sessions interrupted by a previous crash / process death.
        container.scope.launch {
            val rec = container.sessions.recoverUnfinished(container.recorder.activeSessionId())
            if (rec.isNotEmpty()) AppLog.i("App", "Recovered ${rec.size} interrupted session(s)")
            val s = container.settings.state.value
            val pid = container.projects.ensureDefault(s.projectId)
            if (pid != s.projectId) container.settings.update { it.copy(projectId = pid) }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW && ::container.isInitialized) container.recorder.checkpointNow()
    }
}
