package com.pcremote.client.ui.display

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.pcremote.client.protocol.DisplayChangeDetail
import com.pcremote.client.ui.*
import com.pcremote.client.ui.theme.*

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
        BoxWithConstraints(Modifier.padding(16.dp).widthIn(max = 352.dp).testTag("display_trial")
            .background(CardSurface, cardShape).border(1.dp, CardEdge, cardShape).padding(20.dp)) {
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
                    ActionTile("Revert", Modifier.weight(1f).testTag("display_revert"), enabled = waiting) { onAnswer(false) }
                    ActionTile("Keep", Modifier.weight(1f).testTag("display_keep"), enabled = waiting, primary = true) { onAnswer(true) }
                }
            }
        }
    }
}
