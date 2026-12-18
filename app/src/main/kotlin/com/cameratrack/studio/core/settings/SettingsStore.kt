package com.cameratrack.studio.core.settings

import android.content.Context
import androidx.core.content.edit
import com.cameratrack.core.export.ExportSettings
import com.cameratrack.core.processing.FilterSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class AppSettings(
    /** Target capture rate: 30, 60, 90 or 120 Hz. */
    val targetRateHz: Int = 60,
    /** Raise the output rate above the camera frame rate with gyro-propagated orientation (flagged per sample). */
    val imuPropagation: Boolean = true,
    /** Prefer a 60 fps ARCore camera configuration when the device supports one. */
    val preferCamera60Fps: Boolean = true,
    /** Magnetometer heading aiding for the 3DOF fallback (off by default: indoor fields are unreliable). */
    val useMagnetometer: Boolean = false,
    val showTrajectory: Boolean = true,
    val levelViewport: Boolean = true,
    val projectId: Long = 0,
    val defaultExport: ExportSettings = ExportSettings(),
    val defaultFilter: FilterSettings = FilterSettings()
) {
    companion object {
        val RATES = listOf(30, 60, 90, 120)
    }
}

/** Persists [AppSettings] as JSON in SharedPreferences and exposes them as a StateFlow. */
class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("cameratrack_settings", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val _state = MutableStateFlow(load())
    val state: StateFlow<AppSettings> = _state

    private fun load(): AppSettings = try {
        prefs.getString("settings", null)?.let { json.decodeFromString(AppSettings.serializer(), it) } ?: AppSettings()
    } catch (_: Exception) {
        AppSettings()
    }

    fun update(f: (AppSettings) -> AppSettings) {
        val n = f(_state.value)
        _state.value = n
        prefs.edit { putString("settings", json.encodeToString(AppSettings.serializer(), n)) }
    }
}
