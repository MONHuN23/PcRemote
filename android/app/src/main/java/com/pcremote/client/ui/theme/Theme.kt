package com.pcremote.client.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color

val OledBackground = Color(0xFF090B10)
val SlateSurface = Color(0xFF11151E)
val SlateSurfaceVariant = Color(0xFF1A202E)
val ButtonSurface = Color(0xFF273145)
val SlateBorder = Color(0xFF30394B)
val AccentBlue = Color(0xFF5CA9FF)
val TextPrimary = Color(0xFFE6EAF2)
val TextSecondary = Color(0xFF98A4BC)

val StatusConnectedColor = Color(0xFF4ADE80)
val StatusConnectingColor = Color(0xFFFBBF24)
val StatusErrorColor = Color(0xFFFB7185)
val StatusDisconnectedColor = TextSecondary
val Pad = Color(0xFF0D111A)
val FieldEdge = Color(0xFF72839F)
val DisabledInk = Color(0xFF8390A8)
val Selected = Color(0xFF1A3557)
val OnSelected = TextPrimary
val OnAccent = Color(0xFF06162A)
val PressBlue = Color(0xFF4898ED)
val HintDot = Color(0xFF64D2FF)
val PanelSurface = Color(0xFF151A24)
val ControlSurface = Color(0xFF202735)
val WarningColor = Color(0xFFD8AD65)
val OnSelectedBlue = Color(0xFFD6E8FF)
val SelectedBorder = Color(0xFF385B83)
val BrightnessDivider = Color(0xFF35445A)
val DisplayDetailText = Color(0xFFA9B6CA)
val StatusNoteBlue = Color(0xFF8BC4FF)
val GrabHandle = Color(0xFF586579)
val TransferBorder = Color(0xFF3A4965)
val WarningText = Color(0xFFB2BDCF)

private fun type(size: Int, line: Int, weight: FontWeight = FontWeight.Normal) =
    TextStyle(fontSize = size.sp, lineHeight = line.sp, fontWeight = weight, fontFeatureSettings = "tnum")

val Title = type(24, 32, FontWeight.Bold).copy(letterSpacing = (-0.3).sp)
val Section = type(17, 24, FontWeight.SemiBold)
val Body = type(16, 22)
val Action = Body
val Detail = type(13, 18)
val Compact = type(13, 18, FontWeight.Medium)
val Category = type(12, 16, FontWeight.SemiBold)

private val PcRemoteDarkColorScheme = darkColorScheme(
    primary = AccentBlue,
    onPrimary = OnAccent,
    primaryContainer = Selected,
    onPrimaryContainer = OnSelected,
    secondary = Color(0xFF8AA4C8),
    onSecondary = Color(0xFF0D1726),
    secondaryContainer = Selected,
    onSecondaryContainer = TextPrimary,
    tertiary = Color(0xFF64D2FF),
    onTertiary = Color(0xFF061D29),
    background = OledBackground,
    onBackground = TextPrimary,
    surface = SlateSurface,
    onSurface = TextPrimary,
    surfaceVariant = SlateSurfaceVariant,
    onSurfaceVariant = TextSecondary,
    surfaceContainerLowest = OledBackground,
    surfaceContainerLow = Pad,
    surfaceContainer = SlateSurface,
    surfaceContainerHigh = SlateSurfaceVariant,
    surfaceContainerHighest = ButtonSurface,
    outline = FieldEdge,
    outlineVariant = SlateBorder,
    error = StatusErrorColor,
    onError = Color(0xFF2C060B),
    errorContainer = SlateSurfaceVariant,
    onErrorContainer = StatusErrorColor,
)

@Composable
fun PcRemoteTheme(
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = PcRemoteDarkColorScheme,
        typography = Typography(titleLarge = Title, titleMedium = Section, bodyLarge = Body,
            bodyMedium = Body, bodySmall = Detail, labelLarge = Action, labelMedium = Compact),
    ) {
        CompositionLocalProvider(LocalContentColor provides TextPrimary, content = content)
    }
}
