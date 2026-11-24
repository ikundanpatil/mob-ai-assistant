package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density

private val MobDarkColorScheme = darkColorScheme(
    primary = MobAccentLavender,
    onPrimary = MobInkOnAccent,
    primaryContainer = MobNavIndicator,
    onPrimaryContainer = MobTextPrimary,
    secondary = MobAccentLavender,
    onSecondary = MobInkOnAccent,
    tertiary = MobAccentCyan,
    onTertiary = MobInkOnAccent,
    background = MobBackgroundBlack,
    onBackground = MobTextPrimary,
    surface = MobSurface,
    onSurface = MobTextPrimary,
    surfaceVariant = MobElevatedSurface,
    onSurfaceVariant = MobTextSecondary,
    outline = MobDivider,
    error = MobError,
    errorContainer = MobErrorContainer,
    onErrorContainer = MobError
)

@Composable
fun MobTheme(
    textScaleFactor: Float = 1.0f,
    content: @Composable () -> Unit
) {
    val currentDensity = LocalDensity.current
    // Preserve native Android system fontScale and apply MOB's accessibility preset once without capping.
    val combinedDensity = Density(
        density = currentDensity.density,
        fontScale = currentDensity.fontScale * textScaleFactor
    )

    CompositionLocalProvider(LocalDensity provides combinedDensity) {
        MaterialTheme(
            colorScheme = MobDarkColorScheme,
            typography = MobTypography,
            content = content
        )
    }
}
