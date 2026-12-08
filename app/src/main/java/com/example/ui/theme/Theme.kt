package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape
import com.example.data.model.ThemeMode

val ParsaShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp)
)

@Composable
fun ParsaPlayerTheme(
    themeMode: ThemeMode = ThemeMode.DARK,
    accentPalette: AccentPalette = AccentPalette.ELECTRIC_CYAN,
    content: @Composable () -> Unit
) {
    val isDark = when (themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }

    val colorScheme = if (isDark) {
        darkColorScheme(
            primary = accentPalette.primaryDark,
            onPrimary = Color(0xFF04101A),
            primaryContainer = accentPalette.secondaryDark.copy(alpha = 0.22f),
            onPrimaryContainer = accentPalette.primaryDark,
            secondary = accentPalette.secondaryDark,
            onSecondary = Color(0xFF04101A),
            tertiary = accentPalette.primaryDark.copy(alpha = 0.8f),
            background = DarkObsidianBg,
            onBackground = Color(0xFFF1F5F9),
            surface = DarkSurface,
            onSurface = Color(0xFFF1F5F9),
            surfaceVariant = DarkSurfaceVariant,
            onSurfaceVariant = Color(0xFF94A3B8),
            outline = DarkOutline,
            error = Color(0xFFF87171)
        )
    } else {
        lightColorScheme(
            primary = accentPalette.primaryLight,
            onPrimary = Color.White,
            primaryContainer = accentPalette.primaryLight.copy(alpha = 0.14f),
            onPrimaryContainer = accentPalette.secondaryLight,
            secondary = accentPalette.secondaryLight,
            onSecondary = Color.White,
            tertiary = accentPalette.primaryLight,
            background = LightCloudBg,
            onBackground = Color(0xFF0F172A),
            surface = LightSurface,
            onSurface = Color(0xFF0F172A),
            surfaceVariant = LightSurfaceVariant,
            onSurfaceVariant = Color(0xFF475569),
            outline = LightOutline,
            error = Color(0xFFDC2626)
        )
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        shapes = ParsaShapes,
        content = content
    )
}
