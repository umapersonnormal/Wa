package com.cameratrack.studio.storage

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "projects")
data class ProjectEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val createdEpochMs: Long,
    val updatedEpochMs: Long
)

/** Session lifecycle status stored in the database. */
object SessionStatus {
    const val RECORDING = "RECORDING"
    const val PAUSED = "PAUSED"
    /** Recording interrupted (app backgrounded/killed); data up to the last checkpoint is safe. */
    const val INTERRUPTED = "INTERRUPTED"
    const val COMPLETE = "COMPLETE"
    const val RECOVERED = "RECOVERED"
    const val IMPORTED = "IMPORTED"
}

@Entity(
    tableName = "sessions",
    foreignKeys = [ForeignKey(entity = ProjectEntity::class, parentColumns = ["id"], childColumns = ["projectId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("projectId")]
)
data class SessionEntity(
    @PrimaryKey val id: String,
    val projectId: Long,
    val name: String,
    val createdEpochMs: Long,
    val durationNs: Long,
    val sampleCount: Long,
    val measuredRateHz: Double,
    val targetRateHz: Int,
    val status: String,
    /** Session directory relative to filesDir. */
    val directory: String,
    val formatVersion: Int,
    val trackingSummary: String,
    val initialReference: String,
    val exportConfig: String,
    val deviceInfo: String
)

@Dao
interface ProjectDao {
    @Query("SELECT * FROM projects ORDER BY updatedEpochMs DESC")
    fun observeAll(): Flow<List<ProjectEntity>>

    @Query("SELECT * FROM projects ORDER BY updatedEpochMs DESC")
    suspend fun all(): List<ProjectEntity>

    @Query("SELECT * FROM projects WHERE id = :id")
    suspend fun get(id: Long): ProjectEntity?

    @Insert
    suspend fun insert(p: ProjectEntity): Long

    @Update
    suspend fun update(p: ProjectEntity)

    @Query("DELETE FROM projects WHERE id = :id")
    suspend fun delete(id: Long)
}

@Dao
interface SessionDao {
    @Query("SELECT * FROM sessions WHERE projectId = :projectId ORDER BY createdEpochMs DESC")
    fun observeForProject(projectId: Long): Flow<List<SessionEntity>>

    @Query("SELECT * FROM sessions WHERE projectId = :projectId ORDER BY createdEpochMs DESC")
    suspend fun forProject(projectId: Long): List<SessionEntity>

    @Query("SELECT * FROM sessions WHERE id = :id")
    suspend fun get(id: String): SessionEntity?

    @Query("SELECT * FROM sessions WHERE status IN ('RECORDING','PAUSED')")
    suspend fun unfinished(): List<SessionEntity>

    @Query("SELECT * FROM sessions ORDER BY createdEpochMs DESC LIMIT 1")
    suspend fun latest(): SessionEntity?

    @Insert
    suspend fun insert(s: SessionEntity)

    @Update
    suspend fun update(s: SessionEntity)

    @Query("DELETE FROM sessions WHERE id = :id")
    suspend fun delete(id: String)
}

/**
 * Metadata database (DatabaseManager). Large motion datasets live in files; Room stores only
 * metadata. Schema version history is exported to app/schemas for migration testing; any
 * future schema change MUST add a Migration (destructive migration is deliberately NOT enabled,
 * so an update can never silently wipe projects).
 */
@Database(entities = [ProjectEntity::class, SessionEntity::class], version = 1, exportSchema = true)
abstract class AppDatabase : RoomDatabase() {
    abstract fun projects(): ProjectDao
    abstract fun sessions(): SessionDao

    companion object {
        fun create(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "cameratrack.db").build()
    }
}
