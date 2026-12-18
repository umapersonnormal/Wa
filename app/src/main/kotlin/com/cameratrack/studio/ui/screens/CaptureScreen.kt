package com.cameratrack.studio.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cameratrack.core.math.TransformUtils
import com.cameratrack.core.tracking.ReferenceFrameManager
import com.cameratrack.core.tracking.SampleFlags
import com.cameratrack.core.tracking.TrackingMode
import com.cameratrack.studio.core.recording.RecorderState
import com.cameratrack.studio.ui.components.ConfidenceBar
import com.cameratrack.studio.ui.components.ControlButton
import com.cameratrack.studio.ui.components.DataRow
import com.cameratrack.studio.ui.components.Panel
import com.cameratrack.studio.ui.components.RecordingDot
import com.cameratrack.studio.ui.components.SectionTitle
import com.cameratrack.studio.ui.components.SmallButton
import com.cameratrack.studio.ui.components.StatusChip
import com.cameratrack.studio.ui.components.ViewPresetBar
import com.cameratrack.studio.ui.components.Viewport
import com.cameratrack.studio.ui.theme.CtColors
import com.cameratrack.studio.ui.theme.Mono
import com.cameratrack.studio.ui.viewmodel.CaptureViewModel
import com.cameratrack.studio.ui.viewmodel.Screen

fun formatDuration(ns: Long): String {
    val totalMs = ns / 1_000_000
    val m = totalMs / 60000
    val s = (totalMs / 1000) % 60
    val ms = totalMs % 1000
    return "%02d:%02d.%03d".format(m, s, ms)
}

@Composable
fun CaptureScreen(vm: CaptureViewModel) {
    val live by vm.live.collectAsState()
    val rec by vm.recorder.collectAsState()
    val settings by vm.settings.collectAsState()
    val project by vm.project.collectAsState()
    val p1Flash by vm.p1Flash.collectAsState()
    val lastStopped by vm.lastStopped.collectAsState()
    var showTrajectory by remember { mutableStateOf(settings.showTrajectory) }
    val recording = rec.state == RecorderState.RECORDING
    val paused = rec.state == RecorderState.PAUSED
    val active = recording || paused

    Column(Modifier.fillMaxSize().background(CtColors.Charcoal)) {
        // ---------------- TOP BAR
        Row(
            Modifier.fillMaxWidth().height(52.dp).background(CtColors.Black).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("CAMERATRACK", color = CtColors.Cyan, fontWeight = FontWeight.Black, fontSize = 18.sp, letterSpacing = 2.sp)
            Text(" STUDIO", color = CtColors.White, fontWeight = FontWeight.Light, fontSize = 18.sp, letterSpacing = 2.sp)
            Spacer(Modifier.width(16.dp))
            SmallButton("PROJECT: ${project?.name ?: "…"}", { vm.navigate(Screen.Projects) }, enabled = !active)
            Spacer(Modifier.weight(1f))
            if (active) {
                RecordingDot(); Spacer(Modifier.width(6.dp))
                Text(if (paused) "PAUSED " else "REC ", color = if (paused) CtColors.Yellow else CtColors.Rec, fontWeight = FontWeight.Bold, fontFamily = Mono)
                Text(formatDuration(rec.elapsedNs), color = CtColors.White, fontFamily = Mono, fontSize = 16.sp)
                Spacer(Modifier.width(12.dp))
            }
            StatusChip(live.status, live.mode.label)
            Spacer(Modifier.width(8.dp))
            SmallButton("CALIBRATE", { vm.navigate(Screen.Calibration) }, enabled = !active)
            Spacer(Modifier.width(4.dp))
            SmallButton("DIAGNOSTICS", { vm.navigate(Screen.Diagnostics) })
            Spacer(Modifier.width(4.dp))
            SmallButton("SETTINGS", { vm.navigate(Screen.Settings) }, enabled = !active)
        }

        Row(Modifier.weight(1f).fillMaxWidth().padding(8.dp)) {
            // ---------------- VIEWPORT
            Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(8.dp)).border(1.dp, CtColors.Stroke, RoundedCornerShape(8.dp))) {
                Viewport(vm.c.liveScene, vm.c.liveOrbit, Modifier.fillMaxSize())
                Column(Modifier.align(Alignment.TopStart).padding(8.dp)) {
                    val p1Text = when (live.position1) {
                        ReferenceFrameManager.State.NOT_SET -> "POSITION 1: NOT SET — hold the phone at the start pose and press RECENTER"
                        ReferenceFrameManager.State.READY -> "POSITION 1: READY"
                        ReferenceFrameManager.State.LOCKED -> "POSITION 1: LOCKED"
                    }
                    val p1Color = if (live.position1 == ReferenceFrameManager.State.NOT_SET) CtColors.Yellow else CtColors.Green
                    Text(p1Text, color = p1Color, fontWeight = FontWeight.Bold, fontSize = 13.sp,
                        modifier = Modifier.background(CtColors.Black.copy(alpha = 0.6f), RoundedCornerShape(4.dp)).padding(6.dp))
                    if (live.mode == TrackingMode.ORIENTATION_ONLY) {
                        Spacer(Modifier.height(4.dp))
                        Text("3DOF MODE: ARCore unavailable – rotation only, position is NOT tracked", color = CtColors.Yellow, fontSize = 12.sp,
                            modifier = Modifier.background(CtColors.Black.copy(alpha = 0.6f), RoundedCornerShape(4.dp)).padding(6.dp))
                    }
                    if (live.flags and SampleFlags.UNCERTAIN != 0 && active) {
                        Spacer(Modifier.height(4.dp))
                        Text("UNCERTAIN INTERVAL – position held, samples flagged", color = CtColors.Yellow, fontSize = 12.sp,
                            modifier = Modifier.background(CtColors.Black.copy(alpha = 0.6f), RoundedCornerShape(4.dp)).padding(6.dp))
                    }
                }
                val flashAge = System.currentTimeMillis() - p1Flash
                if (p1Flash > 0 && flashAge < 2500) {
                    LaunchedEffect(p1Flash) { kotlinx.coroutines.delay(2600); }
                    Text("POSITION 1 ESTABLISHED", color = CtColors.Green, fontSize = 26.sp, fontWeight = FontWeight.Black,
                        modifier = Modifier.align(Alignment.Center).background(CtColors.Black.copy(alpha = 0.7f), RoundedCornerShape(8.dp)).padding(16.dp))
                }
                Box(Modifier.align(Alignment.BottomStart).padding(8.dp)) {
                    ViewPresetBar(vm.c.liveOrbit, vm.c.liveScene, showTrajectory) { showTrajectory = !showTrajectory }
                }
            }
            Spacer(Modifier.width(8.dp))
            // ---------------- DATA PANEL
            Panel(Modifier.width(230.dp).fillMaxHeight()) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    val pose = live.relativePose ?: live.worldPose
                    val pyr = pose?.let { TransformUtils.toPitchYawRoll(it.rotation) }
                    SectionTitle(if (live.relativePose != null) "Relative to Position 1" else "Tracking frame (no Position 1)")
                    val posKnown = live.mode == TrackingMode.VIO_6DOF
                    DataRow("X  (right)", pose?.let { "%+.3f m".format(it.position.x) }?.takeIf { posKnown } ?: "—")
                    DataRow("Y  (up)", pose?.let { "%+.3f m".format(it.position.y) }?.takeIf { posKnown } ?: "—")
                    DataRow("Z  (back)", pose?.let { "%+.3f m".format(it.position.z) }?.takeIf { posKnown } ?: "—")
                    DataRow("Pitch", pyr?.let { "%+.2f°".format(it.pitchDeg) } ?: "—")
                    DataRow("Yaw", pyr?.let { "%+.2f°".format(it.yawDeg) } ?: "—")
                    DataRow("Roll", pyr?.let { "%+.2f°".format(it.rollDeg) } ?: "—")
                    SectionTitle("Tracking quality")
                    DataRow("State", live.status.label, CtColors.status(live.status))
                    ConfidenceBar(live.confidence, live.status)
                    DataRow("Confidence", "%.0f %%".format(live.confidence * 100))
                    if (live.failureReason.isNotEmpty() && live.failureReason != "NONE") DataRow("Reason", live.failureReason, CtColors.Yellow)
                    SectionTitle("Sampling")
                    DataRow("Output rate", "%.1f Hz".format(live.outputRateHz))
                    DataRow("Target", "${settings.targetRateHz} Hz")
                    DataRow("Camera", "%.1f fps".format(live.cameraFps))
                    SectionTitle("Recording")
                    DataRow("State", rec.state.name, if (recording) CtColors.Rec else CtColors.White)
                    DataRow("Duration", formatDuration(rec.elapsedNs))
                    DataRow("Samples", rec.sampleCount.toString())
                    DataRow("Measured", "%.1f Hz".format(rec.measuredRateHz))
                    DataRow("Uncertain", rec.uncertainSamples.toString(), if (rec.uncertainSamples > 0) CtColors.Yellow else CtColors.White)
                }
            }
        }

        // ---------------- BOTTOM CONTROL BAR
        Row(
            Modifier.fillMaxWidth().background(CtColors.Black).padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically
        ) {
            val p1NotSet = live.position1 == ReferenceFrameManager.State.NOT_SET
            ControlButton("◎ RECENTER", vm::recenter, Modifier.weight(1.6f), color = if (p1NotSet) CtColors.Cyan else CtColors.PanelHi,
                textColor = if (p1NotSet) CtColors.Black else CtColors.White, enabled = !active, emphasized = p1NotSet)
            ControlButton("RESET P1", vm::resetPosition1, Modifier.weight(0.9f), enabled = !active && !p1NotSet)
            ControlButton("● REC", vm::record, Modifier.weight(1.1f), color = CtColors.Rec, enabled = !active && !p1NotSet)
            ControlButton(if (paused) "▶ RESUME" else "❚❚ PAUSE", vm::pauseOrResume, Modifier.weight(1.1f), enabled = active,
                color = if (paused) CtColors.Yellow else CtColors.PanelHi, textColor = if (paused) CtColors.Black else CtColors.White)
            ControlButton("■ STOP", vm::stop, Modifier.weight(1f), enabled = active)
            ControlButton("▶ PLAY LAST", vm::playLast, Modifier.weight(1.2f), enabled = !active, color = CtColors.Electric)
        }
    }

    // After STOP: name / SAVE the take, open it, or discard it.
    val stoppedId = lastStopped
    if (stoppedId != null) {
        var name by remember(stoppedId) { mutableStateOf(rec.message?.substringAfter("'")?.substringBefore("'") ?: "") }
        var confirmDiscard by remember(stoppedId) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { vm.lastStopped.value = null },
            title = { Text("Recording saved") },
            text = {
                Column {
                    Text("The take is stored on the device. Rename it if you like.", color = CtColors.Dim)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Session name") }, singleLine = true)
                    if (confirmDiscard) Text("Press DISCARD again to permanently delete this take.", color = CtColors.Red)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (name.isNotBlank()) vm.renameSession(stoppedId, name.trim())
                    vm.lastStopped.value = null
                    vm.navigate(Screen.Session(stoppedId))
                }) { Text("SAVE & OPEN") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        if (!confirmDiscard) confirmDiscard = true else { vm.deleteSession(stoppedId); vm.lastStopped.value = null }
                    }) { Text("DISCARD", color = CtColors.Red) }
                    TextButton(onClick = {
                        if (name.isNotBlank()) vm.renameSession(stoppedId, name.trim())
                        vm.lastStopped.value = null
                    }) { Text("SAVE") }
                }
            }
        )
    }
}
