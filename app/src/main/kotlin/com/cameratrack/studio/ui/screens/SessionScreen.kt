package com.cameratrack.studio.ui.screens

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cameratrack.core.export.CoordinateConverter
import com.cameratrack.core.export.CoordinatePreset
import com.cameratrack.core.export.CustomMapping
import com.cameratrack.core.export.ExportFormat
import com.cameratrack.core.export.ExportSettings
import com.cameratrack.core.export.ExportUnit
import com.cameratrack.core.export.SignedAxis
import com.cameratrack.core.math.TransformUtils
import com.cameratrack.core.playback.InterpolationEngine
import com.cameratrack.core.playback.TimelineController
import com.cameratrack.core.processing.FilterMode
import com.cameratrack.core.processing.FilterSettings
import com.cameratrack.core.tracking.SampleFlags
import com.cameratrack.core.tracking.TrackingStatus
import com.cameratrack.studio.export.ExportService
import com.cameratrack.studio.ui.components.ControlButton
import com.cameratrack.studio.ui.components.DataRow
import com.cameratrack.studio.ui.components.Panel
import com.cameratrack.studio.ui.components.SectionTitle
import com.cameratrack.studio.ui.components.SmallButton
import com.cameratrack.studio.ui.components.ViewPresetBar
import com.cameratrack.studio.ui.components.Viewport
import com.cameratrack.studio.ui.theme.CtColors
import com.cameratrack.studio.ui.theme.Mono
import com.cameratrack.studio.ui.viewmodel.CaptureViewModel
import com.cameratrack.studio.ui.viewmodel.SessionController
import kotlinx.coroutines.launch
import java.io.File

@Composable
fun SessionScreen(vm: CaptureViewModel, sessionId: String) {
    val ctrl = remember(sessionId) { SessionController(vm.c, sessionId).also { it.load() } }
    DisposableEffect(ctrl) { onDispose { ctrl.dispose() } }
    val ui by ctrl.ui.collectAsState()
    val name by ctrl.name.collectAsState()
    val curves by ctrl.curves.collectAsState()
    val rawCurves by ctrl.rawCurves.collectAsState()
    val filter by ctrl.filter.collectAsState()
    val compare by ctrl.compare.collectAsState()
    val settings by vm.settings.collectAsState()
    var showRename by remember { mutableStateOf(false) }
    var showExport by remember { mutableStateOf(false) }
    var showTrajectory by remember { mutableStateOf(true) }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader(name.ifEmpty { "Session" }, { vm.back() }) {
            SmallButton("RENAME", { showRename = true }, enabled = ui.loaded)
            ControlButton("EXPORT", { showExport = true }, color = CtColors.Electric, enabled = ui.loaded)
        }
        if (ui.error != null) {
            Column(Modifier.fillMaxSize().padding(24.dp)) {
                Text("This session could not be opened", color = CtColors.Red, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Text(ui.error!!, color = CtColors.White)
                Text("The data files were not modified.", color = CtColors.Dim)
            }
            return@Column
        }
        if (!ui.loaded) {
            Text("Loading session…", color = CtColors.Dim, modifier = Modifier.padding(24.dp))
            return@Column
        }
        Row(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f).fillMaxHeight()) {
                Viewport(ctrl.scene, ctrl.orbit, Modifier.fillMaxSize())
                Box(Modifier.align(Alignment.TopStart).padding(6.dp)) {
                    ViewPresetBar(ctrl.orbit, ctrl.scene, showTrajectory) { showTrajectory = !showTrajectory }
                }
                Text(
                    "PLAYBACK  " + formatDuration(ui.playheadNs - (ctrl.raw?.startNs ?: 0)) + " / " + formatDuration(ctrl.raw?.durationNs ?: 0) +
                        if (ui.processing) "   processing…" else "",
                    color = CtColors.Cyan, fontFamily = Mono, fontSize = 13.sp,
                    modifier = Modifier.align(Alignment.BottomStart).padding(8.dp)
                )
            }
            Column(Modifier.width(300.dp).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SampleInspector(ctrl, ui.sampleIndex)
                FilterPanel(filter, compare, { ctrl.applyFilter(it) }, { ctrl.setCompare(it) })
                SessionInfo(ctrl)
            }
        }
        // Transport
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically
        ) {
            val playing = ui.state == TimelineController.State.PLAYING
            SmallButton("|◀", { ctrl.seek(ctrl.raw?.startNs ?: 0) })
            SmallButton("◀ SAMPLE", { ctrl.stepSample(-1) })
            SmallButton("◀ FRAME", { ctrl.stepFrame(-1) })
            ControlButton(if (playing) "PAUSE" else "PLAY", { if (playing) ctrl.pause() else ctrl.play() }, color = if (playing) CtColors.PanelHi else CtColors.Green, textColor = if (playing) CtColors.White else CtColors.Black)
            ControlButton("STOP", { ctrl.stop() })
            SmallButton("FRAME ▶", { ctrl.stepFrame(1) })
            SmallButton("SAMPLE ▶", { ctrl.stepSample(1) })
            Spacer(Modifier.width(8.dp))
            TimelineController.SPEEDS.forEach { s ->
                SmallButton(if (s < 1) "${s}x" else "${s.toInt()}x", { ctrl.setSpeed(s) }, selected = ui.speed == s)
            }
            Spacer(Modifier.width(8.dp))
            SmallButton("LOOP", { ctrl.toggleLoop() }, selected = ui.loop)
            SmallButton("IN", { ctrl.markIn() })
            SmallButton("OUT", { ctrl.markOut() })
            SmallButton("CLEAR", { ctrl.clearMarkers() })
        }
        TimelineView(
            curves = curves, rawCurves = rawCurves, showRaw = compare,
            playheadNs = ui.playheadNs, inNs = ui.inNs, outNs = ui.outNs,
            fps = settings.defaultExport.fps, onSeek = { ctrl.seek(it) },
            modifier = Modifier.fillMaxWidth().height(190.dp).padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }

    if (showRename) NameDialog("Rename session", name, "RENAME", { showRename = false }) { ctrl.rename(it) }
    if (showExport) ExportDialog(vm, ctrl, settings.defaultExport, ui.inNs, ui.outNs, filter) { showExport = false }
}

@Composable
private fun SampleInspector(ctrl: SessionController, idx: Int) {
    val t = ctrl.processed ?: ctrl.raw ?: return
    if (idx !in 0 until t.size) return
    Panel(Modifier.fillMaxWidth()) {
        Column {
            SectionTitle("Sample inspector")
            val p = t.position(idx)
            val pyr = TransformUtils.toPitchYawRoll(t.rotation(idx))
            DataRow("Sample", "${idx + 1} / ${t.size}")
            DataRow("Time", "%.4f s".format((t.timeNs[idx] - t.startNs) / 1e9))
            DataRow("X / Y / Z (m)", "%.4f %.4f %.4f".format(p.x, p.y, p.z))
            DataRow("Pitch / Yaw / Roll", "%.2f %.2f %.2f°".format(pyr.pitchDeg, pyr.yawDeg, pyr.rollDeg))
            val q = t.rotation(idx)
            DataRow("Quat x y z w", "%.3f %.3f %.3f %.3f".format(q.x, q.y, q.z, q.w))
            val st = TrackingStatus.fromCode(t.status[idx])
            DataRow("Tracking", st.label, CtColors.status(st))
            DataRow("Confidence", "%.2f".format(t.confidence[idx]))
            val f = t.flags[idx]
            DataRow("Flags", SampleFlags.describe(f).ifEmpty { "-" }, if (f and (SampleFlags.UNCERTAIN or SampleFlags.POSITION_HELD) != 0) CtColors.Yellow else CtColors.White)
        }
    }
}

@Composable
private fun FilterPanel(f: FilterSettings, compare: Boolean, onChange: (FilterSettings) -> Unit, onCompare: (Boolean) -> Unit) {
    Panel(Modifier.fillMaxWidth()) {
        Column {
            SectionTitle("Processing (non-destructive)")
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                FilterMode.entries.forEach { m -> SmallButton(m.name, { onChange(FilterSettings.preset(m)) }, selected = f.mode == m) }
            }
            if (f.mode != FilterMode.RAW) {
                LabeledSlider("Position smoothing", f.positionSmoothingMs, 0.0, 1000.0, "%.0f ms") { onChange(f.copy(positionSmoothingMs = it)) }
                LabeledSlider("Rotation smoothing", f.rotationSmoothingMs, 0.0, 1000.0, "%.0f ms") { onChange(f.copy(rotationSmoothingMs = it)) }
                LabeledSlider("Strength", f.strength, 0.0, 3.0, "%.2f×") { onChange(f.copy(strength = it)) }
                ToggleRow("Jitter reduction (spike removal)", f.jitterReduction) { onChange(f.copy(jitterReduction = it)) }
            }
            ToggleRow("Loop closure (only if the take ended back at Position 1)", f.loopClosure) { onChange(f.copy(loopClosure = it)) }
            ToggleRow("Compare with RAW", compare, onCompare)
            Text("Raw samples are never modified. Position 1, discontinuities and resume cuts are preserved.", color = CtColors.Dim, fontSize = 10.sp)
        }
    }
}

@Composable
private fun SessionInfo(ctrl: SessionController) {
    val m = ctrl.meta ?: return
    Panel(Modifier.fillMaxWidth()) {
        Column {
            SectionTitle("Session")
            DataRow("Samples", m.sampleCount.toString())
            DataRow("Duration", formatDuration(m.durationNs))
            DataRow("Rate", "%.1f Hz (target %d)".format(m.measuredRateHz, m.targetRateHz))
            val s = m.trackingSummary
            val total = s.secondsTracking + s.secondsLimited + s.secondsRelocalizing + s.secondsLost
            if (total > 0) DataRow("Tracking ok", "%.1f %%".format(s.secondsTracking / total * 100))
            DataRow("Orientation-only", "%.1f s".format(s.secondsOrientationOnly))
            DataRow("Uncertain samples", s.uncertainSamples.toString(), if (s.uncertainSamples > 0) CtColors.Yellow else CtColors.White)
            DataRow("Discontinuities", s.discontinuities.toString(), if (s.discontinuities > 0) CtColors.Yellow else CtColors.White)
            DataRow("Tracking losses", s.trackingLosses.toString(), if (s.trackingLosses > 0) CtColors.Yellow else CtColors.White)
            DataRow("Mean confidence", "%.2f".format(s.meanConfidence))
            if (m.recovered) DataRow("Recovered", "yes (after interruption)", CtColors.Yellow)
            m.device?.let { DataRow("Device", it.manufacturer + " " + it.model) }
            if (m.pauses.isNotEmpty()) DataRow("Pauses", m.pauses.size.toString())
        }
    }
}

@Composable
fun LabeledSlider(label: String, value: Double, min: Double, max: Double, fmt: String, onChange: (Double) -> Unit) {
    var local by remember(value) { mutableStateOf(value.toFloat()) }
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, color = CtColors.Dim, fontSize = 12.sp)
            Text(fmt.format(local.toDouble()), color = CtColors.White, fontSize = 12.sp, fontFamily = Mono)
        }
        Slider(
            value = local, onValueChange = { local = it }, onValueChangeFinished = { onChange(local.toDouble()) },
            valueRange = min.toFloat()..max.toFloat(), modifier = Modifier.height(28.dp),
            colors = SliderDefaults.colors(thumbColor = CtColors.Cyan, activeTrackColor = CtColors.Cyan, inactiveTrackColor = CtColors.PanelHi)
        )
    }
}

@Composable
fun ToggleRow(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = CtColors.White, fontSize = 12.sp, modifier = Modifier.weight(1f))
        Switch(checked = value, onCheckedChange = onChange, colors = SwitchDefaults.colors(checkedThumbColor = CtColors.Black, checkedTrackColor = CtColors.Cyan))
    }
}

// ---------------------------------------------------------------------------------------------
// Export
// ---------------------------------------------------------------------------------------------

@Composable
private fun ExportDialog(vm: CaptureViewModel, ctrl: SessionController, base: ExportSettings, inNs: Long, outNs: Long, currentFilter: FilterSettings, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var s by remember { mutableStateOf(base.copy(rangeStartNs = null, rangeEndNs = null)) }
    var formats by remember { mutableStateOf(setOf(ExportFormat.FBX, ExportFormat.BLENDER_PY, ExportFormat.CSV)) }
    var useMarkers by remember { mutableStateOf(false) }
    var applyFilter by remember { mutableStateOf(currentFilter.mode != FilterMode.RAW || currentFilter.loopClosure) }
    var scaleText by remember { mutableStateOf(base.scaleMultiplier.toString()) }
    var fovText by remember { mutableStateOf(base.horizontalFovDeg?.toString() ?: "") }
    var mmdUnitText by remember { mutableStateOf(base.mmdUnitMeters.toString()) }
    var mmdDistText by remember { mutableStateOf(base.mmdTargetDistanceMeters.toString()) }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<ExportService.Result?>(null) }
    var pendingSave by remember { mutableStateOf<File?>(null) }
    val track = ctrl.raw
    val markersSet = track != null && (inNs > track.startNs || outNs < track.endNs)

    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri: Uri? ->
        val f = pendingSave
        if (uri != null && f != null) scope.launch {
            try { vm.c.exporter.saveTo(uri, f); vm.showMessage("Saved ${f.name}") } catch (t: Throwable) { vm.showMessage("Save failed: ${t.message}") }
        }
        pendingSave = null
    }

    val mappingError = remember(s.preset, s.custom) {
        try { CoordinateConverter(s.preset, 1.0, s.custom); null } catch (t: Throwable) { t.message ?: "Invalid mapping" }
    }
    val scale = scaleText.toDoubleOrNull()
    val fov = if (fovText.isBlank()) null else fovText.toDoubleOrNull()
    val mmdUnit = mmdUnitText.toDoubleOrNull()
    val mmdDist = mmdDistText.toDoubleOrNull()
    val vmdOk = ExportFormat.VMD !in formats || (mmdUnit != null && mmdUnit > 0 && mmdDist != null && mmdDist >= 0)
    val valid = formats.isNotEmpty() && mappingError == null && scale != null && scale > 0 && (fovText.isBlank() || (fov != null && fov in 1.0..179.0)) && vmdOk

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = CtColors.Panel,
        title = { Text(if (result == null) "Export session" else "Export result", color = CtColors.White) },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
                val r = result
                if (r == null) {
                    SectionTitle("Formats")
                    ExportFormat.entries.forEach { f ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(f in formats, { formats = if (it) formats + f else formats - f }, colors = CheckboxDefaults.colors(checkedColor = CtColors.Cyan))
                            Text(f.label, color = CtColors.White, fontSize = 13.sp)
                        }
                    }
                    SectionTitle("Frame rate")
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        ExportSettings.FRAME_RATES.forEach { r2 -> SmallButton("${r2.toInt()} fps", { s = s.copy(fps = r2) }, selected = s.fps == r2) }
                    }
                    SectionTitle("Units")
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        ExportUnit.entries.forEach { u -> SmallButton(u.label, { s = s.copy(unit = u) }, selected = s.unit == u) }
                        Spacer(Modifier.width(8.dp))
                        OutlinedTextField(scaleText, { scaleText = it }, label = { Text("Scale ×") }, singleLine = true, modifier = Modifier.width(120.dp), isError = scale == null || scale <= 0)
                    }
                    SectionTitle("Coordinate system")
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        CoordinatePreset.entries.forEach { p -> SmallButton(p.label, { s = s.copy(preset = p) }, selected = s.preset == p) }
                    }
                    if (s.preset == CoordinatePreset.CUSTOM) CustomMappingEditor(s.custom) { s = s.copy(custom = it) }
                    mappingError?.let { Text(it, color = CtColors.Red, fontSize = 12.sp) }
                    if (ExportFormat.VMD in formats) {
                        SectionTitle("VMD / MikuMikuDance camera")
                        Text("MMD uses its own axes (Y up) and always plays at 30 fps: VMD keys are written at 30 fps whatever the frame rate above. Coordinate preset and units do not apply to VMD; Position 1 becomes the MMD origin.", color = CtColors.Dim, fontSize = 11.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(mmdUnitText, { mmdUnitText = it }, label = { Text("Metres per MMD unit") }, singleLine = true, modifier = Modifier.width(190.dp), isError = mmdUnit == null || mmdUnit <= 0)
                            OutlinedTextField(mmdDistText, { mmdDistText = it }, label = { Text("Pivot distance (m)") }, singleLine = true, modifier = Modifier.width(190.dp), isError = mmdDist == null || mmdDist < 0)
                        }
                        Text("0.08 m/unit is the mmd_tools standard (a ~1.6 m model is 20 units tall). Pivot distance 0 puts the MMD camera pivot at the phone; e.g. 3.6 m = MMD's default 45-unit distance. The camera path is identical either way.", color = CtColors.Dim, fontSize = 11.sp)
                        ToggleRow("Level horizon (recommended for MMD: floor stays level)", s.levelHorizon) { s = s.copy(levelHorizon = it) }
                    }
                    SectionTitle("Range")
                    ToggleRow(if (markersSet) "Export only IN–OUT markers (%.2f s)".format((outNs - inNs) / 1e9) else "Export only IN–OUT markers (set IN/OUT on the timeline)", useMarkers && markersSet) { useMarkers = it }
                    ToggleRow("Re-base range start to origin", s.rebaseRangeToOrigin) { s = s.copy(rebaseRangeToOrigin = it) }
                    SectionTitle("Options")
                    ToggleRow("Level horizon (remove initial pitch/roll, keep heading)", s.levelHorizon) { s = s.copy(levelHorizon = it) }
                    ToggleRow("Cubic interpolation between samples (default linear)", s.interpolation == InterpolationEngine.Mode.CUBIC) {
                        s = s.copy(interpolation = if (it) InterpolationEngine.Mode.CUBIC else InterpolationEngine.Mode.LINEAR)
                    }
                    ToggleRow("Apply current processing (${currentFilter.mode.name}${if (currentFilter.loopClosure) " + loop closure" else ""})", applyFilter) { applyFilter = it }
                    OutlinedTextField(fovText, { fovText = it }, label = { Text("Horizontal FOV ° (blank = from ARCore intrinsics)") }, singleLine = true, isError = fovText.isNotBlank() && (fov == null || fov !in 1.0..179.0))
                    Text("Samples are resampled to the export frame rate only in the exported files; recorded data are unchanged. Every export also writes a .frames.csv with the exact exported frames.", color = CtColors.Dim, fontSize = 11.sp)
                } else {
                    if (r.error != null) Text("Export failed: ${r.error}", color = CtColors.Red)
                    r.outputs.forEach { o ->
                        Column(Modifier.padding(vertical = 4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(o.file.name, color = CtColors.White, fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.weight(1f))
                                Text(humanSize(o.file.length()), color = CtColors.Dim, fontSize = 11.sp)
                                Spacer(Modifier.width(6.dp))
                                SmallButton("SAVE AS…", { pendingSave = o.file; saveLauncher.launch(o.file.name) })
                            }
                            o.validation?.let { v ->
                                Text(if (v.ok) "Structural self-check: PASS" else "Structural self-check: FAIL", color = if (v.ok) CtColors.Green else CtColors.Red, fontSize = 12.sp)
                                Text(v.toString(), color = CtColors.Dim, fontSize = 10.sp, fontFamily = Mono)
                            }
                        }
                    }
                    r.extraFiles.forEach { f ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(f.name, color = CtColors.White, fontSize = 12.sp, modifier = Modifier.weight(1f))
                            SmallButton("SAVE AS…", { pendingSave = f; saveLauncher.launch(f.name) })
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (result == null) {
                TextButton(enabled = valid && !busy, onClick = {
                    val settings = s.copy(
                        scaleMultiplier = scale ?: 1.0,
                        horizontalFovDeg = fov,
                        mmdUnitMeters = mmdUnit ?: s.mmdUnitMeters,
                        mmdTargetDistanceMeters = mmdDist ?: s.mmdTargetDistanceMeters,
                        rangeStartNs = if (useMarkers && markersSet) inNs else null,
                        rangeEndNs = if (useMarkers && markersSet) outNs else null,
                        filter = if (applyFilter) currentFilter else FilterSettings()
                    )
                    busy = true
                    scope.launch {
                        val r = ctrl.export(settings, formats)
                        vm.c.settings.update { it.copy(defaultExport = settings.copy(rangeStartNs = null, rangeEndNs = null)) }
                        result = r
                        busy = false
                    }
                }) { Text(if (busy) "EXPORTING…" else "EXPORT", color = CtColors.Cyan) }
            } else {
                val r = result!!
                val files = r.outputs.map { it.file } + r.extraFiles
                TextButton(enabled = files.isNotEmpty(), onClick = { share(ctx, vm, files) }) { Text("SHARE ALL", color = CtColors.Cyan) }
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("CLOSE", color = CtColors.Dim) } }
    )
}

private fun share(ctx: Context, vm: CaptureViewModel, files: List<File>) {
    try { ctx.startActivity(vm.c.exporter.shareIntent(files)) } catch (t: Throwable) { vm.showMessage("Share failed: ${t.message}") }
}

private fun humanSize(b: Long) = when {
    b > 1_000_000 -> "%.1f MB".format(b / 1e6)
    b > 1_000 -> "%.1f KB".format(b / 1e3)
    else -> "$b B"
}

@Composable
private fun CustomMappingEditor(m: CustomMapping, onChange: (CustomMapping) -> Unit) {
    val axes = listOf(0, 1, 2).flatMap { a -> listOf(SignedAxis(a, 1), SignedAxis(a, -1)) }
    @Composable
    fun row(label: String, v: SignedAxis, set: (SignedAxis) -> Unit) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(label, color = CtColors.Dim, fontSize = 11.sp, modifier = Modifier.width(110.dp))
            axes.forEach { a -> SmallButton(a.toString(), { set(a) }, selected = a == v) }
        }
    }
    Column(Modifier.background(CtColors.Black).padding(6.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text("Output axis = signed recording axis (recording: +X right, +Y up, −Z forward at Position 1)", color = CtColors.Dim, fontSize = 10.sp)
        row("Output X =", m.outX) { onChange(m.copy(outX = it)) }
        row("Output Y =", m.outY) { onChange(m.copy(outY = it)) }
        row("Output Z =", m.outZ) { onChange(m.copy(outZ = it)) }
        row("Camera looks", m.cameraLook) { onChange(m.copy(cameraLook = it)) }
        row("Camera up", m.cameraUp) { onChange(m.copy(cameraUp = it)) }
        Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Euler order", color = CtColors.Dim, fontSize = 11.sp, modifier = Modifier.width(110.dp))
            com.cameratrack.core.math.EulerOrder.entries.forEach { o -> SmallButton(o.name, { onChange(m.copy(eulerOrder = o)) }, selected = m.eulerOrder == o) }
        }
    }
}
