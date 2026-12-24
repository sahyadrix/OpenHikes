package app.openhikes.core.designsystem

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

enum class ThemeMode {
    GLASS,
    MATERIAL_EXPRESSIVE,
    HYBRID
}

val LocalThemeMode = staticCompositionLocalOf { ThemeMode.GLASS }

// OpenHikes Accent & Topographic Palette
val OpenHikesPrimary = Color(0xFF2E7D32) // Forest Green
val OpenHikesSecondary = Color(0xFFE65100) // Trail Orange
val OpenHikesTertiary = Color(0xFF0288D1) // Water Blue
val OpenHikesGlassDark = Color(0x991E1E1E)
val OpenHikesGlassLight = Color(0xCCFFFFFF)

private val DarkColorScheme = darkColorScheme(
    primary = Color(0xFF81C784),
    secondary = Color(0xFFFFB74D),
    tertiary = Color(0xFF4FC3F7),
    background = Color(0xFF121212),
    surface = Color(0xFF1E1E1E),
    onPrimary = Color(0xFF003300),
    onBackground = Color(0xFFE0E0E0),
    onSurface = Color(0xFFE0E0E0)
)

private val LightColorScheme = lightColorScheme(
    primary = OpenHikesPrimary,
    secondary = OpenHikesSecondary,
    tertiary = OpenHikesTertiary,
    background = Color(0xFFF9F9F9),
    surface = Color(0xFFFFFFFF),
    onPrimary = Color.White,
    onBackground = Color(0xFF1C1B1F),
    onSurface = Color(0xFF1C1B1F)
)

@Composable
fun OpenHikesTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    themeMode: ThemeMode = ThemeMode.GLASS,
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme

    CompositionLocalProvider(LocalThemeMode provides themeMode) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography(),
            content = content
        )
    }
}
