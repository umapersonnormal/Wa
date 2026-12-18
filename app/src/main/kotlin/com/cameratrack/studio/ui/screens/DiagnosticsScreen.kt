package com.cameratrack.studio.ui.screens

import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cameratrack.core.tracking.SampleFlags
import com.cameratrack.studio.core.log.AppLog
import com.cameratrack.studio.ui.components.DataRow
import com.cameratrack.studio.ui.components.Panel
import com.cameratrack.studio.ui.components.SectionTitle
import com.cameratrack.studio.ui.components.SmallButton
import com.cameratrack.studio.ui.theme.CtColors
import com.cameratrack.studio.ui.theme.Mono
import com.cameratrack.studio.ui.viewmodel.CaptureViewModel
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun DiagnosticsScreen(vm: CaptureViewModel) {
    val c = vm.c
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(500); tick++ } }
    val live by vm.live.collectAsState()
    val rec by vm.recorder.collectAsState()
    val export by c.exporter.state.collectAsState()
    var logFilterErrors by remember { mutableStateOf(false) }
    val eng = c.tracking
    val p = eng.pipeline
    @Suppress("UNUSED_EXPRESSION") tick

    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Diagnostics", { vm.back() }) {
            SmallButton("SHARE LOG", {
                val f = AppLog.logFile()
                if (f != null && f.exists()) try { ctx.startActivity(c.exporter.shareIntent(listOf(f))) } catch (t: Throwable) { vm.showMessage("Share failed: ${t.message}") }
                else vm.showMessage("No log file yet")
            })
        }
        Row(Modifier.fillMaxSize().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Panel(Modifier.fillMaxWidth()) {
                    Column {
                        SectionTitle("Tracking")
                        DataRow("Status", live.status.label, CtColors.status(live.status))
                        DataRow("Mode", live.mode.name)
                        DataRow("Confidence", "%.2f".format(live.confidence))
                        DataRow("Position 1", live.position1.name)
                        DataRow("Output rate", "%.1f Hz".format(live.outputRateHz))
                        DataRow("Camera rate", "%.1f fps".format(live.cameraFps))
                        DataRow("Flags", SampleFlags.describe(live.flags).ifEmpty { "-" })
                        if (live.failureReason.isNotEmpty()) DataRow("Failure reason", live.failureReason, CtColors.Yellow)
                        DataRow("IMU/visual disagreement", "%.3f°".format(p.fusion.imuArDisagreementDeg))
                        DataRow("Gyro bias", "%.4f %.4f %.4f".format(p.orientation.biasX, p.orientation.biasY, p.orientation.biasZ))
                        DataRow("Stationary", p.orientation.isStationary.toString())
                        live.lastError?.let { DataRow("Last error", it, CtColors.Red) }
                    }
                }
                Panel(Modifier.fillMaxWidth()) {
                    Column {
                        SectionTitle("ARCore")
                        DataRow("Availability", eng.arcore.availability.label)
                        DataRow("ARCore APK", eng.arcore.arCoreApkVersion)
                        DataRow("Running", eng.arcore.running.toString())
                        DataRow("Camera config", eng.arcore.cameraConfigDescription)
                        val fm = eng.arcore.frameMonitor
                        DataRow("Frames", "${fm.samples}  gaps ${fm.gaps}  dup ${fm.duplicates}")
                        DataRow("Max frame gap", "%.1f ms".format(fm.maxGapNs / 1e6))
                        eng.arcore.intrinsics?.let { DataRow("Intrinsics", "${it.imageWidth}×${it.imageHeight}  hFOV %.1f°".format(it.horizontalFovDeg())) }
                        DataRow("State", eng.arcore.lastTrackingState?.name ?: "-")
                        DataRow("Failure", eng.arcore.lastFailureReason?.name ?: "-")
                        eng.arcore.lastError?.let { DataRow("Error", it, CtColors.Red) }
                    }
                }
                Panel(Modifier.fillMaxWidth()) {
                    Column {
                        SectionTitle("Sensors")
                        eng.sensors.sensors.forEach { s ->
                            DataRow(s.label, if (s.available) "%s (max %.0f Hz)".format(s.name.take(28), s.maxRateHz) else "NOT AVAILABLE", if (s.available) CtColors.White else CtColors.Red)
                        }
                        SectionTitle("Live streams")
                        eng.sensors.liveStats().forEach { st ->
                            DataRow(st.label, "%.0f Hz  n=%d gaps=%d dup=%d nm=%d acc=%d".format(st.rateHz, st.samples, st.gaps, st.duplicates, st.nonMonotonic, st.accuracy))
                        }
                        val om = eng.outputMonitor
                        DataRow("Fused output", "%.1f Hz  n=%d gaps=%d".format(om.rateHz, om.samples, om.gaps))
                    }
                }
                Panel(Modifier.fillMaxWidth()) {
                    Column {
                        SectionTitle("Clocks")
                        DataRow("elapsedRealtimeNanos", SystemClock.elapsedRealtimeNanos().toString())
                        Text(eng.sensors.clockReport() + "\n" + eng.arcore.clockReport(), color = CtColors.Dim, fontSize = 10.sp, fontFamily = Mono)
                    }
                }
                Panel(Modifier.fillMaxWidth()) {
                    Column {
                        SectionTitle("Recorder / export / memory")
                        DataRow("Recorder", rec.state.name)
                        DataRow("Samples", rec.sampleCount.toString())
                        DataRow("Measured rate", "%.1f Hz".format(rec.measuredRateHz))
                        DataRow("Uncertain samples", rec.uncertainSamples.toString())
                        DataRow("Export", export.lastMessage.take(60))
                        val rt = Runtime.getRuntime()
                        DataRow("Heap used / max", "%.0f / %.0f MB".format((rt.totalMemory() - rt.freeMemory()) / 1e6, rt.maxMemory() / 1e6))
                        DataRow("Free storage", "%.0f MB".format(ctx.filesDir.usableSpace / 1e6))
                    }
                }
            }
            Column(Modifier.width(460.dp).fillMaxHeight()) {
                Row {
                    SectionTitle("Log")
                    SmallButton(if (logFilterErrors) "WARN+ERR" else "ALL", { logFilterErrors = !logFilterErrors }, modifier = Modifier.padding(start = 8.dp))
                }
                val fmt = remember { SimpleDateFormat("HH:mm:ss.SSS", Locale.US) }
                val entries = remember(tick, logFilterErrors) {
                    AppLog.snapshot().asReversed().filter { !logFilterErrors || it.level >= AppLog.Level.W }.take(400)
                }
                LazyColumn {
                    items(entries) { e ->
                        val col = when (e.level) { AppLog.Level.E -> CtColors.Red; AppLog.Level.W -> CtColors.Yellow; else -> CtColors.Dim }
                        Text("${fmt.format(Date(e.timeMs))} ${e.level} ${e.tag}: ${e.message}", color = col, fontSize = 10.sp, fontFamily = Mono)
                    }
                }
            }
        }
    }
}
