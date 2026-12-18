package com.cameratrack.studio.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.cameratrack.core.tracking.TrackingStatus

object CtColors {
    val Black = Color(0xFF000000)
    val Charcoal = Color(0xFF121417)
    val Panel = Color(0xFF1A1D22)
    val PanelHi = Color(0xFF23272E)
    val Stroke = Color(0xFF2E333B)
    val Cyan = Color(0xFF00E5FF)
    val Electric = Color(0xFF2979FF)
    val White = Color(0xFFF2F5F8)
    val Dim = Color(0xFF8A929C)
    val Green = Color(0xFF3DDC84)
    val Yellow = Color(0xFFFFC53D)
    val Red = Color(0xFFFF4D4F)
    val Blue = Color(0xFF4DA3FF)
    val Rec = Color(0xFFE53935)

    fun status(s: TrackingStatus) = when (s) {
        TrackingStatus.TRACKING -> Green
        TrackingStatus.LIMITED, TrackingStatus.RELOCALIZING -> Yellow
        TrackingStatus.LOST, TrackingStatus.UNSUPPORTED -> Red
        TrackingStatus.INITIALIZING -> Blue
    }
}

val Mono = FontFamily.Monospace

@Composable
fun CameraTrackTheme(content: @Composable () -> Unit) {
    val scheme = darkColorScheme(
        primary = CtColors.Cyan,
        onPrimary = CtColors.Black,
        secondary = CtColors.Electric,
        onSecondary = CtColors.White,
        background = CtColors.Charcoal,
        onBackground = CtColors.White,
        surface = CtColors.Panel,
        onSurface = CtColors.White,
        surfaceVariant = CtColors.PanelHi,
        onSurfaceVariant = CtColors.Dim,
        error = CtColors.Red,
        outline = CtColors.Stroke
    )
    val base = Typography()
    val typo = base.copy(
        titleLarge = base.titleLarge.copy(fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp),
        labelLarge = TextStyle(fontWeight = FontWeight.Bold, fontSize = 14.sp, letterSpacing = 1.sp)
    )
    MaterialTheme(colorScheme = scheme, typography = typo, content = content)
}
