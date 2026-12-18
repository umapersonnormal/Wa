package com.cameratrack.studio.rendering

import android.annotation.SuppressLint
import android.content.Context
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import com.cameratrack.studio.core.log.AppLog
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * Real-time 3D viewport (OpenGL ES 3.0): grid, ground plane, XYZ axes, POSITION 1 marker,
 * recorded trajectory, current camera position and the virtual camera model (body, lens,
 * frustum, forward + up indicators), with coordinate labels.
 */
class ViewportRenderer(private val scene: ViewportScene, val orbit: OrbitCamera) : GLSurfaceView.Renderer {
    private lateinit var prog: ColorProgram
    private lateinit var grid: GridRenderer
    private lateinit var cameraModel: CameraModel
    private lateinit var trajectory: TrajectoryRenderer
    private lateinit var compare: TrajectoryRenderer
    private lateinit var labels: LabelRenderer
    private lateinit var markers: VertexBatch
    private lateinit var p1Marker: VertexBatch
    private var aspect = 1f
    private val viewProj = FloatArray(16)
    private val model = FloatArray(16)
    private val mvp = FloatArray(16)
    private val scaleM = FloatArray(16)
    private val tmp = FloatArray(16)
    private val point = FloatArray(7)
    @Volatile var initError: String? = null
        private set

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        try {
            prog = ColorProgram()
            grid = GridRenderer()
            cameraModel = CameraModel()
            trajectory = TrajectoryRenderer(scene.trajectory)
            compare = TrajectoryRenderer(scene.compareTrajectory)
            labels = LabelRenderer(listOf("X", "Y", "Z", "P1", "-Z fwd"))
            markers = VertexBatch(GLES30.GL_POINTS, 4, dynamic = true)
            // Position 1 marker: small axis tripod + ring
            val b = LineBuilder()
            val r = 0.12f
            val segs = 32
            for (i in 0 until segs) {
                val a0 = (i * 2 * Math.PI / segs).toFloat(); val a1 = ((i + 1) * 2 * Math.PI / segs).toFloat()
                b.line(r * kotlin.math.cos(a0), 0f, r * kotlin.math.sin(a0), r * kotlin.math.cos(a1), 0f, r * kotlin.math.sin(a1), Palette.GREEN)
            }
            b.line(0f, 0f, 0f, 0f, 0f, -0.25f, Palette.GREEN)
            p1Marker = VertexBatch(GLES30.GL_LINES).also { it.set(b.data(), b.n) }
            GLES30.glClearColor(0.055f, 0.06f, 0.07f, 1f)
            GLES30.glEnable(GLES30.GL_DEPTH_TEST)
            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
            initError = null
        } catch (t: Throwable) {
            initError = t.message
            AppLog.e("Viewport", "GL init failed", t)
        }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES30.glViewport(0, 0, width, height)
        aspect = width.toFloat() / height.coerceAtLeast(1)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        if (initError != null) return
        val pose = scene.currentPose()
        if (orbit.follow && pose != null) orbit.setTarget(pose.position.x.toFloat(), pose.position.y.toFloat(), pose.position.z.toFloat())
        orbit.update(aspect)
        Matrix.multiplyMM(viewProj, 0, orbit.proj, 0, orbit.view, 0)
        val sizeScale = (orbit.distance * 0.12f).coerceIn(0.3f, 20f)

        grid.draw(prog, viewProj)

        // axis labels
        GLES30.glDepthMask(false)
        labels.draw("X", 1.05f, 0f, 0f, 0.12f * sizeScale, orbit.view, viewProj, Palette.RED)
        labels.draw("Y", 0f, 1.05f, 0f, 0.12f * sizeScale, orbit.view, viewProj, Palette.GREEN)
        labels.draw("Z", 0f, 0f, 1.05f, 0.12f * sizeScale, orbit.view, viewProj, Palette.BLUE)
        GLES30.glDepthMask(true)

        if (scene.showPosition1) {
            Matrix.setIdentityM(model, 0)
            Matrix.scaleM(model, 0, sizeScale, sizeScale, sizeScale)
            Matrix.multiplyMM(mvp, 0, viewProj, 0, model, 0)
            prog.use(mvp)
            GLES30.glLineWidth(2f)
            p1Marker.draw()
            GLES30.glLineWidth(1f)
            GLES30.glDepthMask(false)
            labels.draw("P1", 0.05f * sizeScale, 0.06f * sizeScale, 0f, 0.1f * sizeScale, orbit.view, viewProj, Palette.GREEN)
            GLES30.glDepthMask(true)
        }

        if (scene.showTrajectory) {
            if (scene.showCompare) {
                compare.sync()
                compare.draw(prog, viewProj, 0.45f)
            }
            trajectory.sync()
            trajectory.draw(prog, viewProj)
        }

        if (pose != null) {
            // current position point
            point[0] = pose.position.x.toFloat(); point[1] = pose.position.y.toFloat(); point[2] = pose.position.z.toFloat()
            val c = if (scene.playbackPose != null) (if (scene.playbackUncertain) Palette.AMBER else Palette.WHITE) else Palette.WHITE
            point[3] = c[0]; point[4] = c[1]; point[5] = c[2]; point[6] = 1f
            markers.set(point, 1)
            prog.use(viewProj, pointSize = 14f, round = true)
            markers.draw()
            // camera model
            val m = pose.toMatrix4().toFloatArray()
            Matrix.setIdentityM(scaleM, 0)
            Matrix.scaleM(scaleM, 0, sizeScale, sizeScale, sizeScale)
            Matrix.multiplyMM(tmp, 0, m, 0, scaleM, 0)
            Matrix.multiplyMM(mvp, 0, viewProj, 0, tmp, 0)
            cameraModel.ensure(scene.horizontalFovDeg, scene.aspect)
            cameraModel.draw(prog, mvp, 1f)
        }
    }
}

/** GLSurfaceView with orbit (1 finger), pan (2 fingers), pinch zoom and double-tap reset. */
@SuppressLint("ViewConstructor")
class ViewportView(context: Context, scene: ViewportScene, val orbit: OrbitCamera) : GLSurfaceView(context) {
    val renderer = ViewportRenderer(scene, orbit)
    private var lastX = 0f
    private var lastY = 0f
    private var lastMidX = 0f
    private var lastMidY = 0f
    private var mode = 0 // 0 none, 1 orbit, 2 pan

    private val scale = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            orbit.zoom(d.scaleFactor); return true
        }
    })
    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean {
            orbit.reset(); return true
        }
    })

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(8, 8, 8, 8, 16, 4)
        preserveEGLContextOnPause = true
        setRenderer(renderer)
        renderMode = RENDERMODE_CONTINUOUSLY
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        scale.onTouchEvent(e)
        gestures.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { mode = 1; lastX = e.x; lastY = e.y }
            MotionEvent.ACTION_POINTER_DOWN -> {
                mode = 2
                lastMidX = (e.getX(0) + e.getX(1)) / 2; lastMidY = (e.getY(0) + e.getY(1)) / 2
            }
            MotionEvent.ACTION_MOVE -> {
                if (mode == 1 && e.pointerCount == 1) {
                    orbit.orbit((e.x - lastX) * 0.3f, (e.y - lastY) * 0.3f)
                    lastX = e.x; lastY = e.y
                } else if (mode == 2 && e.pointerCount >= 2) {
                    val mx = (e.getX(0) + e.getX(1)) / 2; val my = (e.getY(0) + e.getY(1)) / 2
                    orbit.pan((mx - lastMidX) / width, (my - lastMidY) / height)
                    lastMidX = mx; lastMidY = my
                }
            }
            MotionEvent.ACTION_POINTER_UP -> mode = 0
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> mode = 0
        }
        return true
    }
}
