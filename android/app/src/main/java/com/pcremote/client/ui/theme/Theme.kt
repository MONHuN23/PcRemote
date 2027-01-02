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
val AccentBlue = Color(0xFF62AAFF)
val TextPrimary = Color(0xFFEEF1F7)
val TextSecondary = Color(0xFFA3ADC0)

val StatusConnectedColor = Color(0xFF55D98F)
val StatusConnectingColor = Color(0xFFFBBF24)
val StatusErrorColor = Color(0xFFFB7185)
val StatusDisconnectedColor = TextSecondary
val Pad = Color(0xFF10141C)
val PadEdge = Color(0xFF1C2230)
val PadLabel = Color(0xFF7F8AA0)
val FieldEdge = Color(0xFF72839F)
val DisabledInk = Color(0xFF8390A8)
val Selected = Color(0xFF1D3658)
val OnSelected = TextPrimary
val OnAccent = Color(0xFF07172B)
/** Text on a red button. */
val OnDanger = Color(0xFF2C060B)
val PressBlue = Color(0xFF4898ED)
val HintDot = Color(0xFF64D2FF)
val PanelSurface = Color(0xFF151A24)
val ControlSurface = Color(0xFF222A38)
/** The hairline between two buttons that belong together. */
val ControlDivider = Color(0xFF2B3344)
val CardSurface = Color(0xFF1B212D)
/** A card's edge, and the empty part of a slider. */
val CardEdge = Color(0xFF323B4E)
/** Interactive outline border meeting >= 3.0:1 non-text contrast on OLED dark surfaces (F-15). */
val OutlineEdge = Color(0xFF596882)
val SegmentSurface = Color(0xFF0C0F16)
val WarningColor = Color(0xFFF5BE68)
val NoteSurface = Color(0xFF2B261F)
val OnSelectedBlue = Color(0xFFC6DEFF)
val SelectedBorder = Color(0xFF446C97)
val BrightnessDivider = Color(0xFF35445A)
val DisplayDetailText = Color(0xFFA9B6CA)
/** The icon in front of a row. */
val ItemIcon = Color(0xFF91BFF6)
val FieldSurface = Color(0xFF10151E)
val FieldLine = Color(0xFF596882)
val SwitchOff = Color(0xFF596882)
val SwitchThumb = Color(0xFFC0CCDF)
/** Amber words on [NoteSurface]. */
val NoteText = Color(0xFFF4C884)
val MapSurface = Color(0xFF0E1219)
val MapDisplay = Color(0xFF242E3F)
val MapEdge = Color(0xFF49566B)
val ToastSurface = Color(0xFF293E5B)
val ToastEdge = Color(0xFF3C597A)
val ToastText = Color(0xFFE3EFFF)
val StatusNoteBlue = Color(0xFF8FC2FF)
val GroupInk = Color(0xFFA7CFFF)
val FrontEdge = Color(0xFF41648C)
val PairDivider = Color(0xFF425069)
val GrabHandle = Color(0xFF586579)
val TransferBorder = Color(0xFF3A4965)
val WarningText = Color(0xFFB2BDCF)

private fun type(size: Int, line: Int, weight: FontWeight = FontWeight.Normal) =
    TextStyle(fontSize = size.sp, lineHeight = line.sp, fontWeight = weight, fontFeatureSettings = "tnum")

val Title = type(24, 32, FontWeight.Bold).copy(letterSpacing = (-0.3).sp)
/** What plays, in the Media panel. */
val Headline = type(20, 26, FontWeight.SemiBold)
val Section = type(17, 24, FontWeight.SemiBold)
val Body = type(15, 20, FontWeight.Medium)
/** What is typed or chosen. */
val Field = type(16, 22)
val Action = Body
val Detail = type(13, 18)
val Control = type(15, 20, FontWeight.Medium)
val CardTitle = type(14, 20, FontWeight.SemiBold)
val Compact = type(13, 18, FontWeight.Medium)
val Category = type(12, 16, FontWeight.SemiBold).copy(letterSpacing = .7.sp)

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
    onError = OnDanger,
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
