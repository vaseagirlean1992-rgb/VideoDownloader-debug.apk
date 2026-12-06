package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val VideoDownloaderDarkScheme = darkColorScheme(
    primary = VioletPrimary,
    onPrimary = Color.White,
    primaryContainer = VioletSubtle,
    onPrimaryContainer = VioletBright,
    secondary = MintSection,
    onSecondary = Color(0xFF00201C),
    secondaryContainer = Color(0xFF203A37),
    onSecondaryContainer = MintSection,
    tertiary = CyanAccent,
    onTertiary = Color(0xFF002024),
    background = DarkBackground,
    onBackground = TextPrimary,
    surface = DarkSurface,
    onSurface = TextPrimary,
    surfaceVariant = DarkSurfaceElevated,
    onSurfaceVariant = TextSecondary,
    surfaceContainerHigh = DarkSurfaceHigh,
    outline = DarkOutline,
    error = CoralCancel,
    onError = Color.White
)

private val AppShapes = Shapes(
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp)
)

@Composable
fun VideoDownloaderTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = VideoDownloaderDarkScheme,
        typography = Typography,
        shapes = AppShapes,
        content = content
    )
}
