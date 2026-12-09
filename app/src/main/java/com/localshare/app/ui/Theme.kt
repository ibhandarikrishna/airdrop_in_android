package com.localshare.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val LightColors = lightColorScheme(
    primary = Color(0xFF5856D6),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFEFEEFA),
    onPrimaryContainer = Color(0xFF302D85),
    secondary = Color(0xFF1F7A35),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE5F4E9),
    onSecondaryContainer = Color(0xFF155D29),
    background = Color(0xFFF3F3F9),
    onBackground = Color(0xFF000000),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF000000),
    surfaceVariant = Color(0xFFF3F3F9),
    onSurfaceVariant = Color(0xFF5D5D63),
    outline = Color(0xFF8E8E93),
    outlineVariant = Color(0xFFD1D1D6),
    error = Color(0xFFD70015),
    onError = Color.White,
    errorContainer = Color(0xFFFFE1E5),
    onErrorContainer = Color(0xFF8C0010),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF7D7AFF),
    onPrimary = Color(0xFF10102E),
    primaryContainer = Color(0xFF343363),
    onPrimaryContainer = Color(0xFFE6E5FF),
    secondary = Color(0xFF30D158),
    onSecondary = Color(0xFF082B12),
    secondaryContainer = Color(0xFF12371A),
    onSecondaryContainer = Color(0xFFB7F5C4),
    background = Color(0xFF000000),
    onBackground = Color(0xFFFFFFFF),
    surface = Color(0xFF1C1C1E),
    onSurface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFF2C2C2E),
    onSurfaceVariant = Color(0xFFC4C4CC),
    outline = Color(0xFF8E8E93),
    outlineVariant = Color(0xFF48484A),
    error = Color(0xFFFF453A),
    onError = Color(0xFF1C0000),
    errorContainer = Color(0xFF4A0B0B),
    onErrorContainer = Color(0xFFFFDAD6),
)

@Composable
fun LocalShareTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    MaterialTheme(colorScheme = if (dark) DarkColors else LightColors, content = content)
}
