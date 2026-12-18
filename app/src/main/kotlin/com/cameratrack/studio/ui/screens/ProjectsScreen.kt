package com.cameratrack.studio.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cameratrack.studio.core.log.AppLog
import com.cameratrack.studio.core.recording.RecorderState
import com.cameratrack.studio.storage.ProjectEntity
import com.cameratrack.studio.storage.SessionEntity
import com.cameratrack.studio.storage.SessionStatus
import com.cameratrack.studio.ui.components.SectionTitle
import com.cameratrack.studio.ui.components.SmallButton
import com.cameratrack.studio.ui.theme.CtColors
import com.cameratrack.studio.ui.theme.Mono
import com.cameratrack.studio.ui.viewmodel.CaptureViewModel
import com.cameratrack.studio.ui.viewmodel.Screen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private sealed class ProjDialog {
    data object NewProject : ProjDialog()
    data class RenameProject(val p: ProjectEntity) : ProjDialog()
    data class DeleteProject(val p: ProjectEntity, val sessionCount: Int) : ProjDialog()
    data class RenameSession(val s: SessionEntity) : ProjDialog()
    data class DeleteSession(val s: SessionEntity) : ProjDialog()
}

private val dateFmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)

@Composable
fun ProjectsScreen(vm: CaptureViewModel) {
    val c = vm.c
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val projects by remember { c.projects.observe() }.collectAsState(initial = emptyList())
    val settings by vm.settings.collectAsState()
    val rec by vm.recorder.collectAsState()
    val recording = rec.state != RecorderState.IDLE
    val selectedId = projects.firstOrNull { it.id == settings.projectId }?.id ?: projects.firstOrNull()?.id
    val sessions by remember(selectedId) { selectedId?.let { c.sessions.observe(it) } ?: emptyFlow() }.collectAsState(initial = emptyList())
    var dialog by remember { mutableStateOf<ProjDialog?>(null) }
    var busy by remember { mutableStateOf(false) }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && selectedId != null) scope.launch {
            busy = true
            try {
                val text = withContext(Dispatchers.IO) {
                    ctx.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() } ?: throw IllegalStateException("Cannot read file")
                }
                c.sessions.importJson(selectedId, text)
                vm.showMessage("Session imported")
            } catch (t: Throwable) {
                AppLog.e("Projects", "import failed", t)
                vm.showMessage("Import failed: ${t.message}")
            } finally { busy = false }
        }
    }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Projects & Sessions", { vm.back() }) {
            if (busy) Text("Working…", color = CtColors.Yellow, fontSize = 12.sp)
            SmallButton("NEW PROJECT", { dialog = ProjDialog.NewProject })
            SmallButton("IMPORT JSON", { importLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) }, enabled = selectedId != null && !busy)
        }
        Row(Modifier.fillMaxSize().padding(10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            // Projects column
            Column(Modifier.width(300.dp).fillMaxHeight()) {
                SectionTitle("Projects")
                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(projects, key = { it.id }) { p ->
                        val sel = p.id == selectedId
                        Column(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                                .background(if (sel) CtColors.Cyan.copy(alpha = 0.10f) else CtColors.Panel)
                                .border(1.dp, if (sel) CtColors.Cyan else CtColors.Stroke, RoundedCornerShape(8.dp))
                                .clickable(enabled = !recording) { c.settings.update { it.copy(projectId = p.id) } }
                                .padding(10.dp)
                        ) {
                            Text(p.name, color = CtColors.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                            Text("updated " + dateFmt.format(Date(p.updatedEpochMs)), color = CtColors.Dim, fontSize = 11.sp)
                            if (sel) Text("ACTIVE – new recordings are saved here", color = CtColors.Cyan, fontSize = 11.sp)
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(top = 6.dp)) {
                                SmallButton("RENAME", { dialog = ProjDialog.RenameProject(p) })
                                SmallButton("EXPORT ZIP", {
                                    scope.launch {
                                        busy = true
                                        try {
                                            val list = c.sessions.forProject(p.id)
                                            if (list.isEmpty()) vm.showMessage("Project has no sessions")
                                            else {
                                                val zip = c.exporter.zipSessions(p.name, list)
                                                ctx.startActivity(c.exporter.shareIntent(listOf(zip)))
                                            }
                                        } catch (t: Throwable) {
                                            vm.showMessage("Project export failed: ${t.message}")
                                        } finally { busy = false }
                                    }
                                }, enabled = !busy)
                                SmallButton("DELETE", {
                                    scope.launch { dialog = ProjDialog.DeleteProject(p, c.sessions.forProject(p.id).size) }
                                }, enabled = !recording && projects.size > 1)
                            }
                        }
                    }
                }
            }
            // Sessions column
            Column(Modifier.weight(1f).fillMaxHeight()) {
                SectionTitle("Sessions (${sessions.size})")
                if (sessions.isEmpty()) Text("No recordings in this project yet. Return to capture, set POSITION 1 with RECENTER and press REC.", color = CtColors.Dim, fontSize = 13.sp)
                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(sessions, key = { it.id }) { s ->
                        val isActive = rec.sessionId == s.id && recording
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(CtColors.Panel)
                                .border(1.dp, CtColors.Stroke, RoundedCornerShape(8.dp))
                                .clickable(enabled = !isActive) { vm.navigate(Screen.Session(s.id)) }
                                .padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(s.name, color = CtColors.White, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1)
                                Text(
                                    "%s  •  %s  •  %d samples  •  %.1f Hz (target %d)".format(
                                        dateFmt.format(Date(s.createdEpochMs)), formatDuration(s.durationNs), s.sampleCount, s.measuredRateHz, s.targetRateHz
                                    ),
                                    color = CtColors.Dim, fontSize = 11.sp, fontFamily = Mono
                                )
                                val statusColor = when (s.status) {
                                    SessionStatus.COMPLETE, SessionStatus.IMPORTED -> CtColors.Green
                                    SessionStatus.RECOVERED -> CtColors.Yellow
                                    else -> CtColors.Blue
                                }
                                Text(
                                    (if (isActive) "RECORDING NOW" else s.status) + if (s.status == SessionStatus.RECOVERED) " – recovered after interruption; data up to the last checkpoint" else "",
                                    color = statusColor, fontSize = 11.sp
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                SmallButton("OPEN", { vm.navigate(Screen.Session(s.id)) }, enabled = !isActive)
                                SmallButton("RENAME", { dialog = ProjDialog.RenameSession(s) })
                                SmallButton("DUPLICATE", {
                                    scope.launch {
                                        val id = c.sessions.duplicate(s.id)
                                        vm.showMessage(if (id != null) "Session duplicated" else "Duplicate failed")
                                    }
                                }, enabled = !isActive)
                                SmallButton("DELETE", { dialog = ProjDialog.DeleteSession(s) }, enabled = !isActive)
                            }
                        }
                    }
                }
            }
        }
    }

    when (val d = dialog) {
        null -> {}
        ProjDialog.NewProject -> NameDialog("New project", "", "CREATE", { dialog = null }) { n ->
            scope.launch {
                val id = c.projects.create(n)
                c.settings.update { it.copy(projectId = id) }
            }
        }
        is ProjDialog.RenameProject -> NameDialog("Rename project", d.p.name, "RENAME", { dialog = null }) { n -> scope.launch { c.projects.rename(d.p.id, n) } }
        is ProjDialog.RenameSession -> NameDialog("Rename session", d.s.name, "RENAME", { dialog = null }) { n -> scope.launch { c.sessions.rename(d.s.id, n) } }
        is ProjDialog.DeleteSession -> ConfirmDialog(
            "Delete session?",
            "\"${d.s.name}\" and its recorded samples will be permanently deleted. This cannot be undone.",
            { dialog = null }
        ) { scope.launch { c.sessions.delete(d.s.id); vm.showMessage("Session deleted") } }
        is ProjDialog.DeleteProject -> ConfirmDialog(
            "Delete project?",
            "\"${d.p.name}\" and its ${d.sessionCount} session(s) will be permanently deleted. This cannot be undone.",
            { dialog = null }
        ) {
            scope.launch {
                for (s in c.sessions.forProject(d.p.id)) c.sessions.delete(s.id)
                c.sessions.deleteProjectFiles(d.p.id)
                c.projects.delete(d.p.id)
                val pid = c.projects.ensureDefault(0)
                c.settings.update { it.copy(projectId = pid) }
                vm.showMessage("Project deleted")
            }
        }
    }
}

@Composable
fun NameDialog(title: String, initial: String, confirm: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CtColors.Panel,
        title = { Text(title, color = CtColors.White) },
        text = { OutlinedTextField(value = name, onValueChange = { name = it.take(120) }, singleLine = true, label = { Text("Name") }) },
        confirmButton = { TextButton(onClick = { if (name.isNotBlank()) { onConfirm(name.trim()); onDismiss() } }, enabled = name.isNotBlank()) { Text(confirm, color = CtColors.Cyan) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("CANCEL", color = CtColors.Dim) } }
    )
}

@Composable
fun ConfirmDialog(title: String, text: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CtColors.Panel,
        title = { Text(title, color = CtColors.White) },
        text = { Text(text, color = CtColors.Dim) },
        confirmButton = { TextButton(onClick = { onConfirm(); onDismiss() }) { Text("DELETE", color = CtColors.Red) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("CANCEL", color = CtColors.Dim) } }
    )
}
