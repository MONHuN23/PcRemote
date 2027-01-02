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

    val More = glyph("More", fill = circle(5f, 12f, 1.6f) + circle(12f, 12f, 1.6f) + circle(19f, 12f, 1.6f))
    val Browser = glyph("Browser", box(2f, 4f, 20f, 16f, 3f) + "M2 9h20M6 6.5h1")
    val Menu = glyph("Menu", "M4 6h16M4 12h16M4 18h16")
    val Download = glyph("Download", "M12 3v12M6 9l6 6 6-6M4 17v4h16v-4")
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
    val Displays = glyph("Displays", box(2f, 3f, 20f, 14f, 2f) + "M8 21h8M12 21v-4")
    val Tv = glyph("TV", box(2f, 7f, 20f, 15f, 2f) + "M17 2l-5 5-5-5")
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
    val Search = glyph("Search", LENS)
    val Link = glyph("Address bar", "M10 13a5 5 0 0 0 7.54.54l3-3a5 5 0 0 0-7.07-7.07l-1.72 1.71" +
        "M14 11a5 5 0 0 0-7.54-.54l-3 3a5 5 0 0 0 7.07 7.07l1.71-1.71")
    val Zoom = glyph("Zoom", LENS + "M8 10.5h5M10.5 8v5")
    val ZoomOut = glyph("Zoom out", LENS + "M8 10.5h5")
    val ZoomOff = glyph("Zoom off", LENS + "M8.7 8.7l3.6 3.6M12.3 8.7l-3.6 3.6")

    val Controls = glyph("Controls", "M21 5h-7M10 5H3M21 12h-9M8 12H3M21 19h-5M12 19H3M14 3v4M8 10v4M16 17v4")
    val Windows = glyph("Windows", box(2f, 4f, 20f, 16f, 2f) + "M10 4v4M2 8h20M6 4v4")
    val Minimize = glyph("Minimize", "M4 18h16")
    val Restore = glyph("Restore", box(13f, 13f, 9f, 9f, 2f) +
        "M9 16a2 2 0 0 1-2-2V9a2 2 0 0 1 2-2h5a2 2 0 0 1 2 2M4 11a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h5a2 2 0 0 1 2 2")
    val Power = glyph("Power", "M12 3v8.5M7 6.3a8 8 0 1 0 10 0")
    val Lock = glyph("Lock", box(3f, 11f, 18f, 11f, 2f) + "M7 11V7a5 5 0 0 1 10 0v4")
    val LockOpen = glyph("Lock open", box(3f, 11f, 18f, 11f, 2f) + "M7 11V7a5 5 0 0 1 9.9-1")
    val Sleep = glyph("Sleep", "M20.985 12.486a9 9 0 1 1-9.473-9.472c.405-.022.617.46.402.803a6 6 0 0 0 8.268 8.268c.344-.215.825-.004.803.401")
    val Timer = glyph("Timer", circle(12f, 14f, 8f) + "M10 2h4M12 14l3-3")
    val Restart = glyph("Restart", "M3 12a9 9 0 0 1 9-9a9.75 9.75 0 0 1 6.74 2.74L21 8M21 3v5h-5M21 12a9 9 0 0 1-9 9" +
        "a9.75 9.75 0 0 1-6.74-2.74L3 16M8 16H3v5")
    val ChevronRight = glyph("Chevron right", "M9 18l6-6-6-6")
    val Check = glyph("Check", "M20 6L9 17l-5-5")
    val Plus = glyph("Plus", "M5 12h14M12 5v14")
    val Pencil = glyph("Pencil", "M21.174 6.812a1 1 0 0 0-3.986-3.987L3.842 16.174a2 2 0 0 0-.5.83l-1.321 4.352a.5.5 0 0 0 .623.622" +
        "l4.353-1.32a2 2 0 0 0 .83-.497zM15 5l4 4")
    val Trash = glyph("Trash", "M10 11v6M14 11v6M19 6v14a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V6M3 6h18M8 6V4a2 2 0 0 1 2-2h4a2 2 0 0 1 2 2v2")
    val Stack = glyph("Previous app", "M4 10c-1.1 0-2-.9-2-2V4c0-1.1.9-2 2-2h4c1.1 0 2 .9 2 2M10 16c-1.1 0-2-.9-2-2v-4c0-1.1.9-2 2-2h4" +
        "c1.1 0 2 .9 2 2" + box(14f, 14f, 8f, 8f, 2f))
    val Launch = glyph("Launch", "M7 7h10v10M7 17L17 7")
    val Clock = glyph("Clock", circle(12f, 12f, 10f) + "M12 6v6l4 2")
    val Cinema = glyph("Cinema", "M12.296 3.464l3.02 3.956M20.2 6L3 11l-.9-2.4c-.3-1.1.3-2.2 1.3-2.5l13.5-4c1.1-.3 2.2.3 2.5 1.3z" +
        "M3 11h18v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2zM6.18 5.276l3.1 3.899")
    val Sun = glyph("Sun", circle(12f, 12f, 4f) + "M12 2v2M12 20v2M4.93 4.93l1.41 1.41M17.66 17.66l1.41 1.41M2 12h2M20 12h2" +
        "M6.34 17.66l-1.41 1.41M19.07 4.93l-1.41 1.41")
    val Star = glyph("Star", "M11.525 2.295a.53.53 0 0 1 .95 0l2.31 4.679a2.12 2.12 0 0 0 1.595 1.16l5.166.756a.53.53 0 0 1 .294.904" +
        "l-3.736 3.638a2.12 2.12 0 0 0-.611 1.878l.882 5.14a.53.53 0 0 1-.771.56l-4.618-2.428a2.12 2.12 0 0 0-1.973 0" +
        "L6.396 21.01a.53.53 0 0 1-.77-.56l.881-5.139a2.12 2.12 0 0 0-.611-1.879L2.16 9.795a.53.53 0 0 1 .294-.906" +
        "l5.165-.755a2.12 2.12 0 0 0 1.597-1.16z")
    val Settings = glyph("Settings", "M9.671 4.136a2.34 2.34 0 0 1 4.659 0a2.34 2.34 0 0 0 3.319 1.915a2.34 2.34 0 0 1 2.33 4.033" +
        "a2.34 2.34 0 0 0 0 3.831a2.34 2.34 0 0 1-2.33 4.033a2.34 2.34 0 0 0-3.319 1.915a2.34 2.34 0 0 1-4.659 0" +
        "a2.34 2.34 0 0 0-3.32-1.915a2.34 2.34 0 0 1-2.33-4.033a2.34 2.34 0 0 0 0-3.831A2.34 2.34 0 0 1 6.35 6.051" +
        "a2.34 2.34 0 0 0 3.319-1.915" + circle(12f, 12f, 3f))
    val Apps = glyph("Apps", box(3f, 3f, 7f, 7f, 1f) + box(14f, 3f, 7f, 7f, 1f) + box(14f, 14f, 7f, 7f, 1f) + box(3f, 14f, 7f, 7f, 1f))
    val Layers = glyph("Layers", "M12.83 2.18a2 2 0 0 0-1.66 0L2.6 6.08a1 1 0 0 0 0 1.83l8.58 3.91a2 2 0 0 0 1.66 0l8.58-3.9" +
        "a1 1 0 0 0 0-1.83zM2 12a1 1 0 0 0 .58.91l8.6 3.91a2 2 0 0 0 1.65 0l8.58-3.9A1 1 0 0 0 22 12" +
        "M2 17a1 1 0 0 0 .58.91l8.6 3.91a2 2 0 0 0 1.65 0l8.58-3.9A1 1 0 0 0 22 17")
    val Wifi = glyph("Wi-Fi", "M12 20h.01M2 8.82a15 15 0 0 1 20 0M5 12.859a10 10 0 0 1 14 0M8.5 16.429a5 5 0 0 1 7 0")

    val Route = glyph("Route", circle(6f, 19f, 3f) + "M9 19h8.5a3.5 3.5 0 0 0 0-7h-11a3.5 3.5 0 0 1 0-7H15" + circle(18f, 5f, 3f))
    val Loader = glyph("Loader", "M21 12a9 9 0 1 1-6.219-8.56")
    val Help = glyph("Help", circle(12f, 12f, 10f) + "M9.09 9a3 3 0 0 1 5.83 1c0 2-3 3-3 3m.08 4h.01")

    /** The PC's cursor: filled for the display map, an outline on the touchpad. */
    const val POINTER = "M4.037 4.688a.495.495 0 0 1 .651-.651l16 6.5a.5.5 0 0 1-.063.947l-6.124 1.58a2 2 0 0 0-1.438 1.435" +
        "l-1.579 6.126a.5.5 0 0 1-.947.063z"

    private fun circle(x: Float, y: Float, r: Float) =
        "M${x - r} ${y}a$r $r 0 1 0 ${2 * r} 0a$r $r 0 1 0 ${-2 * r} 0"

    /** A rounded rectangle. */
    private fun box(x: Float, y: Float, w: Float, h: Float, r: Float) =
        "M${x + r} ${y}h${w - 2 * r}a$r $r 0 0 1 $r ${r}v${h - 2 * r}a$r $r 0 0 1 ${-r} ${r}h${-(w - 2 * r)}" +
            "a$r $r 0 0 1 ${-r} ${-r}v${-(h - 2 * r)}a$r $r 0 0 1 $r ${-r}z"

    private fun glyph(name: String, line: String = "", fill: String = "", width: Float = 1.85f): ImageVector {
        val ink = SolidColor(Color.Black)
        return ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            if (fill.isNotEmpty()) addPath(PathParser().parsePathString(fill).toNodes(), fill = ink)
            if (line.isNotEmpty()) addPath(PathParser().parsePathString(line).toNodes(), stroke = ink,
                strokeLineWidth = width, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
        }.build()
    }
}
