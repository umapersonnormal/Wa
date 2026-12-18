package com.cameratrack.studio.core.tracking

import android.app.Activity
import android.content.Context
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.SystemClock
import com.cameratrack.core.math.Pose3D
import com.cameratrack.core.math.Quaternion
import com.cameratrack.core.math.Vector3
import com.cameratrack.core.recording.CameraIntrinsicsDto
import com.cameratrack.core.tracking.ArFailureReason
import com.cameratrack.core.tracking.ArObservation
import com.cameratrack.core.tracking.ArTrackingState
import com.cameratrack.core.tracking.SensorTimestampManager
import com.cameratrack.core.tracking.StreamMonitor
import com.cameratrack.core.tracking.TrackingPipeline
import com.cameratrack.studio.core.log.AppLog
import com.google.ar.core.Anchor
import com.google.ar.core.ArCoreApk
import com.google.ar.core.CameraConfig
import com.google.ar.core.CameraConfigFilter
import com.google.ar.core.Config
import com.google.ar.core.Pose
import com.google.ar.core.Session
import com.google.ar.core.TrackingFailureReason
import com.google.ar.core.TrackingState
import com.google.ar.core.exceptions.CameraNotAvailableException
import com.google.ar.core.exceptions.SessionPausedException
import com.google.ar.core.exceptions.UnavailableException
import java.util.EnumSet
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

fun Pose.toPose3D() = Pose3D(Vector3(tx().toDouble(), ty().toDouble(), tz().toDouble()),
    Quaternion(qx().toDouble(), qy().toDouble(), qz().toDouble(), qw().toDouble()).normalized())

fun Pose3D.toArPose(): Pose = Pose(
    floatArrayOf(position.x.toFloat(), position.y.toFloat(), position.z.toFloat()),
    floatArrayOf(rotation.x.toFloat(), rotation.y.toFloat(), rotation.z.toFloat(), rotation.w.toFloat())
)

/**
 * ARCoreTracker: Google ARCore motion tracking (visual-inertial odometry).
 *
 * ARCore needs a GL texture to stream camera images into. To keep tracking independent from the
 * viewport renderer, it runs on its own thread with a headless EGL context (1x1 pbuffer) and an
 * external OES texture; Session.update() runs in BLOCKING mode on that thread, so poses are
 * produced exactly once per camera frame. Camera.getDisplayOrientedPose() gives the pose of the
 * camera in the ARCore world frame with axes aligned to the (landscape) display: +X right,
 * +Y up, looking along −Z.
 */
class ARCoreTracker(private val context: Context, private val pipeline: TrackingPipeline) {

    enum class Availability(val label: String) {
        UNKNOWN("Checking…"),
        SUPPORTED_INSTALLED("Supported, installed"),
        NEEDS_INSTALL("Supported, Google Play Services for AR must be installed/updated"),
        UNSUPPORTED("Not supported on this device"),
        ERROR("Error")
    }

    companion object {
        private const val TAG = "ARCore"
    }

    @Volatile var availability = Availability.UNKNOWN; private set
    @Volatile var lastError: String? = null; private set
    @Volatile var running = false; private set
    @Volatile var cameraConfigDescription: String = "-"; private set
    @Volatile var intrinsics: CameraIntrinsicsDto? = null; private set
    @Volatile var lastTrackingState: TrackingState? = null; private set
    @Volatile var lastFailureReason: TrackingFailureReason? = null; private set
    @Volatile var arCoreApkVersion: String = "unknown"; private set
    val frameMonitor = StreamMonitor("ARCore frames")
    private val clock = SensorTimestampManager("ARCore")

    private var session: Session? = null
    private var thread: Thread? = null
    private var anchor: Anchor? = null
    private val tasks = ConcurrentLinkedQueue<(Session) -> Unit>()
    private var displayRotation = 1
    private var viewW = 1920
    private var viewH = 1080
    private var frameSeq = 0L
    private var installRequested = false

    fun checkAvailability(): Availability {
        availability = try {
            val a = ArCoreApk.getInstance().checkAvailability(context)
            when {
                a == ArCoreApk.Availability.SUPPORTED_INSTALLED -> Availability.SUPPORTED_INSTALLED
                a == ArCoreApk.Availability.SUPPORTED_APK_TOO_OLD || a == ArCoreApk.Availability.SUPPORTED_NOT_INSTALLED -> Availability.NEEDS_INSTALL
                a == ArCoreApk.Availability.UNSUPPORTED_DEVICE_NOT_CAPABLE -> Availability.UNSUPPORTED
                a.isTransient -> Availability.UNKNOWN
                else -> Availability.UNSUPPORTED
            }
        } catch (t: Throwable) {
            lastError = t.toString(); Availability.ERROR
        }
        arCoreApkVersion = try {
            context.packageManager.getPackageInfo("com.google.ar.core", 0).versionName ?: "unknown"
        } catch (_: Exception) {
            "not installed"
        }
        AppLog.i(TAG, "availability=$availability apk=$arCoreApkVersion")
        return availability
    }

    /**
     * Must be called from Activity.onResume. Returns true when ARCore is installed and a session
     * can be created; false if an install flow was started (the activity will be resumed again).
     */
    fun ensureInstalled(activity: Activity): Boolean {
        return try {
            when (ArCoreApk.getInstance().requestInstall(activity, !installRequested)) {
                ArCoreApk.InstallStatus.INSTALLED -> { availability = Availability.SUPPORTED_INSTALLED; true }
                ArCoreApk.InstallStatus.INSTALL_REQUESTED -> { installRequested = true; false }
                else -> false
            }
        } catch (e: UnavailableException) {
            lastError = "ARCore unavailable: ${e.javaClass.simpleName}"
            availability = Availability.UNSUPPORTED
            AppLog.w(TAG, lastError!!, e)
            false
        } catch (t: Throwable) {
            lastError = t.toString()
            AppLog.e(TAG, "requestInstall failed", t)
            false
        }
    }

    fun setDisplayGeometry(rotation: Int, width: Int, height: Int) {
        displayRotation = rotation
        viewW = width.coerceAtLeast(1)
        viewH = height.coerceAtLeast(1)
        tasks.add { it.setDisplayGeometry(displayRotation, viewW, viewH) }
    }

    /** Creates (once) and resumes the ARCore session on the tracking thread. */
    fun start(preferCamera60: Boolean): Boolean {
        if (running) return true
        val ready = CountDownLatch(1)
        var ok = false
        val t = Thread({
            val egl = HeadlessEgl()
            try {
                egl.create()
                val tex = egl.createExternalTexture()
                val s = session ?: createSession(preferCamera60).also { session = it }
                s.setCameraTextureName(tex)
                s.setDisplayGeometry(displayRotation, viewW, viewH)
                s.resume()
                running = true
                pipeline.state.arRunning = true
                ok = true
                ready.countDown()
                AppLog.i(TAG, "session resumed; camera config: $cameraConfigDescription")
                loop(s)
            } catch (e: CameraNotAvailableException) {
                lastError = "Camera not available (in use by another app?)"
                AppLog.e(TAG, lastError!!, e)
            } catch (e: UnavailableException) {
                lastError = "ARCore unavailable: ${e.javaClass.simpleName}"
                availability = Availability.UNSUPPORTED
                AppLog.e(TAG, lastError!!, e)
            } catch (t: Throwable) {
                lastError = t.toString()
                AppLog.e(TAG, "ARCore thread failure", t)
            } finally {
                running = false
                pipeline.state.arRunning = false
                try { session?.pause() } catch (t: Throwable) { AppLog.w(TAG, "pause failed", t) }
                egl.release()
                ready.countDown()
            }
        }, "ARCoreTracking")
        t.priority = Thread.MAX_PRIORITY - 1
        thread = t
        t.start()
        ready.await(5, TimeUnit.SECONDS)
        return ok
    }

    private fun createSession(preferCamera60: Boolean): Session {
        val s = Session(context)
        // Camera configuration: back camera, prefer 60 fps when supported (doubles pose rate).
        val chosen: CameraConfig? = try {
            val f60 = CameraConfigFilter(s).setFacingDirection(CameraConfig.FacingDirection.BACK)
                .setTargetFps(EnumSet.of(CameraConfig.TargetFps.TARGET_FPS_60))
            val c60 = if (preferCamera60) s.getSupportedCameraConfigs(f60) else emptyList()
            if (c60.isNotEmpty()) c60[0] else {
                val f30 = CameraConfigFilter(s).setFacingDirection(CameraConfig.FacingDirection.BACK)
                    .setTargetFps(EnumSet.of(CameraConfig.TargetFps.TARGET_FPS_30))
                s.getSupportedCameraConfigs(f30).firstOrNull()
            }
        } catch (t: Throwable) {
            AppLog.w(TAG, "camera config query failed", t); null
        }
        if (chosen != null) {
            s.cameraConfig = chosen
            val fps = chosen.fpsRange
            cameraConfigDescription = "${chosen.imageSize.width}x${chosen.imageSize.height} @ ${fps.lower}-${fps.upper} fps, cameraId=${chosen.cameraId}"
        }
        val cfg = Config(s).apply {
            updateMode = Config.UpdateMode.BLOCKING
            planeFindingMode = Config.PlaneFindingMode.DISABLED
            lightEstimationMode = Config.LightEstimationMode.DISABLED
            depthMode = Config.DepthMode.DISABLED
            instantPlacementMode = Config.InstantPlacementMode.DISABLED
            focusMode = Config.FocusMode.FIXED
        }
        s.configure(cfg)
        return s
    }

    private fun loop(s: Session) {
        var lastTs = Long.MIN_VALUE
        while (running && !Thread.currentThread().isInterrupted) {
            while (true) {
                val task = tasks.poll() ?: break
                try { task(s) } catch (t: Throwable) { AppLog.e(TAG, "task failed", t) }
            }
            val frame = try {
                s.update()
            } catch (e: SessionPausedException) {
                break
            } catch (e: CameraNotAvailableException) {
                lastError = "Camera became unavailable"
                AppLog.e(TAG, lastError!!, e)
                break
            } catch (t: Throwable) {
                lastError = t.toString()
                AppLog.e(TAG, "update failed", t)
                SystemClock.sleep(10)
                continue
            }
            val ts = frame.timestamp
            if (ts == 0L || ts == lastTs) continue // no new camera image
            lastTs = ts
            val now = SystemClock.elapsedRealtimeNanos()
            val t = clock.convert(ts, now)
            frameMonitor.onSample(t)
            val cam = frame.camera
            val st = cam.trackingState
            lastTrackingState = st
            lastFailureReason = cam.trackingFailureReason
            if (st == TrackingState.TRACKING && intrinsics == null) captureIntrinsics(cam)
            val a = anchor
            val anchorPose = if (a != null && a.trackingState == TrackingState.TRACKING) a.pose.toPose3D() else null
            pipeline.onArObservation(
                ArObservation(t, cam.displayOrientedPose.toPose3D(), mapState(st), mapReason(cam.trackingFailureReason), anchorPose, frameSeq++)
            )
        }
    }

    private fun captureIntrinsics(cam: com.google.ar.core.Camera) {
        try {
            val i = cam.imageIntrinsics
            val f = i.focalLength; val c = i.principalPoint; val d = i.imageDimensions
            intrinsics = CameraIntrinsicsDto(listOf(f[0].toDouble(), f[1].toDouble()), listOf(c[0].toDouble(), c[1].toDouble()), d[0], d[1])
            AppLog.i(TAG, "intrinsics fx=${f[0]} fy=${f[1]} size=${d[0]}x${d[1]} hfov=${"%.1f".format(intrinsics!!.horizontalFovDeg())}")
        } catch (t: Throwable) {
            AppLog.w(TAG, "intrinsics unavailable", t)
        }
    }

    /**
     * Creates the Position-1 anchor at the given world pose on the tracking thread.
     * [callback] receives the anchor's pose (or null if it could not be created).
     */
    fun createReferenceAnchor(callback: (Pose3D?) -> Unit) {
        if (!running) { callback(null); return }
        tasks.add { s ->
            try {
                anchor?.detach()
                anchor = null
                val pose = pipeline.currentWorldPose(SystemClock.elapsedRealtimeNanos())
                if (pose == null || lastTrackingState != TrackingState.TRACKING) {
                    callback(null)
                } else {
                    val a = s.createAnchor(pose.toArPose())
                    anchor = a
                    callback(a.pose.toPose3D())
                }
            } catch (t: Throwable) {
                AppLog.e(TAG, "anchor creation failed", t)
                callback(null)
            }
        }
    }

    fun clearAnchor() {
        tasks.add { anchor?.detach(); anchor = null }
    }

    fun stop() {
        if (!running && thread == null) return
        running = false
        thread?.let {
            it.join(1500)
            if (it.isAlive) {
                AppLog.w(TAG, "tracking thread did not stop in time; interrupting")
                it.interrupt()
                it.join(500)
            }
        }
        thread = null
        AppLog.i(TAG, "stopped")
    }

    fun destroy() {
        stop()
        try { session?.close() } catch (t: Throwable) { AppLog.w(TAG, "close failed", t) }
        session = null
        anchor = null
    }

    private fun mapState(s: TrackingState) = when (s) {
        TrackingState.TRACKING -> ArTrackingState.TRACKING
        TrackingState.PAUSED -> ArTrackingState.PAUSED
        TrackingState.STOPPED -> ArTrackingState.STOPPED
    }

    private fun mapReason(r: TrackingFailureReason) = when (r) {
        TrackingFailureReason.NONE -> ArFailureReason.NONE
        TrackingFailureReason.BAD_STATE -> ArFailureReason.BAD_STATE
        TrackingFailureReason.INSUFFICIENT_LIGHT -> ArFailureReason.INSUFFICIENT_LIGHT
        TrackingFailureReason.EXCESSIVE_MOTION -> ArFailureReason.EXCESSIVE_MOTION
        TrackingFailureReason.INSUFFICIENT_FEATURES -> ArFailureReason.INSUFFICIENT_FEATURES
        TrackingFailureReason.CAMERA_UNAVAILABLE -> ArFailureReason.CAMERA_UNAVAILABLE
    }

    fun clockReport() = clock.toString()
}

/** Offscreen EGL context used only so ARCore can stream camera frames into an OES texture. */
private class HeadlessEgl {
    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var ctx: EGLContext = EGL14.EGL_NO_CONTEXT
    private var surface: EGLSurface = EGL14.EGL_NO_SURFACE

    fun create() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val v = IntArray(2)
        check(EGL14.eglInitialize(display, v, 0, v, 1)) { "eglInitialize failed" }
        val attribs = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, 0x40 /* EGL_OPENGL_ES3_BIT_KHR */,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val num = IntArray(1)
        check(EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, num, 0) && num[0] > 0) { "eglChooseConfig failed" }
        ctx = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        check(ctx != EGL14.EGL_NO_CONTEXT) { "eglCreateContext failed" }
        surface = EGL14.eglCreatePbufferSurface(display, configs[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        check(EGL14.eglMakeCurrent(display, surface, surface, ctx)) { "eglMakeCurrent failed" }
    }

    fun createExternalTexture(): Int {
        val t = IntArray(1)
        GLES20.glGenTextures(1, t, 0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, t[0])
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        return t[0]
    }

    fun release() {
        if (display != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
            if (ctx != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, ctx)
            EGL14.eglTerminate(display)
        }
        display = EGL14.EGL_NO_DISPLAY; ctx = EGL14.EGL_NO_CONTEXT; surface = EGL14.EGL_NO_SURFACE
    }
}
