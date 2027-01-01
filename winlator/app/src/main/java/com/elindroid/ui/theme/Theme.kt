package com.elindroid.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * ElinDroid forest-green dark Material 3 palette matching beta design.md.
 * Surfaces are slightly translucent so the launcher backdrop artwork shines through softly.
 */
object ElinColors {
    val Background = Color(0xFF101410)
    val Surface = Color(0xD9161C16)          // ~85% opaque card surface over backdrop
    val SurfaceSolid = Color(0xFF161C16)
    val SurfaceVariant = Color(0xD9202820)
    val SurfaceNav = Color(0xEB131813)       // ~92% opaque bottom navigation
    val Border = Color(0x663A473A)
    val BorderStrong = Color(0xFF435343)

    val Foreground = Color(0xFFEDF1ED)
    val Muted = Color(0xFFA8B3A8)

    val Accent = Color(0xFF669E65)
    val AccentDeep = Color(0xFF3E6B3D)
    val AccentLight = Color(0xFF9AC998)
    val AccentSoft = Color(0x385B8C5A)

    val Success = Color(0xFF66BB6A)
    val SuccessSoft = Color(0x2B66BB6A)
    val Warning = Color(0xFFFFB74D)
    val WarningSoft = Color(0x2BFFB74D)
    val Danger = Color(0xFFEF5350)
    val DangerSoft = Color(0x2BEF5350)
    val Info = Color(0xFF64B5F6)
    val InfoSoft = Color(0x2664B5F6)
}

private val ElinDarkScheme = darkColorScheme(
    primary = ElinColors.Accent,
    onPrimary = Color.White,
    primaryContainer = ElinColors.AccentDeep,
    onPrimaryContainer = Color.White,
    secondary = ElinColors.AccentLight,
    onSecondary = Color(0xFF0E1A0E),
    background = ElinColors.Background,
    onBackground = ElinColors.Foreground,
    surface = ElinColors.SurfaceSolid,
    onSurface = ElinColors.Foreground,
    surfaceVariant = Color(0xFF202820),
    onSurfaceVariant = ElinColors.Muted,
    outline = ElinColors.BorderStrong,
    error = ElinColors.Danger,
    onError = Color.White,
)

private val ElinTypography = Typography(
    headlineSmall = TextStyle(
        fontSize = 22.sp,
        fontWeight = FontWeight.Bold,
        color = ElinColors.Foreground,
    ),
    titleLarge = TextStyle(
        fontSize = 18.sp,
        fontWeight = FontWeight.Bold,
        color = ElinColors.Foreground,
    ),
    titleMedium = TextStyle(
        fontSize = 15.sp,
        fontWeight = FontWeight.SemiBold,
        color = ElinColors.Foreground,
    ),
    titleSmall = TextStyle(
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        color = ElinColors.Muted,
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        fontWeight = FontWeight.Normal,
        color = ElinColors.Foreground,
        lineHeight = 19.sp,
    ),
    bodySmall = TextStyle(
        fontSize = 12.sp,
        fontWeight = FontWeight.Normal,
        color = ElinColors.Muted,
        lineHeight = 16.sp,
    ),
    labelLarge = TextStyle(
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    labelMedium = TextStyle(
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
    ),
)

@Composable
fun ElinDroidTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = ElinDarkScheme,
        typography = ElinTypography,
        content = content,
    )
}
