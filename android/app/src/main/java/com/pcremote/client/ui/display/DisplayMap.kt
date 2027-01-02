package com.pcremote.client.ui.display

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pcremote.client.protocol.CursorMessage
import com.pcremote.client.protocol.DisplayInfo
import com.pcremote.client.ui.canAct
import com.pcremote.client.ui.theme.*
import kotlin.math.max
import kotlin.math.roundToInt

/** Display rectangles scaled into a [width] x [height] box, keeping the desktop's shape. */
fun layoutRects(displays: List<DisplayInfo>, width: Float, height: Float, gap: Float = 4f): List<Rect> {
    if (displays.isEmpty() || width <= 0f || height <= 0f) return emptyList()
    val left = displays.minOf { it.x.toLong() }
    val top = displays.minOf { it.y.toLong() }
    val right = displays.maxOf { it.x.toLong() + it.width }
    val bottom = displays.maxOf { it.y.toLong() + it.height }
    val scale = minOf(width / max(1L, right - left), height / max(1L, bottom - top))
    val offsetX = (width - (right - left) * scale) / 2f
    val offsetY = (height - (bottom - top) * scale) / 2f
    return displays.map { d ->
        val l = offsetX + (d.x - left) * scale
        val t = offsetY + (d.y - top) * scale
        Rect(l + gap / 2, t + gap / 2, l + d.width * scale - gap / 2, t + d.height * scale - gap / 2)
    }
}

private val tileShape = RoundedCornerShape(6.dp)
private val GAP = 4.dp

/**
 * The desktop as Windows arranges it: the selected display is lit, the locked one has a thick edge,
 * a bar marks the primary one, and the arrow is where the PC's cursor is right now.
 */
@Composable
internal fun DisplayMap(
    displays: List<DisplayInfo>,
    selectedId: String?,
    locked: String?,
    cursor: () -> CursorMessage?,
    onTap: (String) -> Unit,
    onRename: (String) -> Unit,
) {
    val currentDisplays by rememberUpdatedState(displays)
    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnRename by rememberUpdatedState(onRename)
    val currentCursor by rememberUpdatedState(cursor)
    val canRename = displays.any { it.canRename }
    val usable by rememberUpdatedState(canAct())
    val selectedIndex = displays.indexOfFirst { it.id == selectedId }
    val arrowOn by remember { derivedStateOf { pointerPlace(currentCursor(), currentDisplays)?.index } }
    val arrow = rememberPointer()
    val mapDescription = if (displays.size == 1) {
        "Display arrangement: 1 display. Tap to move the cursor there."
    } else if (selectedIndex >= 0) {
        "Display arrangement: ${displays.size} displays, display ${selectedIndex + 1} selected. Tap a screen to select and move the cursor there."
    } else {
        "Display arrangement: ${displays.size} displays. Tap a screen to select and move the cursor there."
    }
    MapLayout(displays, Modifier
        .testTag("display_map")
        .semantics { contentDescription = mapDescription }
        .drawWithContent {
            drawContent()
            val place = pointerPlace(currentCursor(), currentDisplays) ?: return@drawWithContent
            val rect = layoutRects(currentDisplays, size.width, size.height, GAP.toPx()).getOrNull(place.index) ?: return@drawWithContent
            pcPointer(arrow, Offset(rect.left + rect.width * place.x, rect.top + rect.height * place.y), 18.dp)
        }
        .pointerInput(canRename) {
            fun displayAt(pos: Offset): DisplayInfo? {
                val rects = layoutRects(currentDisplays, size.width.toFloat(), size.height.toFloat(), GAP.toPx())
                return currentDisplays.getOrNull(rects.indexOfFirst { it.contains(pos) })
            }
            detectTapGestures(
                onTap = { pos -> displayAt(pos)?.let { if (usable) currentOnTap(it.id) } },
                onLongPress = if (canRename) {
                    { pos -> displayAt(pos)?.takeIf { it.canRename }?.let { currentOnRename(it.id) } }
                } else {
                    null
                },
            )
        }) { index, display ->
        val isSelected = display.id == selectedId
        val isLocked = display.id == locked
        Tile(index, display, isSelected, if (isLocked) 3 else if (isSelected) 2 else 1, corner = arrowOn == index,
            Modifier.testTag("display_map_$index").semantics(mergeDescendants = true) {
                contentDescription = "${index + 1} · ${display.label}"
                selected = isSelected
                role = Role.Button
                if (isLocked) stateDescription = "Locked"
                if (!usable) disabled()
                onClick(label = "Select and jump to ${display.label}") {
                    onTap(display.id)
                    true
                }
                if (display.canRename) {
                    onLongClick(label = "Rename ${display.label}") {
                        onRename(display.id)
                        true
                    }
                }
            })
    }
}

/** An arrangement, only to look at. */
@Composable
internal fun LayoutMap(displays: List<DisplayInfo>, what: String, tag: String) {
    val primary = displays.firstOrNull { it.primary }?.label
    MapLayout(displays, Modifier.testTag(tag).clearAndSetSemantics {
        contentDescription = "$what: " + displays.joinToString(", ") { it.label } +
            if (primary != null) ". $primary is the primary display" else ""
    }) { index, display -> Tile(index, display, lit = false, edge = 1, corner = false, Modifier) }
}

@Composable
private fun Tile(index: Int, display: DisplayInfo, lit: Boolean, edge: Int, corner: Boolean, modifier: Modifier) {
    Box(
        modifier.background(if (lit) Selected else MapDisplay, tileShape)
            .border(if (edge == 1) 1.5.dp else edge.dp, if (edge > 1) AccentBlue else MapEdge, tileShape),
        if (corner) Alignment.TopStart else Alignment.Center,
    ) {
        // Out of the arrow's way.
        Text("${index + 1}", if (corner) Modifier.padding(start = 8.dp, top = 3.dp) else Modifier, TextPrimary,
            style = if (corner) Compact.copy(fontSize = 14.sp) else Body.copy(fontSize = 17.sp), maxLines = 1)
        if (display.primary) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp).size(20.dp, 3.dp)
            .background(AccentBlue, RoundedCornerShape(4.dp)))
    }
}

/** [modifier] is for the part the displays are drawn in, without its edge. */
@Composable
private fun MapLayout(displays: List<DisplayInfo>, modifier: Modifier, tile: @Composable (Int, DisplayInfo) -> Unit) = Layout(
    content = { displays.forEachIndexed { index, display -> tile(index, display) } },
    modifier = Modifier.fillMaxWidth().background(MapSurface, RoundedCornerShape(16.dp)).padding(horizontal = 6.dp, vertical = 10.dp)
        .height(92.dp).then(modifier),
) { tiles, constraints ->
    val rects = layoutRects(displays, constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat(), GAP.toPx())
    val placed = rects.zip(tiles).map { (rect, tile) ->
        tile.measure(Constraints.fixed(max(0, rect.width.roundToInt()), max(0, rect.height.roundToInt())))
    }
    layout(constraints.maxWidth, constraints.maxHeight) {
        placed.forEachIndexed { index, tile -> tile.place(rects[index].left.roundToInt(), rects[index].top.roundToInt()) }
    }
}
