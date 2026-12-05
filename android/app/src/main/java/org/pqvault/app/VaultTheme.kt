package org.pqvault.app

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.ColorScheme
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp

internal fun vaultColorScheme(dark: Boolean) = if (dark) darkColorScheme(
    primary = Color(0xFF82DDB7), onPrimary = Color(0xFF003825),
    background = Color(0xFF101923), surface = Color(0xFF17222E),
    onBackground = Color(0xFFE8EEF4), onSurface = Color(0xFFE8EEF4),
    onSurfaceVariant = Color(0xFFB9C7D5)
) else lightColorScheme(
    primary = Color(0xFF006B4A), onPrimary = Color.White,
    background = Color(0xFFF6F8FA), surface = Color.White,
    onBackground = Color(0xFF182B3C), onSurface = Color(0xFF182B3C),
    onSurfaceVariant = Color(0xFF43566A)
)

private val lightVaultColors = vaultColorScheme(false)
private val darkVaultColors = vaultColorScheme(true)

@Composable
internal fun animatedVaultColorScheme(dark: Boolean): ColorScheme {
    val progress by animateFloatAsState(if (dark) 1f else 0f, vaultEnterSpec, label = "vault theme")
    return interpolateVaultColorScheme(progress)
}

internal fun interpolateVaultColorScheme(progress: Float): ColorScheme {
    if (progress == 0f) return lightVaultColors
    if (progress == 1f) return darkVaultColors
    val from = lightVaultColors
    val to = darkVaultColors
    return from.copy(
        primary = lerp(from.primary, to.primary, progress),
        onPrimary = lerp(from.onPrimary, to.onPrimary, progress),
        primaryContainer = lerp(from.primaryContainer, to.primaryContainer, progress),
        onPrimaryContainer = lerp(from.onPrimaryContainer, to.onPrimaryContainer, progress),
        inversePrimary = lerp(from.inversePrimary, to.inversePrimary, progress),
        secondary = lerp(from.secondary, to.secondary, progress),
        onSecondary = lerp(from.onSecondary, to.onSecondary, progress),
        secondaryContainer = lerp(from.secondaryContainer, to.secondaryContainer, progress),
        onSecondaryContainer = lerp(from.onSecondaryContainer, to.onSecondaryContainer, progress),
        tertiary = lerp(from.tertiary, to.tertiary, progress),
        onTertiary = lerp(from.onTertiary, to.onTertiary, progress),
        tertiaryContainer = lerp(from.tertiaryContainer, to.tertiaryContainer, progress),
        onTertiaryContainer = lerp(from.onTertiaryContainer, to.onTertiaryContainer, progress),
        background = lerp(from.background, to.background, progress),
        onBackground = lerp(from.onBackground, to.onBackground, progress),
        surface = lerp(from.surface, to.surface, progress),
        onSurface = lerp(from.onSurface, to.onSurface, progress),
        surfaceVariant = lerp(from.surfaceVariant, to.surfaceVariant, progress),
        onSurfaceVariant = lerp(from.onSurfaceVariant, to.onSurfaceVariant, progress),
        surfaceTint = lerp(from.surfaceTint, to.surfaceTint, progress),
        inverseSurface = lerp(from.inverseSurface, to.inverseSurface, progress),
        inverseOnSurface = lerp(from.inverseOnSurface, to.inverseOnSurface, progress),
        error = lerp(from.error, to.error, progress),
        onError = lerp(from.onError, to.onError, progress),
        errorContainer = lerp(from.errorContainer, to.errorContainer, progress),
        onErrorContainer = lerp(from.onErrorContainer, to.onErrorContainer, progress),
        outline = lerp(from.outline, to.outline, progress),
        outlineVariant = lerp(from.outlineVariant, to.outlineVariant, progress),
        scrim = lerp(from.scrim, to.scrim, progress),
        surfaceBright = lerp(from.surfaceBright, to.surfaceBright, progress),
        surfaceDim = lerp(from.surfaceDim, to.surfaceDim, progress),
        surfaceContainer = lerp(from.surfaceContainer, to.surfaceContainer, progress),
        surfaceContainerHigh = lerp(from.surfaceContainerHigh, to.surfaceContainerHigh, progress),
        surfaceContainerHighest = lerp(from.surfaceContainerHighest, to.surfaceContainerHighest, progress),
        surfaceContainerLow = lerp(from.surfaceContainerLow, to.surfaceContainerLow, progress),
        surfaceContainerLowest = lerp(from.surfaceContainerLowest, to.surfaceContainerLowest, progress),
    )
}
