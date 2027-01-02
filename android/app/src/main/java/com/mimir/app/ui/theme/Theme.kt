package com.mimir.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object MimirColors {
    val Bg = Color(0xFF09090B)
    val Surface = Color(0xFF111116)
    val SurfaceElevated = Color(0xFF181820)
    val Border = Color(0xFF27272F)
    val Text = Color(0xFFF4F4F5)
    val Muted = Color(0xFFA1A1AA)
    val Cyan = Color(0xFF00D4FF)
    val Primary = Color(0xFF8B5CF6)
    val Emerald = Color(0xFF10B981)
    val Amber = Color(0xFFF59E0B)
    val Danger = Color(0xFFEF4444)
}

private val MimirDarkScheme = darkColorScheme(
    primary = MimirColors.Primary,
    onPrimary = Color.White,
    secondary = MimirColors.Cyan,
    onSecondary = MimirColors.Bg,
    tertiary = MimirColors.Emerald,
    background = MimirColors.Bg,
    onBackground = MimirColors.Text,
    surface = MimirColors.Surface,
    onSurface = MimirColors.Text,
    surfaceVariant = MimirColors.SurfaceElevated,
    onSurfaceVariant = MimirColors.Muted,
    outline = MimirColors.Border,
    error = MimirColors.Danger,
    onError = Color.White
)

@Composable
fun MimirTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = MimirDarkScheme,
        content = content
    )
}
