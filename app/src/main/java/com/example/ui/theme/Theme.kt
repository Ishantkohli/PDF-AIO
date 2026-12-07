package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

val AdfShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

private val AdfDarkColorScheme = darkColorScheme(
    primary = AdfElectricCyan,
    onPrimary = AdfMidnightBackground,
    primaryContainer = AdfVibrantBlue,
    onPrimaryContainer = Color.White,
    secondary = AdfCyberViolet,
    onSecondary = Color.White,
    secondaryContainer = AdfSurfaceElevated,
    onSecondaryContainer = AdfElectricCyan,
    tertiary = AdfEmerald,
    onTertiary = Color.White,
    background = AdfMidnightBackground,
    onBackground = AdfTextPrimary,
    surface = AdfObsidianSurface,
    onSurface = AdfTextPrimary,
    surfaceVariant = AdfSurfaceVariant,
    onSurfaceVariant = AdfTextSecondary,
    outline = AdfBorderSubtle,
    outlineVariant = AdfBorderGlow,
    error = Color(0xFFF87171),
    onError = Color(0xFF2B0707)
)

private val AdfLightColorScheme = lightColorScheme(
    primary = AdfVibrantBlue,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE0E7FF),
    onPrimaryContainer = Color(0xFF1E1B4B),
    secondary = AdfCyberViolet,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFEDE9FE),
    onSecondaryContainer = Color(0xFF2E1065),
    tertiary = Color(0xFF059669),
    onTertiary = Color.White,
    background = Color(0xFFF8FAFC),
    onBackground = Color(0xFF0F172A),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFE2E8F0),
    onSurfaceVariant = Color(0xFF475569),
    outline = Color(0xFFCBD5E1),
    outlineVariant = Color(0xFFE2E8F0)
)

@Composable
fun AcrobatTheme(
    darkTheme: Boolean = true, // Default to deep midnight ADF AIO theme
    colorScheme: ColorScheme = if (darkTheme) AdfDarkColorScheme else AdfLightColorScheme,
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        shapes = AdfShapes,
        content = content
    )
}
