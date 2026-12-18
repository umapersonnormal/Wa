package com.cameratrack.studio.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cameratrack.core.export.CoordinatePreset
import com.cameratrack.core.export.ExportSettings
import com.cameratrack.core.export.ExportUnit
import com.cameratrack.core.processing.FilterMode
import com.cameratrack.core.processing.FilterSettings
import com.cameratrack.studio.BuildConfig
import com.cameratrack.studio.core.recording.RecorderState
import com.cameratrack.studio.core.settings.AppSettings
import com.cameratrack.studio.ui.components.Panel
import com.cameratrack.studio.ui.components.SectionTitle
import com.cameratrack.studio.ui.components.SmallButton
import com.cameratrack.studio.ui.theme.CtColors
import com.cameratrack.studio.ui.viewmodel.CaptureViewModel

@Composable
fun SettingsScreen(vm: CaptureViewModel) {
    val s by vm.settings.collectAsState()
    val rec by vm.recorder.collectAsState()
    val locked = rec.state != RecorderState.IDLE
    val upd: ((AppSettings) -> AppSettings) -> Unit = { f -> vm.c.settings.update(f) }
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Settings", { vm.back() })
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (locked) Text("Capture settings cannot be changed while a recording is active.", color = CtColors.Yellow)
            Panel(Modifier.widthIn(max = 900.dp).fillMaxWidth()) {
                Column {
                    SectionTitle("Capture")
                    Text("Target sample rate", color = CtColors.White, fontSize = 13.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        AppSettings.RATES.forEach { r -> SmallButton("$r Hz", { upd { it.copy(targetRateHz = r) } }, selected = s.targetRateHz == r, enabled = !locked) }
                    }
                    Text(
                        "ARCore delivers visual poses at the camera frame rate (30 or 60 fps depending on the device). Rates above it are only reached with IMU propagation; " +
                            "such samples carry the IMU_PROPAGATED flag. The measured rate is always shown and stored.",
                        color = CtColors.Dim, fontSize = 11.sp
                    )
                    ToggleRow("IMU propagation between camera frames (gyro orientation, flagged)", s.imuPropagation) { v -> if (!locked) upd { it.copy(imuPropagation = v) } }
                    ToggleRow("Prefer 60 fps ARCore camera configuration (applies on next resume)", s.preferCamera60Fps) { v -> if (!locked) upd { it.copy(preferCamera60Fps = v) } }
                    ToggleRow("Magnetometer heading aiding in 3DOF fallback (unreliable indoors)", s.useMagnetometer) { v -> if (!locked) upd { it.copy(useMagnetometer = v) } }
                }
            }
            Panel(Modifier.widthIn(max = 900.dp).fillMaxWidth()) {
                Column {
                    SectionTitle("Viewport")
                    ToggleRow("Show trajectory", s.showTrajectory) { v -> upd { it.copy(showTrajectory = v) } }
                    ToggleRow("Level viewport to gravity (display only; recorded data unchanged)", s.levelViewport) { v -> upd { it.copy(levelViewport = v) } }
                }
            }
            Panel(Modifier.widthIn(max = 900.dp).fillMaxWidth()) {
                Column {
                    SectionTitle("Default export")
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        ExportSettings.FRAME_RATES.forEach { r -> SmallButton("${r.toInt()} fps", { upd { it.copy(defaultExport = it.defaultExport.copy(fps = r)) } }, selected = s.defaultExport.fps == r) }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        ExportUnit.entries.forEach { u -> SmallButton(u.label, { upd { it.copy(defaultExport = it.defaultExport.copy(unit = u)) } }, selected = s.defaultExport.unit == u) }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        CoordinatePreset.entries.filter { it != CoordinatePreset.CUSTOM }.forEach { p ->
                            SmallButton(p.name.replace('_', ' '), { upd { it.copy(defaultExport = it.defaultExport.copy(preset = p)) } }, selected = s.defaultExport.preset == p)
                        }
                    }
                    Text("The timeline frame ticks and frame stepping also use this frame rate.", color = CtColors.Dim, fontSize = 11.sp)
                }
            }
            Panel(Modifier.widthIn(max = 900.dp).fillMaxWidth()) {
                Column {
                    SectionTitle("Default processing when opening a session")
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        FilterMode.entries.forEach { m -> SmallButton(m.name, { upd { it.copy(defaultFilter = FilterSettings.preset(m)) } }, selected = s.defaultFilter.mode == m) }
                    }
                }
            }
            Panel(Modifier.widthIn(max = 900.dp).fillMaxWidth()) {
                Column {
                    SectionTitle("About")
                    Text("CameraTrack Studio ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", color = CtColors.White)
                    Text("6DOF tracking uses Google ARCore (visual-inertial odometry). Recordings are stored only on this device.", color = CtColors.Dim, fontSize = 12.sp)
                    Text("This application runs on Google Play Services for AR (ARCore), which is provided by Google LLC and governed by the Google Privacy Policy (policies.google.com/privacy).", color = CtColors.Dim, fontSize = 12.sp)
                }
            }
        }
    }
}
