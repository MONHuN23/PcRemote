package com.pcremote.client.ui.display

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.pcremote.client.protocol.DisplayChangeDetail
import com.pcremote.client.protocol.DisplayInfo
import com.pcremote.client.ui.*
import com.pcremote.client.ui.theme.*
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * "Keep this display setup?" in its own window, above the keyboard and every panel. Back means
 * Revert. It stays until the PC has told the outcome: at zero the PC is going back, and only its
 * answer says whether that worked.
 */
@Composable
internal fun DisplayTrialDialog(state: DisplayUiState, onAnswer: (Boolean) -> Unit) {
    val seconds = state.pendingRevertSeconds ?: return
    val waiting = seconds > 0 && state.pendingAnswer == null
    Dialog({ if (waiting) onAnswer(false) }, DialogProperties(dismissOnClickOutside = false,
        usePlatformDefaultWidth = false)) {
        BoxWithConstraints(Modifier.padding(16.dp).widthIn(max = 400.dp).testTag("display_trial")
            .background(SlateSurfaceVariant, RoundedCornerShape(20.dp)).padding(18.dp)) {
            val short = maxHeight < 380.dp
            Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(if (short) 8.dp else 12.dp)) {
                Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState()),
                    Arrangement.spacedBy(if (short) 6.dp else 12.dp)) {
                    Text("Keep this display setup?", Modifier.semantics { heading() }, style = Headline)
                    if (state.pendingListed && state.displays.isNotEmpty()) {
                        if (!short) LayoutMap(state.displays, "New arrangement", "display_trial_map")
                        Text(listOfNotNull(
                            state.displays.firstOrNull { it.primary }?.let { "Primary · ${it.label}" },
                            "${state.displays.size} active",
                            "Windows chose other sizes or positions than the profile has."
                                .takeIf { state.lastResult == "pending" && state.lastDetail == DisplayChangeDetail.ADJUSTED },
                            state.newDefaultFor?.let { "Keep also makes it the primary display of $it." },
                        ).joinToString("\n"), Modifier.testTag("display_trial_summary"), TextSecondary, style = Detail)
                    }
                    Text("Check the screens before keeping. If the picture is missing, wait for the previous setup.",
                        color = TextSecondary, style = Detail)
                }
                Text(
                    when {
                        waiting -> "Reverting in $seconds s"
                        state.pendingAnswer == true -> "Saving…"
                        else -> "Going back…"
                    },
                    // Read out when it changes for good, not every second.
                    Modifier.testTag("display_revert_countdown").then(if (waiting) Modifier else
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite }),
                    StatusNoteBlue, style = Section,
                )
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                    ActionTile("Revert", Modifier.weight(1f).testTag("display_revert"), enabled = waiting,
                        shape = RoundedCornerShape(14.dp)) { onAnswer(false) }
                    ActionTile("Keep", Modifier.weight(1f).testTag("display_keep"), enabled = waiting, primary = true,
                        shape = RoundedCornerShape(14.dp)) { onAnswer(true) }
                }
            }
        }
    }
}

/** An arrangement, only to look at. The bar marks the primary display. */
@Composable
internal fun LayoutMap(displays: List<DisplayInfo>, what: String, tag: String) {
    val primary = displays.firstOrNull { it.primary }?.label
    Layout(
        modifier = Modifier.fillMaxWidth().background(OledBackground, RoundedCornerShape(12.dp)).padding(10.dp)
            .height(88.dp).testTag(tag).clearAndSetSemantics {
                contentDescription = "$what: " + displays.joinToString(", ") { it.label } +
                    if (primary != null) ". $primary is the primary display" else ""
            },
        content = {
            displays.forEachIndexed { index, display ->
                val shape = RoundedCornerShape(4.dp)
                Box(Modifier.background(ButtonSurface, shape).border(1.dp, FieldEdge, shape), Alignment.Center) {
                    Text("${index + 1}", color = TextPrimary, style = Compact, maxLines = 1)
                    if (display.primary) {
                        Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 5.dp).size(18.dp, 3.dp)
                            .background(AccentBlue, RoundedCornerShape(2.dp)))
                    }
                }
            }
        },
    ) { tiles, constraints ->
        val rects = layoutRects(displays, constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat(), 4.dp.toPx())
        layout(constraints.maxWidth, constraints.maxHeight) {
            rects.zip(tiles).forEach { (rect, tile) ->
                tile.measure(Constraints.fixed(max(0, rect.width.roundToInt()), max(0, rect.height.roundToInt())))
                    .place(rect.left.roundToInt(), rect.top.roundToInt())
            }
        }
    }
}
