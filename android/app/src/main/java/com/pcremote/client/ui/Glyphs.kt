package com.pcremote.client.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/** The media controls' own icons: one line weight, so buttons beside each other match. */
internal object Glyphs {
    private const val SPEAKER = "M4 9.5v5h3.5L12 18.5v-13L7.5 9.5z"

    val ArrowLeft = glyph("Arrow left", "M19 12H5M11 6l-6 6 6 6")
    val ArrowRight = glyph("Arrow right", "M5 12h14M13 6l6 6-6 6")
    val ArrowUp = glyph("Arrow up", "M12 19V5M6 11l6-6 6 6")
    val ArrowDown = glyph("Arrow down", "M12 5v14M6 13l6 6 6-6")
    val ChevronUp = glyph("Chevron up", "M6 15l6-6 6 6")
    val ChevronDown = glyph("Chevron down", "M6 9l6 6 6-6")
    val VolumeDown = glyph("Volume down", "M16 12h5", SPEAKER)
    val VolumeMute = glyph("Volume mute", "M16 9.5l5 5M21 9.5l-5 5", SPEAKER)
    val VolumeUp = glyph("Volume up", "M16 12h5M18.5 9.5v5", SPEAKER)
    val Keyboard = glyph("Keyboard", "M5 5.5h14a2.5 2.5 0 0 1 2.5 2.5v8a2.5 2.5 0 0 1-2.5 2.5H5A2.5 2.5 0 0 1 2.5 16V8A2.5 2.5 0 0 1 5 5.5z" +
        "M6.5 9.5h.01M10 9.5h.01M13.5 9.5h.01M17.3 9.5h.01M6.5 12.5h.01M10 12.5h.01M13.5 12.5h.01M17.3 12.5h.01M9 15.5h6")
    val Displays = glyph("Displays", "M5 4h14a2 2 0 0 1 2 2v8.5a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2zM12 16.5V20M8.5 20h7")
    val Media = glyph("Media", circle(12f, 12f, 9f), "M10 8.5v7l5.5-3.5z")
    val Video = glyph("Video", "M5 4.5h14a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-9a2 2 0 0 1 2-2zM8 21h8",
        "M10.3 8.3v5.4l4.4-2.7z")
    val Close = glyph("Close", "M6 6l12 12M18 6 6 18")
    val Play = glyph("Play", fill = "M8 5.2v13.6L19 12z")
    val Pause = glyph("Pause", "M8.5 5.5v13M15.5 5.5v13", width = 3.4f)
    val Previous = glyph("Previous", "M6 6v12", "M18 6v12l-9-6z")
    val Next = glyph("Next", "M18 6v12", "M6 6v12l9-6z")
    val Back15 = glyph("Back 15 seconds", "M4.5 12.5a7.5 7.5 0 1 0 3-6M7.5 2.5v4h4")
    val Forward15 = glyph("Forward 15 seconds", "M19.5 12.5a7.5 7.5 0 1 1-3-6M16.5 2.5v4h-4")
    val Fullscreen = glyph("Enter fullscreen", "M4 9V5.5A1.5 1.5 0 0 1 5.5 4H9M15 4h3.5A1.5 1.5 0 0 1 20 5.5V9" +
        "M20 15v3.5a1.5 1.5 0 0 1-1.5 1.5H15M9 20H5.5A1.5 1.5 0 0 1 4 18.5V15")
    val FullscreenExit = glyph("Exit fullscreen", "M9 4v3.5A1.5 1.5 0 0 1 7.5 9H4M20 9h-3.5A1.5 1.5 0 0 1 15 7.5V4" +
        "M15 20v-3.5a1.5 1.5 0 0 1 1.5-1.5H20M4 15h3.5A1.5 1.5 0 0 1 9 16.5V20")
    val Jump = glyph("Jump", circle(12f, 12f, 6.5f) + "M12 2.5v3M12 18.5v3M2.5 12h3M18.5 12h3", circle(12f, 12f, 1.8f))
    val DoubleClick = glyph("Double click", "M7.6 13.4a4.2 4.2 0 1 1 5.8-5.8M6 17.2A8 8 0 1 1 17.2 6",
        "M10.5 10.5l3.6 10 2-4.3 4.4-1.9z")
    private val LENS = circle(10.5f, 10.5f, 6.5f) + "M15.5 15.5 20.5 20.5"
    val Zoom = glyph("Zoom", LENS + "M8 10.5h5M10.5 8v5")
    val ZoomOut = glyph("Zoom out", LENS + "M8 10.5h5")
    val ZoomOff = glyph("Zoom off", LENS + "M8.7 8.7l3.6 3.6M12.3 8.7l-3.6 3.6")

    val Controls = glyph("Controls", "M21 5h-7M10 5H3M21 12h-9M8 12H3M21 19h-5M12 19H3M14 3v4M8 10v4M16 17v4")
    val Windows = glyph("Windows", "M4 4h16a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2zM2 9h20M10 4v5")
    val Power = glyph("Power", "M12 3v8.5M7 6.3a8 8 0 1 0 10 0")
    val Lock = glyph("Lock", "M7 10.5h10a2 2 0 0 1 2 2V18a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2v-5.5a2 2 0 0 1 2-2z" +
        "M8 10.5V7.5a4 4 0 0 1 8 0v3")
    val Sleep = glyph("Sleep", "M20 14.2A8.3 8.3 0 0 1 9.8 4a8.3 8.3 0 1 0 10.2 10.2z")
    val Timer = glyph("Timer", circle(12f, 13.4f, 7.8f) + "M9.6 2.6h4.8M12 9.2v4.2l2.6 2")
    val Restart = glyph("Restart", "M19.5 12.5a7.5 7.5 0 1 1-2.2-5.8L19.5 9M19.5 4.5V9H15")

    private fun circle(x: Float, y: Float, r: Float) =
        "M${x - r} ${y}a$r $r 0 1 0 ${2 * r} 0a$r $r 0 1 0 ${-2 * r} 0"

    private fun glyph(name: String, line: String = "", fill: String = "", width: Float = 1.9f): ImageVector {
        val ink = SolidColor(Color.Black)
        return ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            if (fill.isNotEmpty()) addPath(PathParser().parsePathString(fill).toNodes(), fill = ink)
            if (line.isNotEmpty()) addPath(PathParser().parsePathString(line).toNodes(), stroke = ink,
                strokeLineWidth = width, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
        }.build()
    }
}
