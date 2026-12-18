package com.cameratrack.studio.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.sp
import com.cameratrack.studio.ui.components.SmallButton
import com.cameratrack.studio.ui.theme.CtColors
import com.cameratrack.studio.ui.viewmodel.TimelineCurves
import kotlin.math.max
import kotlin.math.min

/**
 * Motion timeline editor: translation (X, Y, Z) or rotation (pitch, yaw, roll) curves, tracking
 * loss bands, discontinuity / cut markers, Position 1 marker, in/out markers, playhead, export
 * frame (keyframe) ticks when zoomed in. Pinch or buttons to zoom, drag to scroll, tap to seek.
 */
@Composable
fun TimelineView(
    curves: TimelineCurves?,
    rawCurves: TimelineCurves?,
    showRaw: Boolean,
    playheadNs: Long,
    inNs: Long,
    outNs: Long,
    fps: Double,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    var tab by remember { mutableIntStateOf(0) }
    var zoom by remember { mutableDoubleStateOf(1.0) }      // 1 = whole recording
    var offsetFrac by remember { mutableDoubleStateOf(0.0) } // left edge as fraction of duration
    Column(modifier) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp4), verticalAlignment = Alignment.CenterVertically) {
            SmallButton("TRANSLATION", { tab = 0 }, selected = tab == 0)
            SmallButton("ROTATION", { tab = 1 }, selected = tab == 1)
            Spacer(Modifier.width(8.dp4))
            SmallButton("ZOOM +", { zoom = min(zoom * 2, 4096.0) })
            SmallButton("ZOOM −", { zoom = max(zoom / 2, 1.0); offsetFrac = offsetFrac.coerceIn(0.0, 1 - 1 / zoom) })
            SmallButton("FIT", { zoom = 1.0; offsetFrac = 0.0 })
            Spacer(Modifier.width(8.dp4))
            val labels = if (tab == 0) listOf("X" to CtColors.Red, "Y" to CtColors.Green, "Z" to CtColors.Blue)
            else listOf("Pitch" to CtColors.Red, "Yaw" to CtColors.Green, "Roll" to CtColors.Blue)
            labels.forEach { (l, c) -> Text(" $l ", color = c, fontSize = 12.sp) }
            Text(if (tab == 0) "  (m)" else "  (deg)", color = CtColors.Dim, fontSize = 11.sp)
            Spacer(Modifier.width(8.dp4))
            Text("amber = uncertain  |  red line = discontinuity/cut  |  green = Position 1", color = CtColors.Dim, fontSize = 10.sp)
        }
        val c = curves
        if (c == null || c.timeNs.isEmpty()) {
            Text("Processing…", color = CtColors.Dim)
            return@Column
        }
        val t0 = c.timeNs.first()
        val dur = (c.timeNs.last() - t0).coerceAtLeast(1)
        Canvas(
            Modifier.fillMaxWidth().fillMaxSize()
                .pointerInput(c) {
                    detectTapGestures { p ->
                        val visDur = dur / zoom
                        onSeek(t0 + (offsetFrac * dur + p.x / size.width * visDur).toLong())
                    }
                }
                .pointerInput(c, zoom) {
                    detectHorizontalDragGestures { _, dx ->
                        if (zoom > 1.0) offsetFrac = (offsetFrac - dx / size.width / zoom).coerceIn(0.0, 1 - 1 / zoom)
                        else {
                            // at full zoom, dragging scrubs
                        }
                    }
                }
                .pointerInput(c) {
                    detectTransformGestures { centroid, _, z, _ ->
                        if (z != 1f) {
                            val anchor = offsetFrac + centroid.x / size.width / zoom
                            zoom = (zoom * z).coerceIn(1.0, 4096.0)
                            offsetFrac = (anchor - centroid.x / size.width / zoom).coerceIn(0.0, 1 - 1 / zoom)
                        }
                    }
                }
        ) {
            val w = size.width
            val h = size.height
            val visStart = t0 + (offsetFrac * dur).toLong()
            val visDur = (dur / zoom).toLong().coerceAtLeast(1)
            fun xOf(t: Long) = ((t - visStart).toDouble() / visDur * w).toFloat()
            drawRect(CtColors.Black, size = size)
            // uncertain intervals
            for (r in c.uncertain) {
                val a = xOf(r.first); val b = xOf(r.last)
                if (b >= 0 && a <= w) drawRect(CtColors.Yellow.copy(alpha = 0.16f), topLeft = Offset(max(a, 0f), 0f), size = Size(min(b, w) - max(a, 0f) + 1f, h))
            }
            // in/out markers (selection)
            val xi = xOf(inNs); val xo = xOf(outNs)
            drawRect(CtColors.Cyan.copy(alpha = 0.06f), topLeft = Offset(max(xi, 0f), 0f), size = Size(max(0f, min(xo, w) - max(xi, 0f)), h))
            // frame ticks (keyframes at export fps) when zoomed in enough
            val frameNs = 1e9 / fps
            if (visDur / frameNs < w / 6) {
                var f = kotlin.math.ceil((visStart - t0) / frameNs).toLong()
                while (true) {
                    val t = t0 + (f * frameNs).toLong()
                    if (t > visStart + visDur) break
                    val x = xOf(t)
                    drawLine(CtColors.Stroke, Offset(x, h - 8f), Offset(x, h), 1f)
                    f++
                }
            }
            // value range
            val arr = if (tab == 0) c.pos else c.rot
            val i0 = lowerIndex(c.timeNs, visStart)
            val i1 = min(c.timeNs.size - 1, lowerIndex(c.timeNs, visStart + visDur) + 1)
            var lo = Float.MAX_VALUE; var hi = -Float.MAX_VALUE
            for (k in 0 until 3) for (i in i0..i1) { lo = min(lo, arr[k][i]); hi = max(hi, arr[k][i]) }
            if (hi - lo < 1e-3f) { hi += 0.5f; lo -= 0.5f }
            val pad = (hi - lo) * 0.08f
            lo -= pad; hi += pad
            fun yOf(v: Float) = h - (v - lo) / (hi - lo) * h
            // zero line
            if (lo < 0 && hi > 0) drawLine(CtColors.Stroke, Offset(0f, yOf(0f)), Offset(w, yOf(0f)), 1f)
            val colors = listOf(CtColors.Red, CtColors.Green, CtColors.Blue)
            fun drawCurves(cv: TimelineCurves, alpha: Float, dashed: Boolean) {
                val a2 = if (tab == 0) cv.pos else cv.rot
                val j0 = lowerIndex(cv.timeNs, visStart)
                val j1 = min(cv.timeNs.size - 1, lowerIndex(cv.timeNs, visStart + visDur) + 1)
                for (k in 0 until 3) {
                    val path = Path()
                    // per-pixel decimation (min/max envelope)
                    var lastX = Int.MIN_VALUE
                    var first = true
                    var mn = 0f; var mx = 0f
                    for (i in j0..j1) {
                        val x = xOf(cv.timeNs[i])
                        val xi2 = x.toInt()
                        val v = a2[k][i]
                        if (xi2 != lastX) {
                            if (!first) { path.lineTo(lastX.toFloat(), yOf(mn)); path.lineTo(lastX.toFloat(), yOf(mx)) }
                            if (first) { path.moveTo(x, yOf(v)); first = false }
                            lastX = xi2; mn = v; mx = v
                        } else { mn = min(mn, v); mx = max(mx, v) }
                    }
                    if (!first) path.lineTo(lastX.toFloat(), yOf(a2[k][j1]))
                    drawPath(path, colors[k].copy(alpha = alpha), style = Stroke(width = 2f, pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(6f, 6f)) else null))
                }
            }
            if (showRaw && rawCurves != null) drawCurves(rawCurves, 0.45f, true)
            drawCurves(c, 1f, false)
            // discontinuities / cuts
            for (t in c.cuts) { val x = xOf(t); drawLine(CtColors.Red, Offset(x, 0f), Offset(x, h), 2f) }
            // Position 1 marker at t0
            val xp = xOf(t0)
            drawLine(CtColors.Green, Offset(xp, 0f), Offset(xp, h), 3f)
            // markers
            drawLine(CtColors.Cyan, Offset(xi, 0f), Offset(xi, h), 2f)
            drawLine(CtColors.Cyan, Offset(xo, 0f), Offset(xo, h), 2f)
            // playhead
            val xh = xOf(playheadNs)
            drawLine(CtColors.White, Offset(xh, 0f), Offset(xh, h), 2f)
        }
    }
}

private fun lowerIndex(a: LongArray, t: Long): Int {
    var lo = 0; var hi = a.size - 1
    if (t <= a[0]) return 0
    if (t >= a[hi]) return hi
    while (hi - lo > 1) { val m = (lo + hi) ushr 1; if (a[m] <= t) lo = m else hi = m }
    return lo
}

private val Int.dp4 get() = androidx.compose.ui.unit.Dp(this.toFloat())
