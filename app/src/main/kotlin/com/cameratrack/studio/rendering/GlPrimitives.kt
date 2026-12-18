package com.cameratrack.studio.rendering

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.opengl.GLES30
import android.opengl.GLUtils
import android.opengl.Matrix
import com.cameratrack.studio.core.log.AppLog
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

object GlUtil {
    fun compile(type: Int, src: String): Int {
        val s = GLES30.glCreateShader(type)
        GLES30.glShaderSource(s, src)
        GLES30.glCompileShader(s)
        val ok = IntArray(1)
        GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(s)
            GLES30.glDeleteShader(s)
            throw IllegalStateException("Shader compile failed: $log")
        }
        return s
    }

    fun program(vs: String, fs: String): Int {
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, compile(GLES30.GL_VERTEX_SHADER, vs))
        GLES30.glAttachShader(p, compile(GLES30.GL_FRAGMENT_SHADER, fs))
        GLES30.glLinkProgram(p)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) throw IllegalStateException("Program link failed: ${GLES30.glGetProgramInfoLog(p)}")
        return p
    }

    fun floatBuffer(n: Int): FloatBuffer = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

    fun checkError(where: String) {
        val e = GLES30.glGetError()
        if (e != GLES30.GL_NO_ERROR) AppLog.w("GL", "GL error 0x${Integer.toHexString(e)} at $where")
    }
}

/** Shader for coloured lines/points: xyz + rgba per vertex. */
class ColorProgram {
    val id = GlUtil.program(
        """#version 300 es
        uniform mat4 uMvp;
        uniform float uPointSize;
        layout(location = 0) in vec3 aPos;
        layout(location = 1) in vec4 aColor;
        out vec4 vColor;
        void main() {
            gl_Position = uMvp * vec4(aPos, 1.0);
            gl_PointSize = uPointSize;
            vColor = aColor;
        }""",
        """#version 300 es
        precision mediump float;
        uniform float uRoundPoints;
        uniform float uAlpha;
        in vec4 vColor;
        out vec4 outColor;
        void main() {
            if (uRoundPoints > 0.5) {
                vec2 c = gl_PointCoord - vec2(0.5);
                if (dot(c, c) > 0.25) discard;
            }
            outColor = vec4(vColor.rgb, vColor.a * uAlpha);
        }"""
    )
    val uMvp = GLES30.glGetUniformLocation(id, "uMvp")
    val uPointSize = GLES30.glGetUniformLocation(id, "uPointSize")
    val uRound = GLES30.glGetUniformLocation(id, "uRoundPoints")
    val uAlpha = GLES30.glGetUniformLocation(id, "uAlpha")

    fun use(mvp: FloatArray, pointSize: Float = 1f, round: Boolean = false, alpha: Float = 1f) {
        GLES30.glUseProgram(id)
        GLES30.glUniformMatrix4fv(uMvp, 1, false, mvp, 0)
        GLES30.glUniform1f(uPointSize, pointSize)
        GLES30.glUniform1f(uRound, if (round) 1f else 0f)
        GLES30.glUniform1f(uAlpha, alpha)
    }
}

/** Static or dynamic coloured vertex batch (VAO + VBO). */
class VertexBatch(private val mode: Int, initialCapacity: Int = 1024, private val dynamic: Boolean = false) {
    private val vao = IntArray(1)
    private val vbo = IntArray(1)
    var count = 0
        private set
    private var capacity = 0
    private var scratch: FloatBuffer = GlUtil.floatBuffer(7 * 256)

    /** Reusable direct buffer (avoids allocating on every upload). */
    private fun scratchFor(floats: Int): FloatBuffer {
        if (scratch.capacity() < floats) scratch = GlUtil.floatBuffer(maxOf(floats, scratch.capacity() * 2))
        scratch.clear()
        return scratch
    }

    init {
        GLES30.glGenVertexArrays(1, vao, 0)
        GLES30.glGenBuffers(1, vbo, 0)
        GLES30.glBindVertexArray(vao[0])
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[0])
        allocate(initialCapacity)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 28, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 4, GLES30.GL_FLOAT, false, 28, 12)
        GLES30.glBindVertexArray(0)
    }

    private fun allocate(vertices: Int) {
        capacity = vertices
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, vertices * 28, null, if (dynamic) GLES30.GL_DYNAMIC_DRAW else GLES30.GL_STATIC_DRAW)
    }

    /** Replaces all vertices. */
    fun set(data: FloatArray, vertexCount: Int) {
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[0])
        if (vertexCount > capacity) {
            GLES30.glBindVertexArray(vao[0])
            allocate(maxOf(vertexCount, capacity * 2))
            GLES30.glBindVertexArray(0)
        }
        if (vertexCount > 0) {
            val fb = scratchFor(vertexCount * 7)
            fb.put(data, 0, vertexCount * 7).position(0)
            GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, vertexCount * 28, fb)
        }
        count = vertexCount
    }

    /** Appends vertices (data[offsetVertex .. offsetVertex+n)) at the end; grows the buffer by re-uploading. */
    fun append(data: FloatArray, offsetVertex: Int, n: Int, all: FloatArray, total: Int) {
        if (n <= 0) return
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[0])
        if (count + n > capacity) {
            // grow: re-upload everything once (amortised O(1))
            GLES30.glBindVertexArray(vao[0])
            allocate(maxOf((count + n) * 2, 1024))
            GLES30.glBindVertexArray(0)
            val fb = scratchFor(total * 7)
            fb.put(all, 0, total * 7).position(0)
            GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, total * 28, fb)
            count = total
            return
        }
        val fb = scratchFor(n * 7)
        fb.put(data, offsetVertex * 7, n * 7).position(0)
        GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, count * 28, n * 28, fb)
        count += n
    }

    fun draw(first: Int = 0, n: Int = count) {
        if (n <= 0) return
        GLES30.glBindVertexArray(vao[0])
        GLES30.glDrawArrays(mode, first, n)
        GLES30.glBindVertexArray(0)
    }

    fun reset() {
        count = 0
    }
}

/** Small helper to build line lists. */
class LineBuilder {
    private var d = FloatArray(7 * 256)
    var n = 0
        private set

    fun v(x: Float, y: Float, z: Float, c: FloatArray, a: Float = c[3]) {
        if ((n + 1) * 7 > d.size) d = d.copyOf(d.size * 2)
        val o = n * 7
        d[o] = x; d[o + 1] = y; d[o + 2] = z; d[o + 3] = c[0]; d[o + 4] = c[1]; d[o + 5] = c[2]; d[o + 6] = a
        n++
    }

    fun line(x0: Float, y0: Float, z0: Float, x1: Float, y1: Float, z1: Float, c: FloatArray, a: Float = c[3]) {
        v(x0, y0, z0, c, a); v(x1, y1, z1, c, a)
    }

    fun data() = d
}

/** Billboard text labels rendered from a Canvas-generated texture atlas. */
class LabelRenderer(labels: List<String>) {
    private val program = GlUtil.program(
        """#version 300 es
        uniform mat4 uMvp;
        layout(location = 0) in vec3 aPos;
        layout(location = 1) in vec2 aUv;
        out vec2 vUv;
        void main() { gl_Position = uMvp * vec4(aPos, 1.0); vUv = aUv; }""",
        """#version 300 es
        precision mediump float;
        uniform sampler2D uTex;
        uniform vec4 uColor;
        in vec2 vUv;
        out vec4 o;
        void main() { vec4 t = texture(uTex, vUv); o = vec4(uColor.rgb, uColor.a * t.a); }"""
    )
    private val uMvp = GLES30.glGetUniformLocation(program, "uMvp")
    private val uColor = GLES30.glGetUniformLocation(program, "uColor")
    private val tex = IntArray(1)
    private val cellW = 128
    private val cellH = 48
    private val index = labels.withIndex().associate { it.value to it.index }
    private val rows = labels.size
    private val vao = IntArray(1)
    private val vbo = IntArray(1)
    private val tmp = FloatArray(16)
    private val quad = GlUtil.floatBuffer(6 * 5)
    private val widths = FloatArray(labels.size)

    init {
        val bmp = Bitmap.createBitmap(cellW, cellH * rows, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE; textSize = 36f; typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
        labels.forEachIndexed { i, s ->
            c.drawText(s, 4f, i * cellH + 38f, p)
            widths[i] = ((p.measureText(s) + 8f) / cellW).coerceAtMost(1f)
        }
        GLES30.glGenTextures(1, tex, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[0])
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
        bmp.recycle()
        GLES30.glGenVertexArrays(1, vao, 0)
        GLES30.glGenBuffers(1, vbo, 0)
        GLES30.glBindVertexArray(vao[0])
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[0])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, 6 * 5 * 4, null, GLES30.GL_DYNAMIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 20, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 20, 12)
        GLES30.glBindVertexArray(0)
    }

    /**
     * Draws [label] at world position (x,y,z) as a camera-facing quad of world height [h].
     * [view] provides the camera right/up axes.
     */
    fun draw(label: String, x: Float, y: Float, z: Float, h: Float, view: FloatArray, viewProj: FloatArray, color: FloatArray) {
        val i = index[label] ?: return
        val w = h * (cellW.toFloat() / cellH) * widths[i]
        // camera right and up in world space = first two rows of the view rotation
        val rx = view[0]; val ry = view[4]; val rz = view[8]
        val ux = view[1]; val uy = view[5]; val uz = view[9]
        val v0 = i.toFloat() / rows; val v1 = (i + 1).toFloat() / rows
        val u1 = widths[i]
        fun put(a: Float, b: Float, u: Float, v: Float) {
            quad.put(x + rx * a + ux * b); quad.put(y + ry * a + uy * b); quad.put(z + rz * a + uz * b); quad.put(u); quad.put(v)
        }
        quad.position(0)
        put(0f, 0f, 0f, v1); put(w, 0f, u1, v1); put(w, h, u1, v0)
        put(0f, 0f, 0f, v1); put(w, h, u1, v0); put(0f, h, 0f, v0)
        quad.position(0)
        GLES30.glUseProgram(program)
        Matrix.multiplyMM(tmp, 0, viewProj, 0, IDENTITY, 0)
        GLES30.glUniformMatrix4fv(uMvp, 1, false, tmp, 0)
        GLES30.glUniform4fv(uColor, 1, color, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[0])
        GLES30.glBindVertexArray(vao[0])
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[0])
        GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, 6 * 5 * 4, quad)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 6)
        GLES30.glBindVertexArray(0)
    }

    companion object {
        private val IDENTITY = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
    }
}
