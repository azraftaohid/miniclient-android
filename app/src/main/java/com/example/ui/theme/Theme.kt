package com.example.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import com.example.data.local.ThemeMode

val LocalIsDarkTheme = compositionLocalOf { false }

private val AyuDarkColorScheme = darkColorScheme(
    primary = AyuAmber,
    onPrimary = Color(0xFF1A1200),
    primaryContainer = AyuAmberDark,
    onPrimaryContainer = AyuAmber,
    secondary = AyuCyan,
    onSecondary = Color(0xFF001F2A),
    secondaryContainer = AyuCyanDark,
    onSecondaryContainer = AyuCyan,
    tertiary = AyuGreen,
    onTertiary = Color(0xFF062100),
    tertiaryContainer = AyuGreenDark,
    onTertiaryContainer = AyuGreen,
    error = AyuRed,
    onError = Color(0xFF2B0007),
    errorContainer = AyuRedDark,
    onErrorContainer = AyuRed,
    background = AyuBackground,
    onBackground = AyuText,
    surface = AyuSurface,
    onSurface = AyuText,
    surfaceVariant = AyuSurfaceVariant,
    onSurfaceVariant = AyuTextMuted,
    surfaceContainerLow = AyuSurface,
    surfaceContainer = AyuSurfaceVariant,
    surfaceContainerHigh = AyuSurfaceElevated,
    outline = AyuOutline,
    outlineVariant = AyuSurfaceVariant
)

private val SquirrelLightColorScheme = lightColorScheme(
    primary = SquirrelPrimary,
    onPrimary = Color.White,
    primaryContainer = SquirrelPrimaryContainer,
    onPrimaryContainer = Color(0xFF002638),
    secondary = SquirrelSecondary,
    onSecondary = Color.White,
    secondaryContainer = SquirrelSecondaryContainer,
    onSecondaryContainer = Color(0xFF3E1E00),
    tertiary = SquirrelTertiary,
    onTertiary = Color.White,
    tertiaryContainer = SquirrelTertiaryContainer,
    onTertiaryContainer = Color(0xFF00291B),
    error = SquirrelError,
    onError = Color.White,
    errorContainer = SquirrelErrorContainer,
    onErrorContainer = Color(0xFF410002),
    background = SquirrelBackground,
    onBackground = SquirrelText,
    surface = SquirrelSurface,
    onSurface = SquirrelText,
    surfaceVariant = SquirrelSurfaceVariant,
    onSurfaceVariant = SquirrelTextMuted,
    surfaceContainerLow = Color(0xFFFDFEFE),
    surfaceContainer = SquirrelSurfaceVariant,
    surfaceContainerHigh = Color(0xFFE3E9F0),
    outline = SquirrelOutline,
    outlineVariant = Color(0xFFE5EAF0)
)

val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun MiniClientTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    content: @Composable () -> Unit
) {
    val darkTheme = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
    }

    val colorScheme = if (darkTheme) AyuDarkColorScheme else SquirrelLightColorScheme

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window
            if (window != null) {
                WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = !darkTheme
                WindowCompat.getInsetsController(window, view).isAppearanceLightNavigationBars = !darkTheme
            }
        }
    }

    CompositionLocalProvider(LocalIsDarkTheme provides darkTheme) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            shapes = AppShapes,
            content = content
        )
    }
}
