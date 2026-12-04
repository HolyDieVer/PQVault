package org.pqvault.app

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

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
