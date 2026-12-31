package com.pcremote.client.ui.display

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.pcremote.client.protocol.CursorMessage
import com.pcremote.client.protocol.DisplayInfo
import com.pcremote.client.ui.Glyphs

/** Where the cursor is: on which of the displays, and how far across (0 to 1) and down. */
internal data class PointerPlace(val index: Int, val x: Float, val y: Float)

/** null when the cursor is on none of [displays], such as just after they changed. */
internal fun pointerPlace(cursor: CursorMessage?, displays: List<DisplayInfo>): PointerPlace? {
    if (cursor == null) return null
    val index = displays.indexOfFirst {
        cursor.x in it.x until it.x + it.width && cursor.y in it.y until it.y + it.height
    }
    val display = displays.getOrNull(index) ?: return null
    return PointerPlace(index, (cursor.x - display.x + .5f) / display.width, (cursor.y - display.y + .5f) / display.height)
}

/** The point of [Glyphs.POINTER] in its 24 × 24 square. */
private const val TIP = 4.1f

@Composable
internal fun rememberPointer(): Path = remember { PathParser().parsePathString(Glyphs.POINTER).toPath() }

/** Draws the PC's cursor with its point at [tip]: a white outline that shows on anything. */
internal fun DrawScope.pcPointer(path: Path, tip: Offset, size: Dp, alpha: Float = 1f) {
    val scale = size.toPx() / 24f
    withTransform({
        translate(tip.x - TIP * scale, tip.y - TIP * scale)
        scale(scale, scale, Offset.Zero)
    }) {
        val round = { width: Float -> Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round) }
        translate(0f, 1f) { drawPath(path, Color.Black.copy(alpha = .55f), alpha, round(4.5f)) }
        drawPath(path, Color(0xFFF7FBFF), alpha, round(1.9f))
    }
}

private inline fun DrawScope.translate(x: Float, y: Float, block: DrawScope.() -> Unit) = withTransform({ translate(x, y) }, block)
