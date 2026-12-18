package com.cameratrack.studio.export

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.cameratrack.core.export.ExportFormat
import com.cameratrack.core.export.ExportManager
import com.cameratrack.core.export.ExportSettings
import com.cameratrack.studio.core.log.AppLog
import com.cameratrack.studio.storage.SessionEntity
import com.cameratrack.studio.storage.SessionRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class ExportState(val busy: Boolean = false, val lastMessage: String = "idle", val lastFiles: List<File> = emptyList())

/** App-side export pipeline: runs the core ExportManager off the main thread and shares results. */
class ExportService(private val context: Context, private val sessions: SessionRepository) {
    private val _state = MutableStateFlow(ExportState())
    val state: StateFlow<ExportState> = _state
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    data class Result(val outputs: List<ExportManager.Output>, val extraFiles: List<File>, val error: String?)

    suspend fun export(session: SessionEntity, settings: ExportSettings, formats: Set<ExportFormat>): Result = withContext(Dispatchers.Default) {
        _state.value = ExportState(true, "Exporting ${session.name}…")
        try {
            val meta = sessions.loadMetadata(session)
            val samples = sessions.loadSamples(session)
            val dir = File(context.filesDir, "exports/${session.id}").apply { mkdirs() }
            val base = session.name.ifBlank { "session" }
            val outs = ExportManager().export(meta, samples, settings, formats, dir, base)
            val extras = dir.listFiles { f -> f.name.endsWith(".frames.csv") }?.toList().orEmpty()
            sessions.saveExportConfig(session.id, json.encodeToString(ExportSettings.serializer(), settings))
            val msg = outs.joinToString("; ") { o ->
                o.format.name + (o.validation?.let { if (it.ok) " (self-check PASS)" else " (self-check FAIL)" } ?: "")
            }
            AppLog.i("Export", "exported ${session.id}: $msg")
            _state.value = ExportState(false, "Exported: $msg", outs.map { it.file } + extras)
            Result(outs, extras, null)
        } catch (t: Throwable) {
            AppLog.e("Export", "export failed", t)
            _state.value = ExportState(false, "Export failed: ${t.message}")
            Result(emptyList(), emptyList(), t.message ?: t.toString())
        }
    }

    fun uriFor(f: File): Uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", f)

    fun shareIntent(files: List<File>): Intent {
        val uris = ArrayList(files.map { uriFor(it) })
        val intent = if (uris.size == 1) Intent(Intent.ACTION_SEND).apply { putExtra(Intent.EXTRA_STREAM, uris[0]) }
        else Intent(Intent.ACTION_SEND_MULTIPLE).apply { putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris) }
        intent.type = "application/octet-stream"
        intent.clipData = ClipData.newRawUri("export", uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return Intent.createChooser(intent, "Share export")
    }

    /** Copies [file] to a user-chosen document (Storage Access Framework, no storage permission). */
    suspend fun saveTo(uri: Uri, file: File) = withContext(Dispatchers.IO) {
        context.contentResolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
            ?: throw IllegalStateException("Cannot open destination")
    }

    /** Zips the native data (session.json + samples.ctrk) of the given sessions (project export). */
    suspend fun zipSessions(name: String, list: List<SessionEntity>): File = withContext(Dispatchers.IO) {
        val dir = File(context.filesDir, "exports").apply { mkdirs() }
        val zip = File(dir, name.replace(Regex("[^A-Za-z0-9._-]"), "_") + ".zip")
        ZipOutputStream(zip.outputStream().buffered()).use { zos ->
            for (s in list) {
                val sd = sessions.dirOf(s)
                sd.listFiles()?.forEach { f ->
                    zos.putNextEntry(ZipEntry("${s.name.replace('/', '_')}_${s.id.take(8)}/${f.name}"))
                    f.inputStream().use { it.copyTo(zos) }
                    zos.closeEntry()
                }
            }
        }
        zip
    }
}
