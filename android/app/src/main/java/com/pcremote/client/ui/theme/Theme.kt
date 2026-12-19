package com.pcremote.client.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val OledBackground = Color(0xFF090B10)
val SlateSurface = Color(0xFF11151E)
val SlateSurfaceVariant = Color(0xFF1A202E)
val SlateBorder = Color(0xFF273145)
val AccentBlue = Color(0xFF5CA9FF)
val TextPrimary = Color(0xFFE6EAF2)
val TextSecondary = Color(0xFF98A4BC)

val StatusConnectedColor = Color(0xFF4ADE80)
val StatusConnectingColor = Color(0xFFFBBF24)
val StatusErrorColor = Color(0xFFFF6B7A)
val StatusDisconnectedColor = Color(0xFF64748B)

private val PcRemoteDarkColorScheme = darkColorScheme(
    primary = AccentBlue,
    onPrimary = Color(0xFF06162A),
    primaryContainer = Color(0xFF1A3557),
    onPrimaryContainer = Color(0xFFD6E8FF),
    secondary = Color(0xFF8AA4C8),
    onSecondary = Color(0xFF0D1726),
    secondaryContainer = Color(0xFF1E2738),
    onSecondaryContainer = Color(0xFFD8E3F4),
    tertiary = Color(0xFF64D2FF),
    onTertiary = Color(0xFF061D29),
    background = OledBackground,
    onBackground = TextPrimary,
    surface = SlateSurface,
    onSurface = TextPrimary,
    surfaceVariant = SlateSurfaceVariant,
    onSurfaceVariant = TextSecondary,
    surfaceContainerLowest = OledBackground,
    surfaceContainerLow = Color(0xFF0D1017),
    surfaceContainer = SlateSurface,
    surfaceContainerHigh = SlateSurfaceVariant,
    surfaceContainerHighest = Color(0xFF222A3C),
    outline = SlateBorder,
    outlineVariant = Color(0xFF1D2433),
    error = StatusErrorColor,
    onError = Color(0xFF2C060B),
)

@Composable
fun PcRemoteTheme(
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = PcRemoteDarkColorScheme,
        content = content,
    )
}
