package me.azraftaohid.miniclient.ui.theme

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import me.azraftaohid.miniclient.storage.ThemeMode

private val AyuDarkColorScheme = darkColorScheme(
    primary = AyuPrimary,
    onPrimary = AyuOnPrimary,
    primaryContainer = AyuPrimaryContainer,
    onPrimaryContainer = AyuOnPrimaryContainer,
    secondary = AyuOnSurfaceVariant,
    onSecondary = AyuBackground,
    secondaryContainer = AyuSurfaceContainer,
    onSecondaryContainer = AyuOnSurface,
    tertiary = AyuTertiary,
    onTertiary = AyuOnTertiary,
    tertiaryContainer = AyuTertiaryContainer,
    onTertiaryContainer = AyuTertiary,
    error = AyuError,
    onError = AyuOnError,
    errorContainer = AyuErrorContainer,
    onErrorContainer = AyuOnErrorContainer,
    background = AyuBackground,
    onBackground = AyuOnSurface,
    surface = AyuSurface,
    onSurface = AyuOnSurface,
    surfaceVariant = AyuSurfaceContainer,
    onSurfaceVariant = AyuOnSurfaceVariant,
    surfaceContainerLowest = AyuSurfaceLowest,
    surfaceContainerLow = AyuSurface,
    surfaceContainer = AyuSurfaceContainer,
    surfaceContainerHigh = AyuSurfaceHigh,
    outline = AyuOutline,
    outlineVariant = AyuOutlineVariant,
)

private val SquirrelLightColorScheme = lightColorScheme(
    primary = SquirrelPrimary,
    onPrimary = Color.White,
    primaryContainer = SquirrelPrimaryContainer,
    onPrimaryContainer = SquirrelOnPrimaryContainer,
    secondary = SquirrelSecondary,
    onSecondary = Color.White,
    secondaryContainer = SquirrelSecondaryContainer,
    onSecondaryContainer = SquirrelOnSecondaryContainer,
    tertiary = SquirrelTertiary,
    onTertiary = Color.White,
    tertiaryContainer = SquirrelTertiaryContainer,
    onTertiaryContainer = SquirrelOnTertiaryContainer,
    error = SquirrelError,
    onError = Color.White,
    errorContainer = SquirrelErrorContainer,
    onErrorContainer = SquirrelOnErrorContainer,
    background = SquirrelBackground,
    onBackground = SquirrelOnSurface,
    surface = SquirrelSurface,
    onSurface = SquirrelOnSurface,
    surfaceVariant = SquirrelSurfaceContainer,
    onSurfaceVariant = SquirrelOnSurfaceVariant,
    surfaceContainerLowest = SquirrelSurface,
    surfaceContainerLow = SquirrelSurface,
    surfaceContainer = SquirrelSurfaceContainer,
    surfaceContainerHigh = SquirrelSurfaceHigh,
    outline = SquirrelOutline,
    outlineVariant = SquirrelOutlineVariant,
)

@Immutable
data class MiniClientPalette(
    val folderContainer: Color,
    val folderIcon: Color,
    val fileContainer: Color,
    val fileIcon: Color,
    val primaryBorder: Color,
    val verifiedBorder: Color,
    val errorBorder: Color,
    val navActiveContainer: Color,
)

private val AyuDarkPalette = MiniClientPalette(
    folderContainer = AyuPrimaryContainer,
    folderIcon = AyuPrimary,
    fileContainer = AyuSurfaceContainer,
    fileIcon = AyuFileIcon,
    primaryBorder = AyuPrimaryBorder,
    verifiedBorder = AyuVerifiedBorder,
    errorBorder = AyuErrorBorder,
    navActiveContainer = AyuSurfaceHigh,
)

private val SquirrelLightPalette = MiniClientPalette(
    folderContainer = SquirrelSecondaryContainer,
    folderIcon = SquirrelSecondary,
    fileContainer = SquirrelSurfaceContainer,
    fileIcon = SquirrelFileIcon,
    primaryBorder = SquirrelPrimaryBorder,
    verifiedBorder = SquirrelVerifiedBorder,
    errorBorder = SquirrelErrorBorder,
    navActiveContainer = SquirrelPrimaryContainer,
)

val LocalMiniClientPalette = staticCompositionLocalOf { AyuDarkPalette }

object MiniClientTheme {
    val palette: MiniClientPalette
        @Composable
        @ReadOnlyComposable
        get() = LocalMiniClientPalette.current
}

val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun MiniClientTheme(themeMode: ThemeMode = ThemeMode.SYSTEM, content: @Composable () -> Unit) {
    val isDark = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
    }

    // The system bars follow the app's theme, which can differ from the device's.
    val window = LocalActivity.current?.window
    if (window != null) {
        SideEffect {
            val bars = WindowCompat.getInsetsController(window, window.decorView)
            bars.isAppearanceLightStatusBars = !isDark
            bars.isAppearanceLightNavigationBars = !isDark
        }
    }

    CompositionLocalProvider(
        LocalMiniClientPalette provides if (isDark) AyuDarkPalette else SquirrelLightPalette,
    ) {
        MaterialTheme(
            colorScheme = if (isDark) AyuDarkColorScheme else SquirrelLightColorScheme,
            typography = Typography,
            shapes = AppShapes,
            content = content,
        )
    }
}
