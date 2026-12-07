package com.example.ui.theme

import android.content.Context
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class AppThemeStyle(val displayName: String, val badgeColor: Color) {
    LIQUID_GLASS("Liquid Glass (Default)", Color(0xFF38BDF8)),
    ACROBAT_DARK("Midnight Glass", Color(0xFF38BDF8)),
    OLED_PITCH_BLACK("OLED Deep Glass", Color(0xFFCBD5E1)),
    AMBER_SUNSET("Sunset Liquid Glass", Color(0xFFF59E0B)),
    EXECUTIVE_EMERALD("Emerald Liquid Glass", Color(0xFF10B981)),
    FROSTED_CRYSTAL("Frosted Crystal Glass", Color(0xFF818CF8))
}

/**
 * 100% Local, Offline Theme Manager for PDF AIO.
 * Uses pre-allocated singleton M3 ColorSchemes (zero allocation per recomposition)
 * with complete semantic surface, container, outline, and error tokens.
 */
object ThemeManager {
    private const val PREFS_NAME = "pdf_aio_theme_prefs"
    private const val KEY_THEME = "selected_theme_style"

    private val _currentTheme = MutableStateFlow(AppThemeStyle.LIQUID_GLASS)
    val currentTheme: StateFlow<AppThemeStyle> = _currentTheme.asStateFlow()

    private val LiquidGlassScheme = darkColorScheme(
        primary = Color(0xFF38BDF8), // Liquid Frost Cyan
        onPrimary = Color(0xFF02111D),
        primaryContainer = Color(0xFF0C3B5E),
        onPrimaryContainer = Color(0xFFE0F2FE),
        secondary = Color(0xFF818CF8), // Glass Iris
        onSecondary = Color(0xFF0A0D2E),
        secondaryContainer = Color(0xFF1E2654),
        onSecondaryContainer = Color(0xFFE0E7FF),
        tertiary = Color(0xFF00E5FF), // Specular Sheen
        onTertiary = Color(0xFF001F24),
        background = Color(0xFF050814), // Deep Abyss Liquid
        onBackground = Color(0xFFF8FAFC),
        surface = Color(0x2E0D162B), // Frosted Liquid Glass Surface
        onSurface = Color(0xFFF8FAFC),
        surfaceVariant = Color(0x4A131F3B), // Elevated Glass
        onSurfaceVariant = Color(0xFF94A3B8),
        surfaceContainerLowest = Color(0xFF03050E),
        surfaceContainerLow = Color(0xFF0A1022),
        surfaceContainer = Color(0xFF0F1830),
        surfaceContainerHigh = Color(0xFF162240),
        surfaceContainerHighest = Color(0xFF1E2D52),
        outline = Color(0xFF334155),
        outlineVariant = Color(0xFF1E293B),
        error = Color(0xFFF87171),
        onError = Color(0xFF2B0707),
        errorContainer = Color(0xFF5C1515),
        onErrorContainer = Color(0xFFFEE2E2)
    )

    private val AcrobatDarkScheme = darkColorScheme(
        primary = Color(0xFF38BDF8),
        onPrimary = Color(0xFF031525),
        primaryContainer = Color(0xFF12365A),
        onPrimaryContainer = Color(0xFFE0F2FE),
        secondary = Color(0xFF3B82F6),
        onSecondary = Color(0xFF05132B),
        secondaryContainer = Color(0xFF172D5C),
        onSecondaryContainer = Color(0xFFDBEAFE),
        tertiary = Color(0xFF60A5FA),
        onTertiary = Color(0xFF05172E),
        background = Color(0xFF070B14),
        onBackground = Color(0xFFF8FAFC),
        surface = Color(0x33101C38),
        onSurface = Color(0xFFF8FAFC),
        surfaceVariant = Color(0x4D182A54),
        onSurfaceVariant = Color(0xFF94A3B8),
        surfaceContainerLowest = Color(0xFF04070E),
        surfaceContainerLow = Color(0xFF0B1222),
        surfaceContainer = Color(0xFF111C34),
        surfaceContainerHigh = Color(0xFF182645),
        surfaceContainerHighest = Color(0xFF21325A),
        outline = Color(0xFF334155),
        outlineVariant = Color(0xFF1E293B),
        error = Color(0xFFF87171),
        onError = Color(0xFF2B0707),
        errorContainer = Color(0xFF5C1515),
        onErrorContainer = Color(0xFFFEE2E2)
    )

    private val OledPitchBlackScheme = darkColorScheme(
        primary = Color(0xFFE2E8F0),
        onPrimary = Color(0xFF000000),
        primaryContainer = Color(0xFF1E293B),
        onPrimaryContainer = Color(0xFFF8FAFC),
        secondary = Color(0xFF94A3B8),
        onSecondary = Color(0xFF020617),
        secondaryContainer = Color(0xFF171E2E),
        onSecondaryContainer = Color(0xFFE2E8F0),
        tertiary = Color(0xFF38BDF8),
        onTertiary = Color(0xFF02111D),
        background = Color(0xFF000000),
        onBackground = Color(0xFFF8FAFC),
        surface = Color(0xFF0A0F1D),
        onSurface = Color(0xFFF8FAFC),
        surfaceVariant = Color(0xFF131B2E),
        onSurfaceVariant = Color(0xFF94A3B8),
        surfaceContainerLowest = Color(0xFF000000),
        surfaceContainerLow = Color(0xFF060911),
        surfaceContainer = Color(0xFF0B111F),
        surfaceContainerHigh = Color(0xFF131B2E),
        surfaceContainerHighest = Color(0xFF1B253D),
        outline = Color(0xFF293548),
        outlineVariant = Color(0xFF172033),
        error = Color(0xFFF87171),
        onError = Color(0xFF2B0707),
        errorContainer = Color(0xFF5C1515),
        onErrorContainer = Color(0xFFFEE2E2)
    )

    private val AmberSunsetScheme = darkColorScheme(
        primary = Color(0xFFF59E0B),
        onPrimary = Color(0xFF1F1100),
        primaryContainer = Color(0xFF4A2B04),
        onPrimaryContainer = Color(0xFFFEF3C7),
        secondary = Color(0xFFFB923C),
        onSecondary = Color(0xFF241002),
        secondaryContainer = Color(0xFF4D2408),
        onSecondaryContainer = Color(0xFFFFEDD5),
        tertiary = Color(0xFFFDE047),
        onTertiary = Color(0xFF1F1A00),
        background = Color(0xFF100903),
        onBackground = Color(0xFFFFFBEB),
        surface = Color(0x332E1A08),
        onSurface = Color(0xFFFFFBEB),
        surfaceVariant = Color(0x4D45270D),
        onSurfaceVariant = Color(0xFFD6B98C),
        surfaceContainerLowest = Color(0xFF0A0501),
        surfaceContainerLow = Color(0xFF180E05),
        surfaceContainer = Color(0xFF231407),
        surfaceContainerHigh = Color(0xFF301C0A),
        surfaceContainerHighest = Color(0xFF3F250E),
        outline = Color(0xFF5C3B1A),
        outlineVariant = Color(0xFF3A240E),
        error = Color(0xFFF87171),
        onError = Color(0xFF2B0707),
        errorContainer = Color(0xFF5C1515),
        onErrorContainer = Color(0xFFFEE2E2)
    )

    private val ExecutiveEmeraldScheme = darkColorScheme(
        primary = Color(0xFF10B981),
        onPrimary = Color(0xFF011F15),
        primaryContainer = Color(0xFF06402E),
        onPrimaryContainer = Color(0xFFD1FAE5),
        secondary = Color(0xFF059669),
        onSecondary = Color(0xFF011B12),
        secondaryContainer = Color(0xFF0A3829),
        onSecondaryContainer = Color(0xFFA7F3D0),
        tertiary = Color(0xFF34D399),
        onTertiary = Color(0xFF022117),
        background = Color(0xFF030D0A),
        onBackground = Color(0xFFECFDF5),
        surface = Color(0x330B241C),
        onSurface = Color(0xFFECFDF5),
        surfaceVariant = Color(0x4D11382C),
        onSurfaceVariant = Color(0xFF8ABFA9),
        surfaceContainerLowest = Color(0xFF010806),
        surfaceContainerLow = Color(0xFF061611),
        surfaceContainer = Color(0xFF0B211A),
        surfaceContainerHigh = Color(0xFF112E24),
        surfaceContainerHighest = Color(0xFF183D30),
        outline = Color(0xFF1F5240),
        outlineVariant = Color(0xFF123328),
        error = Color(0xFFF87171),
        onError = Color(0xFF2B0707),
        errorContainer = Color(0xFF5C1515),
        onErrorContainer = Color(0xFFFEE2E2)
    )

    private val FrostedCrystalScheme = darkColorScheme(
        primary = Color(0xFF818CF8),
        onPrimary = Color(0xFF0A0D2E),
        primaryContainer = Color(0xFF252D6B),
        onPrimaryContainer = Color(0xFFE0E7FF),
        secondary = Color(0xFF38BDF8),
        onSecondary = Color(0xFF02111D),
        secondaryContainer = Color(0xFF123557),
        onSecondaryContainer = Color(0xFFE0F2FE),
        tertiary = Color(0xFFA78BFA),
        onTertiary = Color(0xFF140933),
        background = Color(0xFF080C1B),
        onBackground = Color(0xFFF8FAFC),
        surface = Color(0x38192244),
        onSurface = Color(0xFFF8FAFC),
        surfaceVariant = Color(0x5928376E),
        onSurfaceVariant = Color(0xFFA5B4CE),
        surfaceContainerLowest = Color(0xFF040712),
        surfaceContainerLow = Color(0xFF0D132B),
        surfaceContainer = Color(0xFF141C3D),
        surfaceContainerHigh = Color(0xFF1C2752),
        surfaceContainerHighest = Color(0xFF26336B),
        outline = Color(0xFF3A4980),
        outlineVariant = Color(0xFF222C54),
        error = Color(0xFFF87171),
        onError = Color(0xFF2B0707),
        errorContainer = Color(0xFF5C1515),
        onErrorContainer = Color(0xFFFEE2E2)
    )

    fun initialize(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedName = prefs.getString(KEY_THEME, AppThemeStyle.LIQUID_GLASS.name)
        val theme = try {
            AppThemeStyle.valueOf(savedName ?: AppThemeStyle.LIQUID_GLASS.name)
        } catch (_: Exception) {
            AppThemeStyle.LIQUID_GLASS
        }
        _currentTheme.value = theme
    }

    fun setTheme(context: Context, themeStyle: AppThemeStyle) {
        _currentTheme.value = themeStyle
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_THEME, themeStyle.name).apply()
    }

    /**
     * Non-composable lookup returning the cached singleton [ColorScheme] for [style].
     */
    fun colorSchemeFor(style: AppThemeStyle): ColorScheme = when (style) {
        AppThemeStyle.LIQUID_GLASS -> LiquidGlassScheme
        AppThemeStyle.ACROBAT_DARK -> AcrobatDarkScheme
        AppThemeStyle.OLED_PITCH_BLACK -> OledPitchBlackScheme
        AppThemeStyle.AMBER_SUNSET -> AmberSunsetScheme
        AppThemeStyle.EXECUTIVE_EMERALD -> ExecutiveEmeraldScheme
        AppThemeStyle.FROSTED_CRYSTAL -> FrostedCrystalScheme
    }

    @Composable
    fun getColorScheme(style: AppThemeStyle): ColorScheme = colorSchemeFor(style)
}
