package com.cameratrack.studio

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Surface
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.cameratrack.studio.core.log.AppLog
import com.cameratrack.studio.ui.screens.AppRoot
import com.cameratrack.studio.ui.theme.CameraTrackTheme
import com.cameratrack.studio.ui.viewmodel.CaptureViewModel

/**
 * Single activity. Locked to landscape so the display-oriented camera frame never changes during
 * a session. Owns the Android lifecycle hooks: tracking runs only while in the foreground;
 * leaving the foreground during a recording auto-pauses and checkpoints it (camera access is
 * not available in the background, so recording cannot honestly continue there).
 */
class MainActivity : ComponentActivity() {
    private val vm: CaptureViewModel by viewModels()
    private val container get() = (application as CameraTrackApplication).container

    /** Camera permission state: GRANTED, DENIED (can ask again), PERMANENTLY_DENIED. */
    val permissionState = mutableStateOf("UNKNOWN")

    private val requestCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permissionState.value = when {
            granted -> "GRANTED"
            shouldShowRequestPermissionRationale(Manifest.permission.CAMERA) -> "DENIED"
            else -> "PERMANENTLY_DENIED"
        }
        AppLog.i("Permissions", "camera permission: ${permissionState.value}")
        if (granted) restartTracking()
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_BATTERY_LOW) {
                AppLog.w("Battery", "battery low")
                container.recorder.checkpointNow()
                vm.showMessage("Battery low: the recording has been checkpointed. Consider stopping soon.")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        permissionState.value = if (hasCamera()) "GRANTED" else "UNKNOWN"
        setContent {
            CameraTrackTheme {
                val screen by vm.screen.collectAsState()
                BackHandler(enabled = screen != com.cameratrack.studio.ui.viewmodel.Screen.Capture) { vm.back() }
                AppRoot(vm, permissionState.value, onRequestPermission = ::requestPermission, onOpenAppSettings = ::openAppSettings)
            }
        }
        ContextCompat.registerReceiver(this, batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_LOW), ContextCompat.RECEIVER_NOT_EXPORTED)
        if (!hasCamera()) requestPermission()
    }

    private fun hasCamera() = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    fun requestPermission() = requestCamera.launch(Manifest.permission.CAMERA)

    fun openAppSettings() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
    }

    override fun onResume() {
        super.onResume()
        if (hasCamera()) permissionState.value = "GRANTED"
        startTracking()
        if (container.recorder.status.value.interrupted) {
            vm.showMessage("Recording was paused while the app was in the background. Press RESUME to continue or STOP to save.")
        }
    }

    private fun startTracking() {
        val s = container.settings.state.value
        val rot = display?.rotation ?: Surface.ROTATION_90
        val deg = when (rot) { Surface.ROTATION_0 -> 0; Surface.ROTATION_90 -> 90; Surface.ROTATION_180 -> 180; else -> 270 }
        val m = resources.displayMetrics
        try {
            container.tracking.start(this, hasCamera(), s.preferCamera60Fps, deg, rot, maxOf(m.widthPixels, m.heightPixels), minOf(m.widthPixels, m.heightPixels))
        } catch (t: Throwable) {
            AppLog.e("MainActivity", "tracking start failed", t)
            vm.showMessage("Tracking could not start: ${t.message}")
        }
    }

    private fun restartTracking() {
        container.tracking.stop()
        startTracking()
    }

    override fun onPause() {
        // Camera and sensors are released in the background: auto-pause + checkpoint first.
        vm.onBackground()
        container.tracking.stop()
        super.onPause()
    }

    override fun onDestroy() {
        unregisterReceiver(batteryReceiver)
        if (isFinishing) {
            container.recorder.flushBlocking()
        }
        super.onDestroy()
    }
}
