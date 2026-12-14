package com.localshare.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/*
 * iOS-style grouped palette. Contrast (WCAG):
 *  tint #0066CC on white 5.57, on #F2F2F7 4.99 · dark tint #409CFF on #1C1C1E 6.01
 *  white on accent fill #0066CC 5.57 · dark fill #0A6CDB 5.02
 *  secondary #6C6C70 on #F2F2F7 4.69 · dark #98989F on #1C1C1E 5.94
 *  destructive #D70015 on white 5.38 · dark #FF6961 on #1C1C1E 6.03
 * Stock #007AFF (4.02 on white) and white on #0A84FF (3.65) fail 4.5:1, so they are not used for text.
 */

/** Roles Material's ColorScheme has no slot for. */
@Immutable
data class AirColors(
    val accentFill: Color,
    val onAccentFill: Color,
    val grayFill: Color,
    val segmentThumb: Color,
    val success: Color,
    val destructive: Color,
    val separator: Color,
)

private val LightAir = AirColors(
    accentFill = Color(0xFF0066CC),
    onAccentFill = Color.White,
    grayFill = Color(0xFFE3E3E8),
    segmentThumb = Color.White,
    success = Color(0xFF1F7A35),
    destructive = Color(0xFFD70015),
    separator = Color(0xFFC6C6C8),
)

private val DarkAir = AirColors(
    accentFill = Color(0xFF0A6CDB),
    onAccentFill = Color.White,
    grayFill = Color(0xFF2C2C2E),
    segmentThumb = Color(0xFF636366),
    success = Color(0xFF30D158),
    destructive = Color(0xFFFF6961),
    separator = Color(0xFF38383A),
)

val LocalAirColors = staticCompositionLocalOf { LightAir }

private val LightColors = lightColorScheme(
    primary = Color(0xFF0066CC),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE5F0FB),
    onPrimaryContainer = Color(0xFF00468C),
    secondary = Color(0xFF1F7A35),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE5F4E9),
    onSecondaryContainer = Color(0xFF155D29),
    background = Color(0xFFF2F2F7),
    onBackground = Color.Black,
    surface = Color.White,
    onSurface = Color.Black,
    surfaceVariant = Color(0xFFE3E3E8),
    onSurfaceVariant = Color(0xFF6C6C70),
    surfaceContainerHigh = Color.White,
    outline = Color(0xFF8E8E93),
    outlineVariant = Color(0xFFC6C6C8),
    error = Color(0xFFD70015),
    onError = Color.White,
    errorContainer = Color(0xFFFFE5E8),
    onErrorContainer = Color(0xFF8C0010),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF409CFF),
    onPrimary = Color.Black,
    primaryContainer = Color(0xFF0B2A4F),
    onPrimaryContainer = Color(0xFFCFE4FF),
    secondary = Color(0xFF30D158),
    onSecondary = Color(0xFF082B12),
    secondaryContainer = Color(0xFF12371A),
    onSecondaryContainer = Color(0xFFB7F5C4),
    background = Color.Black,
    onBackground = Color.White,
    surface = Color(0xFF1C1C1E),
    onSurface = Color.White,
    surfaceVariant = Color(0xFF2C2C2E),
    onSurfaceVariant = Color(0xFF98989F),
    surfaceContainerHigh = Color(0xFF2C2C2E),
    outline = Color(0xFF8E8E93),
    outlineVariant = Color(0xFF38383A),
    error = Color(0xFFFF6961),
    onError = Color.Black,
    errorContainer = Color(0xFF3B0D0C),
    onErrorContainer = Color(0xFFFFDAD6),
)

// iOS "Large" (default) Dynamic Type scale, in sp so it follows the system font size.
private val IosTypography = Typography(
    headlineLarge = TextStyle(fontSize = 34.sp, lineHeight = 41.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.3.sp),
    headlineMedium = TextStyle(fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold),
    headlineSmall = TextStyle(fontSize = 20.sp, lineHeight = 25.sp, fontWeight = FontWeight.SemiBold),
    titleLarge = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold),
    titleMedium = TextStyle(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 17.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontSize = 15.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontSize = 13.sp, lineHeight = 18.sp),
    labelLarge = TextStyle(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
    labelMedium = TextStyle(fontSize = 13.sp, lineHeight = 18.sp),
    labelSmall = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
)

@Composable
fun LocalShareTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    CompositionLocalProvider(LocalAirColors provides if (dark) DarkAir else LightAir) {
        MaterialTheme(
            colorScheme = if (dark) DarkColors else LightColors,
            typography = IosTypography,
            content = content,
        )
    }
}
