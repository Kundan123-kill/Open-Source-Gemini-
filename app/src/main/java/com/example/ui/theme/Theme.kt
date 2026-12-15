package com.example.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import com.example.model.ThemeMode

private val LightColors = lightColorScheme(
    primary = NexaAccentBlue,
    onPrimary = NexaOnAccent,
    primaryContainer = NexaAccentContainerLight,
    onPrimaryContainer = NexaAccentBlue,
    secondary = NexaLightTextSecondary,
    onSecondary = NexaOnAccent,
    secondaryContainer = NexaLightSurfaceElevated,
    onSecondaryContainer = NexaLightTextPrimary,
    background = NexaLightBackground,
    onBackground = NexaLightTextPrimary,
    surface = NexaLightSurface,
    onSurface = NexaLightTextPrimary,
    surfaceVariant = NexaLightSurfaceElevated,
    onSurfaceVariant = NexaLightTextSecondary,
    outline = NexaLightBorder,
    outlineVariant = NexaLightBorder,
    error = NexaError,
    onError = NexaOnAccent
)

private val DarkColors = darkColorScheme(
    primary = NexaAccentBlue,
    onPrimary = NexaOnAccent,
    primaryContainer = NexaAccentContainerDark,
    onPrimaryContainer = NexaDarkTextPrimary,
    secondary = NexaDarkTextSecondary,
    onSecondary = NexaDarkBackground,
    secondaryContainer = NexaDarkSurfaceElevated,
    onSecondaryContainer = NexaDarkTextPrimary,
    background = NexaDarkBackground,
    onBackground = NexaDarkTextPrimary,
    surface = NexaDarkSurface,
    onSurface = NexaDarkTextPrimary,
    surfaceVariant = NexaDarkSurfaceElevated,
    onSurfaceVariant = NexaDarkTextSecondary,
    outline = NexaDarkBorder,
    outlineVariant = NexaDarkBorder,
    error = NexaError,
    onError = NexaOnAccent
)

val NexaShapes = Shapes(
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

@Composable
fun NexaTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    content: @Composable () -> Unit
) {
    val isDark = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = !isDark
            WindowCompat.getInsetsController(window, view).isAppearanceLightNavigationBars = !isDark
        }
    }

    MaterialTheme(
        colorScheme = if (isDark) DarkColors else LightColors,
        typography = NexaTypography,
        shapes = NexaShapes,
        content = content
    )
}
