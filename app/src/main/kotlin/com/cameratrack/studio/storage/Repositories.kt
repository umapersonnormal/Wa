package com.cameratrack.studio.storage

import android.content.Context
import com.cameratrack.core.export.JSONExporter
import com.cameratrack.core.recording.MotionFileFormat
import com.cameratrack.core.recording.MotionFileWriter
import com.cameratrack.core.recording.MotionSample
import com.cameratrack.core.recording.SessionMetadata
import com.cameratrack.core.recording.SessionStats
import com.cameratrack.studio.core.log.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

class ProjectRepository(private val db: AppDatabase) {
    fun observe(): Flow<List<ProjectEntity>> = db.projects().observeAll()

    suspend fun all() = db.projects().all()
    suspend fun get(id: Long) = db.projects().get(id)

    suspend fun create(name: String): Long {
        val now = System.currentTimeMillis()
        return db.projects().insert(ProjectEntity(name = name.ifBlank { "Untitled project" }, createdEpochMs = now, updatedEpochMs = now))
    }

    suspend fun rename(id: Long, name: String) {
        val p = db.projects().get(id) ?: return
        db.projects().update(p.copy(name = name, updatedEpochMs = System.currentTimeMillis()))
    }

    suspend fun touch(id: Long) {
        val p = db.projects().get(id) ?: return
        db.projects().update(p.copy(updatedEpochMs = System.currentTimeMillis()))
    }

    /** Deletes a project row (callers must delete its sessions first). */
    suspend fun delete(id: Long) = db.projects().delete(id)

    /** Ensures at least one project exists and returns a valid project id. */
    suspend fun ensureDefault(preferred: Long): Long {
        if (preferred != 0L && db.projects().get(preferred) != null) return preferred
        return db.projects().all().firstOrNull()?.id ?: create("My First Project")
    }
}

/**
 * Session storage. Layout: filesDir/projects/<projectId>/sessions/<sessionId>/
 *   samples.ctrk  – binary samples (append-only, checkpointed)
 *   session.json  – versioned metadata sidecar
 * Every operation touches only the directory of the session it targets.
 */
class SessionRepository(private val context: Context, private val db: AppDatabase) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun observe(projectId: Long): Flow<List<SessionEntity>> = db.sessions().observeForProject(projectId)
    suspend fun get(id: String) = db.sessions().get(id)
    suspend fun forProject(projectId: Long) = db.sessions().forProject(projectId)
    suspend fun latest() = db.sessions().latest()

    fun dirOf(s: SessionEntity) = File(context.filesDir, s.directory)
    fun samplesFile(s: SessionEntity) = File(dirOf(s), SAMPLES)
    fun metaFile(s: SessionEntity) = File(dirOf(s), META)

    /** Creates a session directory + DB row in RECORDING state; returns the entity. */
    suspend fun create(projectId: Long, meta: SessionMetadata): SessionEntity = withContext(Dispatchers.IO) {
        val rel = "projects/$projectId/sessions/${meta.sessionId}"
        val dir = File(context.filesDir, rel)
        check(dir.mkdirs() || dir.isDirectory) { "Cannot create $dir" }
        File(dir, META).writeText(meta.toJson())
        val e = entityFrom(projectId, meta, SessionStatus.RECORDING, rel)
        db.sessions().insert(e)
        e
    }

    private fun entityFrom(projectId: Long, meta: SessionMetadata, status: String, rel: String) = SessionEntity(
        id = meta.sessionId, projectId = projectId, name = meta.name, createdEpochMs = meta.createdEpochMs,
        durationNs = meta.durationNs, sampleCount = meta.sampleCount, measuredRateHz = meta.measuredRateHz,
        targetRateHz = meta.targetRateHz, status = status, directory = rel, formatVersion = meta.formatVersion,
        trackingSummary = json.encodeToString(com.cameratrack.core.recording.TrackingSummaryDto.serializer(), meta.trackingSummary),
        initialReference = meta.initialReference?.let { json.encodeToString(com.cameratrack.core.recording.InitialReferenceDto.serializer(), it) } ?: "",
        exportConfig = "",
        deviceInfo = meta.device?.let { json.encodeToString(com.cameratrack.core.recording.DeviceInfoDto.serializer(), it) } ?: ""
    )

    /** Atomically rewrites session.json and updates the DB row. */
    suspend fun saveMetadata(id: String, meta: SessionMetadata, status: String) = withContext(Dispatchers.IO) {
        val e = db.sessions().get(id) ?: return@withContext
        val f = metaFile(e)
        val tmp = File(f.parentFile, "$META.tmp")
        tmp.writeText(meta.toJson())
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        db.sessions().update(entityFrom(e.projectId, meta, status, e.directory).copy(exportConfig = e.exportConfig))
    }

    suspend fun setStatus(id: String, status: String) {
        val e = db.sessions().get(id) ?: return
        db.sessions().update(e.copy(status = status))
    }

    suspend fun saveExportConfig(id: String, config: String) {
        val e = db.sessions().get(id) ?: return
        db.sessions().update(e.copy(exportConfig = config))
    }

    suspend fun loadMetadata(e: SessionEntity): SessionMetadata = withContext(Dispatchers.IO) {
        SessionMetadata.fromJson(metaFile(e).readText())
    }

    suspend fun loadSamples(e: SessionEntity): List<MotionSample> = withContext(Dispatchers.IO) {
        val f = samplesFile(e)
        if (!f.exists()) emptyList() else MotionFileFormat.readAll(f).samples
    }

    suspend fun rename(id: String, name: String) = withContext(Dispatchers.IO) {
        val e = db.sessions().get(id) ?: return@withContext
        val meta = loadMetadata(e).copy(name = name)
        saveMetadata(id, meta, e.status)
    }

    suspend fun duplicate(id: String, targetProjectId: Long? = null): String? = withContext(Dispatchers.IO) {
        val e = db.sessions().get(id) ?: return@withContext null
        val newId = UUID.randomUUID().toString()
        val pid = targetProjectId ?: e.projectId
        val rel = "projects/$pid/sessions/$newId"
        val dst = File(context.filesDir, rel)
        dirOf(e).copyRecursively(dst, overwrite = false)
        val meta = SessionMetadata.fromJson(File(dst, META).readText()).copy(sessionId = newId, name = if (targetProjectId == null) "${e.name} (copy)" else e.name)
        File(dst, META).writeText(meta.toJson())
        db.sessions().insert(e.copy(id = newId, projectId = pid, name = meta.name, directory = rel))
        newId
    }

    suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        val e = db.sessions().get(id) ?: return@withContext
        db.sessions().delete(id)
        dirOf(e).deleteRecursively()
        AppLog.i(TAG, "Deleted session $id")
    }

    suspend fun deleteProjectFiles(projectId: Long) = withContext(Dispatchers.IO) {
        File(context.filesDir, "projects/$projectId").deleteRecursively()
    }

    /** Imports a CameraTrack Studio JSON export as a new session. */
    suspend fun importJson(projectId: Long, text: String): String = withContext(Dispatchers.IO) {
        val (meta0, samples) = JSONExporter.parse(text)
        require(samples.isNotEmpty()) { "The file contains no samples" }
        val newId = UUID.randomUUID().toString()
        val stats = SessionStats.of(samples)
        val meta = meta0.copy(sessionId = newId, name = meta0.name + " (imported)", sampleCount = stats.sampleCount,
            durationNs = stats.durationNs, measuredRateHz = stats.measuredRateHz, trackingSummary = stats.summary())
        val e = create(projectId, meta)
        MotionFileWriter(samplesFile(e), meta.createdEpochMs).use { w -> samples.forEach { w.append(it) } }
        saveMetadata(newId, meta, SessionStatus.IMPORTED)
        newId
    }

    /**
     * Recovers sessions left in RECORDING/PAUSED state by a crash or process death: removes any
     * partially written trailing record, recomputes statistics from the durable samples and marks
     * the session RECOVERED. Never deletes data. [activeSessionId] is skipped.
     */
    suspend fun recoverUnfinished(activeSessionId: String?): List<String> = withContext(Dispatchers.IO) {
        val recovered = ArrayList<String>()
        for (e in db.sessions().unfinished()) {
            if (e.id == activeSessionId) continue
            try {
                val f = samplesFile(e)
                val meta0 = runCatching { loadMetadata(e) }.getOrNull()
                if (!f.exists() || f.length() < MotionFileFormat.HEADER_SIZE) {
                    AppLog.w(TAG, "Session ${e.id} has no sample data; marking INTERRUPTED")
                    db.sessions().update(e.copy(status = SessionStatus.INTERRUPTED, sampleCount = 0))
                    continue
                }
                MotionFileFormat.repair(f)
                val samples = MotionFileFormat.readAll(f).samples
                val stats = SessionStats.of(samples)
                val meta = (meta0 ?: SessionMetadata(sessionId = e.id, name = e.name, createdEpochMs = e.createdEpochMs,
                    targetRateHz = e.targetRateHz, imuPropagation = true)).copy(
                    sampleCount = stats.sampleCount, durationNs = stats.durationNs, measuredRateHz = stats.measuredRateHz,
                    trackingSummary = stats.summary(), recovered = true,
                    notes = (meta0?.notes ?: "") + " Recovered after interruption; samples up to the last checkpoint were kept."
                )
                saveMetadata(e.id, meta, SessionStatus.RECOVERED)
                recovered.add(e.id)
                AppLog.i(TAG, "Recovered session ${e.id}: ${samples.size} samples")
            } catch (t: Throwable) {
                AppLog.e(TAG, "Recovery failed for ${e.id}", t)
            }
        }
        recovered
    }

    companion object {
        const val SAMPLES = "samples.ctrk"
        const val META = "session.json"
        private const val TAG = "SessionRepo"
    }
}
