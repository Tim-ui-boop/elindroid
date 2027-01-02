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
 * ElinDroid moonlit slate-blue translucent palette matched to the app icon and backdrop artwork.
 * Surfaces are airy and translucent so the background art breathes through without clashing.
 */
object ElinColors {
    val Background = Color(0xFF0E141E)
    val Surface = Color(0x7A162030)          // ~48% translucent frosted slate-blue card
    val SurfaceSolid = Color(0xFF162030)
    val SurfaceVariant = Color(0x66223044)   // ~40% translucent chip/track fill
    val SurfaceNav = Color(0xB8101722)       // ~72% translucent bottom navigation
    val Border = Color(0x4DA6B6C6)           // soft silver-blue hairline
    val BorderStrong = Color(0x806A7E94)

    val Foreground = Color(0xFFECF1F6)
    val Muted = Color(0xFFA8B6C4)

    val Accent = Color(0xFF8EA8C0)           // misty steel-blue matching the ELIN icon title
    val AccentDeep = Color(0xFF1B2436)       // deep midnight navy from the icon backdrop
    val AccentLight = Color(0xFFB8CADC)      // pale moonlit blue highlight
    val AccentSoft = Color(0x388EA8C0)

    val Success = Color(0xFF7EC8A4)
    val SuccessSoft = Color(0x287EC8A4)
    val Warning = Color(0xFFE8BE78)
    val WarningSoft = Color(0x28E8BE78)
    val Danger = Color(0xFFE58282)
    val DangerSoft = Color(0x28E58282)
    val Info = Color(0xFF8AB8E6)
    val InfoSoft = Color(0x268AB8E6)
}

private val ElinDarkScheme = darkColorScheme(
    primary = ElinColors.Accent,
    onPrimary = Color(0xFF0E141E),
    primaryContainer = ElinColors.AccentDeep,
    onPrimaryContainer = ElinColors.Foreground,
    secondary = ElinColors.AccentLight,
    onSecondary = Color(0xFF0E141E),
    background = ElinColors.Background,
    onBackground = ElinColors.Foreground,
    surface = ElinColors.SurfaceSolid,
    onSurface = ElinColors.Foreground,
    surfaceVariant = Color(0xFF223044),
    onSurfaceVariant = ElinColors.Muted,
    outline = ElinColors.BorderStrong,
    error = ElinColors.Danger,
    onError = Color(0xFF1E0E0E),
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
