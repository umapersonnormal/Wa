package com.cameratrack.studio.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cameratrack.studio.calibration.CalibrationWizard
import com.cameratrack.studio.ui.components.ControlButton
import com.cameratrack.studio.ui.components.Panel
import com.cameratrack.studio.ui.components.SectionTitle
import com.cameratrack.studio.ui.components.StatusChip
import com.cameratrack.studio.ui.components.Viewport
import com.cameratrack.studio.ui.theme.CtColors
import com.cameratrack.studio.ui.theme.Mono
import com.cameratrack.studio.ui.viewmodel.CaptureViewModel
import kotlinx.coroutines.delay

@Composable
fun CalibrationScreen(vm: CaptureViewModel) {
    val wiz = vm.c.calibration
    val st by wiz.state.collectAsState()
    val live by vm.live.collectAsState()
    LaunchedEffect(Unit) {
        wiz.restart()
        while (true) { wiz.update(); delay(100) }
    }
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Calibration", { vm.back() }) { StatusChip(live.status, live.mode.name) }
        Row(Modifier.fillMaxSize().padding(10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.width(420.dp).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                CalibrationWizard.Step.entries.forEach { s ->
                    val done = s.ordinal < st.step.ordinal
                    val cur = s == st.step
                    Text(
                        (if (done) "✓ " else if (cur) "▶ " else "   ") + s.title,
                        color = if (cur) CtColors.Cyan else if (done) CtColors.Green else CtColors.Dim,
                        fontWeight = if (cur) FontWeight.Bold else FontWeight.Normal, fontSize = 14.sp
                    )
                }
                Panel(Modifier.fillMaxWidth()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(st.step.title, color = CtColors.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        Text(st.step.instruction, color = CtColors.White, fontSize = 14.sp)
                        LinearProgressIndicator(progress = { st.progress }, modifier = Modifier.fillMaxWidth().height(6.dp), color = if (st.satisfied) CtColors.Green else CtColors.Cyan, trackColor = CtColors.PanelHi)
                        if (st.detail.isNotEmpty()) Text(st.detail, color = if (st.satisfied) CtColors.Green else CtColors.Yellow, fontSize = 13.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            when (st.step) {
                                CalibrationWizard.Step.CHECK_FOLLOW -> {
                                    ControlButton("IT FOLLOWS", { wiz.next() }, color = CtColors.Green, textColor = CtColors.Black)
                                    ControlButton("RESTART", { wiz.restart() })
                                }
                                CalibrationWizard.Step.RETURN_START -> ControlButton("NEXT", { wiz.next() }, color = CtColors.Electric)
                                CalibrationWizard.Step.RECENTER -> ControlButton("RECENTER", { vm.recenter() }, color = CtColors.Electric, emphasized = true)
                                CalibrationWizard.Step.DONE -> {
                                    ControlButton("GO TO CAPTURE", { vm.home() }, color = CtColors.Green, textColor = CtColors.Black)
                                    ControlButton("RESTART", { wiz.restart() })
                                }
                                else -> ControlButton("NEXT", { wiz.next() }, enabled = st.satisfied, color = CtColors.Electric)
                            }
                        }
                    }
                }
                Panel(Modifier.fillMaxWidth()) {
                    Column {
                        SectionTitle("Good conditions for tracking")
                        Text(
                            "• Even, bright lighting (no strong backlight)\n• Textured surfaces: furniture, posters, objects, edges\n" +
                                "• Avoid plain white walls, glass, mirrors, screens and darkness\n• Avoid fast, shaky motion and covering the camera\n" +
                                "• Static scene: moving people/objects in view reduce accuracy",
                            color = CtColors.Dim, fontSize = 12.sp
                        )
                        SectionTitle("Live sensor state")
                        Text(st.gravityDevice + "\n" + st.gyroBias, color = CtColors.Dim, fontSize = 11.sp, fontFamily = Mono)
                    }
                }
            }
            Box(Modifier.weight(1f).fillMaxHeight()) {
                Viewport(vm.c.liveScene, vm.c.liveOrbit, Modifier.fillMaxSize())
            }
        }
    }
}
