package com.cameratrack.studio.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.cameratrack.core.tracking.TrackingStatus
import com.cameratrack.studio.rendering.OrbitCamera
import com.cameratrack.studio.rendering.ViewportScene
import com.cameratrack.studio.rendering.ViewportView
import com.cameratrack.studio.ui.theme.CtColors
import com.cameratrack.studio.ui.theme.Mono

/** Tracking indicator: colour AND text (colour is never the only cue). */
@Composable
fun StatusChip(status: TrackingStatus, extra: String = "") {
    val c = CtColors.status(status)
    Row(
        Modifier.clip(RoundedCornerShape(6.dp)).background(c.copy(alpha = 0.15f)).border(1.dp, c, RoundedCornerShape(6.dp))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(c))
        Spacer(Modifier.width(8.dp))
        Text(status.label, color = c, fontWeight = FontWeight.Bold, fontSize = 13.sp, fontFamily = Mono)
        if (extra.isNotEmpty()) {
            Spacer(Modifier.width(6.dp))
            Text(extra, color = CtColors.Dim, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun ControlButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color = CtColors.PanelHi,
    textColor: Color = CtColors.White,
    enabled: Boolean = true,
    emphasized: Boolean = false
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(if (emphasized) 56.dp else 48.dp),
        shape = RoundedCornerShape(8.dp),
        colors = ButtonDefaults.buttonColors(containerColor = color, contentColor = textColor, disabledContainerColor = CtColors.Panel, disabledContentColor = CtColors.Dim),
        border = if (emphasized) BorderStroke(2.dp, CtColors.Cyan) else null
    ) {
        Text(label, fontWeight = FontWeight.Bold, fontSize = if (emphasized) 17.sp else 14.sp, letterSpacing = 1.sp, maxLines = 1)
    }
}

@Composable
fun SmallButton(label: String, onClick: () -> Unit, selected: Boolean = false, enabled: Boolean = true, modifier: Modifier = Modifier) {
    OutlinedButton(
        onClick = onClick, enabled = enabled, modifier = modifier.height(34.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 0.dp),
        shape = RoundedCornerShape(6.dp),
        border = BorderStroke(1.dp, if (selected) CtColors.Cyan else CtColors.Stroke),
        colors = ButtonDefaults.outlinedButtonColors(containerColor = if (selected) CtColors.Cyan.copy(alpha = 0.15f) else Color.Transparent,
            contentColor = if (selected) CtColors.Cyan else CtColors.White)
    ) { Text(label, fontSize = 12.sp, maxLines = 1) }
}

@Composable
fun Panel(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(modifier.clip(RoundedCornerShape(8.dp)).background(CtColors.Panel).border(1.dp, CtColors.Stroke, RoundedCornerShape(8.dp)).padding(10.dp)) {
        content()
    }
}

@Composable
fun DataRow(label: String, value: String, valueColor: Color = CtColors.White) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = CtColors.Dim, fontSize = 12.sp)
        Text(value, color = valueColor, fontSize = 13.sp, fontFamily = Mono, fontWeight = FontWeight.Medium)
    }
}

@Composable
fun SectionTitle(text: String) {
    Text(text.uppercase(), color = CtColors.Cyan, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp, modifier = Modifier.padding(top = 6.dp, bottom = 2.dp))
}

@Composable
fun ConfidenceBar(value: Double, status: TrackingStatus) {
    LinearProgressIndicator(
        progress = { value.toFloat().coerceIn(0f, 1f) },
        modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
        color = CtColors.status(status), trackColor = CtColors.PanelHi
    )
}

/** Hosts the OpenGL viewport inside Compose; follows the lifecycle (GL thread paused in background). */
@Composable
fun Viewport(scene: ViewportScene, orbit: OrbitCamera, modifier: Modifier = Modifier) {
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val viewRef = androidx.compose.runtime.remember { arrayOfNulls<ViewportView>(1) }
    androidx.compose.runtime.DisposableEffect(owner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            when (e) {
                androidx.lifecycle.Lifecycle.Event.ON_RESUME -> viewRef[0]?.onResume()
                androidx.lifecycle.Lifecycle.Event.ON_PAUSE -> viewRef[0]?.onPause()
                else -> {}
            }
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    AndroidView(
        factory = { ctx -> ViewportView(ctx, scene, orbit).also { viewRef[0] = it } },
        modifier = modifier,
        onRelease = { it.onPause(); viewRef[0] = null }
    )
}

@Composable
fun ViewPresetBar(orbit: OrbitCamera, scene: ViewportScene, showTrajectory: Boolean, onToggleTrajectory: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        SmallButton("PERSP", { orbit.preset(OrbitCamera.Preset.PERSPECTIVE) })
        SmallButton("TOP", { orbit.preset(OrbitCamera.Preset.TOP) })
        SmallButton("FRONT", { orbit.preset(OrbitCamera.Preset.FRONT) })
        SmallButton("SIDE", { orbit.preset(OrbitCamera.Preset.SIDE) })
        SmallButton("FOLLOW", { orbit.follow = !orbit.follow }, selected = orbit.follow)
        SmallButton("RESET VIEW", { orbit.reset(); orbit.follow = false })
        SmallButton("PATH", { onToggleTrajectory(); scene.showTrajectory = !showTrajectory }, selected = showTrajectory)
    }
}

@Composable
fun RowScope.Weighted(weight: Float, content: @Composable () -> Unit) {
    Box(Modifier.weight(weight)) { content() }
}

@Composable
fun RecordingDot() {
    Box(Modifier.size(12.dp).clip(CircleShape).background(CtColors.Rec))
}

@Composable
fun KeyValueBlock(pairs: List<Pair<String, String>>) {
    Column { pairs.forEach { (k, v) -> DataRow(k, v) } }
}

fun Modifier.clickableNoRipple(onClick: () -> Unit) = this.clickable(onClick = onClick)
