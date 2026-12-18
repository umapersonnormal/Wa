package com.cameratrack.studio.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cameratrack.studio.ui.components.ControlButton
import com.cameratrack.studio.ui.components.SmallButton
import com.cameratrack.studio.ui.theme.CtColors
import com.cameratrack.studio.ui.viewmodel.CaptureViewModel
import com.cameratrack.studio.ui.viewmodel.Screen
import kotlinx.coroutines.delay

/** Root: dispatches the current screen, shows the camera-permission gate and global messages. */
@Composable
fun AppRoot(vm: CaptureViewModel, permission: String, onRequestPermission: () -> Unit, onOpenAppSettings: () -> Unit) {
    val screen by vm.screen.collectAsState()
    val message by vm.message.collectAsState()
    Box(Modifier.fillMaxSize().background(CtColors.Charcoal)) {
        when (val s = screen) {
            Screen.Capture -> if (permission == "GRANTED") CaptureScreen(vm) else PermissionScreen(vm, permission, onRequestPermission, onOpenAppSettings)
            Screen.Calibration -> CalibrationScreen(vm)
            Screen.Projects -> ProjectsScreen(vm)
            is Screen.Session -> SessionScreen(vm, s.id)
            Screen.Settings -> SettingsScreen(vm)
            Screen.Diagnostics -> DiagnosticsScreen(vm)
        }
        message?.let { m ->
            LaunchedEffect(m) { delay(if (m.length > 60) 6000 else 3500); vm.consumeMessage() }
            Row(
                Modifier.align(Alignment.BottomCenter).padding(bottom = 84.dp).widthIn(max = 720.dp).clip(RoundedCornerShape(8.dp))
                    .background(CtColors.PanelHi).padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(m, color = CtColors.White, fontSize = 14.sp, modifier = Modifier.weight(1f, fill = false))
                Spacer(Modifier.width(12.dp))
                SmallButton("OK", { vm.consumeMessage() })
            }
        }
    }
}

@Composable
private fun PermissionScreen(vm: CaptureViewModel, permission: String, onRequest: () -> Unit, onSettings: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text("CAMERATRACK STUDIO", color = CtColors.Cyan, fontWeight = FontWeight.Bold, fontSize = 22.sp, letterSpacing = 3.sp)
        Spacer(Modifier.padding(8.dp))
        Text("Camera access is required for 6DOF position tracking.", color = CtColors.White, fontSize = 18.sp)
        Spacer(Modifier.padding(4.dp))
        Text(
            "ARCore estimates the phone's position by observing visual features in the camera image combined with the motion sensors. " +
                "No images are stored or transmitted. Without the camera, only orientation (3DOF) from the motion sensors is available and position cannot be measured.",
            color = CtColors.Dim, fontSize = 14.sp, modifier = Modifier.widthIn(max = 640.dp)
        )
        Spacer(Modifier.padding(4.dp))
        Text("This application runs on Google Play Services for AR (ARCore), which is provided by Google LLC and governed by the Google Privacy Policy (policies.google.com/privacy).", color = CtColors.Dim, fontSize = 12.sp, modifier = Modifier.widthIn(max = 640.dp))
        Spacer(Modifier.padding(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (permission == "PERMANENTLY_DENIED") {
                ControlButton("OPEN APP SETTINGS", onSettings, color = CtColors.Electric)
            } else {
                ControlButton("GRANT CAMERA ACCESS", onRequest, color = CtColors.Electric)
            }
            ControlButton("PROJECTS", { vm.navigate(Screen.Projects) })
            ControlButton("DIAGNOSTICS", { vm.navigate(Screen.Diagnostics) })
        }
        if (permission == "PERMANENTLY_DENIED") {
            Spacer(Modifier.padding(6.dp))
            Text("The permission was denied permanently. Enable Camera under Permissions in the app settings.", color = CtColors.Yellow, fontSize = 13.sp)
        }
    }
}

/** Shared header for secondary screens. */
@Composable
fun ScreenHeader(title: String, onBack: () -> Unit, actions: @Composable () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().background(CtColors.Black).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        SmallButton("◀ BACK", onBack)
        Spacer(Modifier.width(14.dp))
        Text(title, color = CtColors.White, fontWeight = FontWeight.Bold, fontSize = 17.sp, modifier = Modifier.weight(1f), maxLines = 1)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) { actions() }
    }
}
