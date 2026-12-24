package app.openhikes.core.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Frosted Glass modifier matching OpenHikes LiquidGlass interface.
 */
@Composable
fun Modifier.liquidGlass(
    shape: Shape = RoundedCornerShape(24.dp),
    elevation: Dp = 8.dp,
    borderWidth: Dp = 1.dp
): Modifier {
    val themeMode = LocalThemeMode.current
    val isDark = isSystemInDarkTheme()

    return when (themeMode) {
        ThemeMode.GLASS -> {
            val bgColor = if (isDark) OpenHikesGlassDark else OpenHikesGlassLight
            val borderBrush = Brush.verticalGradient(
                colors = listOf(
                    if (isDark) Color(0x66FFFFFF) else Color(0x99FFFFFF),
                    if (isDark) Color(0x11FFFFFF) else Color(0x33000000)
                )
            )
            this
                .shadow(elevation, shape, ambientColor = Color.Black.copy(alpha = 0.2f))
                .clip(shape)
                .background(bgColor)
                .border(borderWidth, borderBrush, shape)
        }
        ThemeMode.MATERIAL_EXPRESSIVE -> {
            this
                .shadow(elevation, shape)
                .clip(shape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
        }
        ThemeMode.HYBRID -> {
            val hybridBg = if (isDark) Color(0xDD2A2A2A) else Color(0xEEF5F5F5)
            this
                .shadow(elevation, shape)
                .clip(shape)
                .background(hybridBg)
                .border(borderWidth, Color.Gray.copy(alpha = 0.3f), shape)
        }
    }
}
