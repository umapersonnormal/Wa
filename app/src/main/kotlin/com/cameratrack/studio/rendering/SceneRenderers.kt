package com.cameratrack.studio.rendering

import android.opengl.GLES30
import kotlin.math.tan

/** World grid (1 m cells, 10 m majors) on the horizontal plane through the origin + XYZ axes + ground plane. */
class GridRenderer {
    private val lines = VertexBatch(GLES30.GL_LINES)
    private val ground = VertexBatch(GLES30.GL_TRIANGLES)
    private val axes = VertexBatch(GLES30.GL_LINES)

    init {
        val b = LineBuilder()
        val half = 50
        for (i in -half..half) {
            val c = if (i % 10 == 0) Palette.GRID_MAJOR else Palette.GRID
            val a = if (i % 10 == 0) 0.9f else 0.55f
            if (i != 0) {
                b.line(i.toFloat(), 0f, -half.toFloat(), i.toFloat(), 0f, half.toFloat(), c, a)
                b.line(-half.toFloat(), 0f, i.toFloat(), half.toFloat(), 0f, i.toFloat(), c, a)
            }
        }
        lines.set(b.data(), b.n)
        val g = LineBuilder()
        val s = half.toFloat()
        val gc = floatArrayOf(0.09f, 0.1f, 0.12f, 1f)
        g.v(-s, -0.002f, -s, gc, 0.6f); g.v(s, -0.002f, -s, gc, 0.6f); g.v(s, -0.002f, s, gc, 0.6f)
        g.v(-s, -0.002f, -s, gc, 0.6f); g.v(s, -0.002f, s, gc, 0.6f); g.v(-s, -0.002f, s, gc, 0.6f)
        ground.set(g.data(), g.n)
        val a = LineBuilder()
        a.line(0f, 0f, 0f, 1f, 0f, 0f, Palette.RED)              // +X right
        a.line(0f, 0f, 0f, 0f, 1f, 0f, Palette.GREEN)            // +Y up
        a.line(0f, 0f, 0f, 0f, 0f, 1f, Palette.BLUE)             // +Z back (camera looks -Z)
        a.line(0f, 0f, 0f, -s, 0f, 0f, Palette.RED, 0.35f)
        a.line(0f, 0f, 0f, 0f, 0f, -s, Palette.BLUE, 0.35f)
        a.line(0f, 0f, 0f, s, 0f, 0f, Palette.RED, 0.35f)
        a.line(0f, 0f, 0f, 0f, 0f, s, Palette.BLUE, 0.35f)
        axes.set(a.data(), a.n)
    }

    fun draw(p: ColorProgram, viewProj: FloatArray) {
        p.use(viewProj)
        ground.draw()
        lines.draw()
        GLES30.glLineWidth(3f)
        axes.draw()
        GLES30.glLineWidth(1f)
    }
}

/**
 * Wireframe virtual camera in camera-local coordinates (+X right, +Y up, looking along −Z):
 * body, lens, frustum (from the horizontal FOV), forward arrow and an "up" triangle.
 */
class CameraModel {
    private val batch = VertexBatch(GLES30.GL_LINES)
    private var builtFov = -1f
    private var builtAspect = -1f

    fun ensure(hFovDeg: Float, aspect: Float) {
        if (hFovDeg == builtFov && aspect == builtAspect) return
        builtFov = hFovDeg; builtAspect = aspect
        val b = LineBuilder()
        val c = Palette.CYAN
        // body box 0.16 x 0.09 x 0.05, centred behind the optical centre
        val w = 0.08f; val h = 0.045f; val z0 = 0.0f; val z1 = 0.05f
        val corners = arrayOf(floatArrayOf(-w, -h), floatArrayOf(w, -h), floatArrayOf(w, h), floatArrayOf(-w, h))
        for (i in 0 until 4) {
            val a = corners[i]; val n = corners[(i + 1) % 4]
            b.line(a[0], a[1], z0, n[0], n[1], z0, c); b.line(a[0], a[1], z1, n[0], n[1], z1, c)
            b.line(a[0], a[1], z0, a[0], a[1], z1, c)
        }
        // lens
        val lw = 0.03f
        val lz = -0.04f
        val lens = arrayOf(floatArrayOf(-lw, -lw), floatArrayOf(lw, -lw), floatArrayOf(lw, lw), floatArrayOf(-lw, lw))
        for (i in 0 until 4) {
            val a = lens[i]; val n = lens[(i + 1) % 4]
            b.line(a[0], a[1], lz, n[0], n[1], lz, Palette.BLUE); b.line(a[0], a[1], 0f, a[0], a[1], lz, Palette.BLUE)
        }
        // frustum to distance d
        val d = 0.45f
        val fx = d * tan(Math.toRadians(hFovDeg / 2.0)).toFloat()
        val fy = fx / aspect
        val f = arrayOf(floatArrayOf(-fx, -fy), floatArrayOf(fx, -fy), floatArrayOf(fx, fy), floatArrayOf(-fx, fy))
        for (i in 0 until 4) {
            val a = f[i]; val n = f[(i + 1) % 4]
            b.line(0f, 0f, 0f, a[0], a[1], -d, c, 0.6f)
            b.line(a[0], a[1], -d, n[0], n[1], -d, c, 0.8f)
        }
        // up indicator triangle on top of the frustum
        b.line(-fx * 0.35f, fy * 1.05f, -d, 0f, fy * 1.45f, -d, Palette.GREEN)
        b.line(0f, fy * 1.45f, -d, fx * 0.35f, fy * 1.05f, -d, Palette.GREEN)
        b.line(fx * 0.35f, fy * 1.05f, -d, -fx * 0.35f, fy * 1.05f, -d, Palette.GREEN)
        // forward direction arrow
        b.line(0f, 0f, 0f, 0f, 0f, -0.8f, Palette.WHITE, 0.9f)
        b.line(0f, 0f, -0.8f, 0.03f, 0f, -0.72f, Palette.WHITE, 0.9f)
        b.line(0f, 0f, -0.8f, -0.03f, 0f, -0.72f, Palette.WHITE, 0.9f)
        // local axes
        b.line(0f, 0f, 0f, 0.12f, 0f, 0f, Palette.RED)
        b.line(0f, 0f, 0f, 0f, 0.12f, 0f, Palette.GREEN)
        batch.set(b.data(), b.n)
    }

    fun draw(p: ColorProgram, mvp: FloatArray, alpha: Float) {
        p.use(mvp, alpha = alpha)
        GLES30.glLineWidth(2f)
        batch.draw()
        GLES30.glLineWidth(1f)
    }
}

/** Incrementally uploaded line strip for a [TrajectoryBuffer]. */
class TrajectoryRenderer(private val source: TrajectoryBuffer) {
    private val batch = VertexBatch(GLES30.GL_LINE_STRIP, 4096, dynamic = true)
    private var uploaded = 0
    private var generation = -1

    fun sync() {
        if (generation != source.generation) {
            generation = source.generation
            batch.reset()
            uploaded = 0
        }
        uploaded = source.copyNew(uploaded) { data, from, n -> batch.append(data, from, n, data, from + n) }
    }

    fun draw(p: ColorProgram, viewProj: FloatArray, alpha: Float = 1f) {
        p.use(viewProj, alpha = alpha)
        GLES30.glLineWidth(3f)
        batch.draw()
        GLES30.glLineWidth(1f)
    }

    val count get() = batch.count
}
