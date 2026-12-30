package com.pcremote.client.ui.display

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalAccessibilityManager
import com.pcremote.client.protocol.DisplayChangeDetail
import com.pcremote.client.protocol.DisplayInfo
import com.pcremote.client.ui.DisplayUiState
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** "3840 × 2160 · 60 Hz · 200%" (refresh and scale left out when unknown). */
fun displayDetails(d: DisplayInfo): String {
    val parts = mutableListOf("${d.width} × ${d.height}")
    d.refreshHz?.let { parts += "${it.roundToInt()} Hz" }
    if (d.scale > 0) parts += "${(d.scale * 100).roundToInt()}%"
    return parts.joinToString(" · ")
}

/** One line about what the last command came to (null = nothing to say). */
fun displayResultHint(result: String?, detail: String? = null, action: String? = null): String? = when (result) {
    "confirmed" -> if (detail == DisplayChangeDetail.TEMPORARY) "Windows could not save. Temporary layout only."
        else "Display setup kept."
    "reverted", "no_change" -> when {
        detail == DisplayChangeDetail.EXPIRED -> "Keep came too late. The PC went back to the previous display setup."
        detail == DisplayChangeDetail.SCREENS_CHANGED ->
            "The screens changed in the meantime. The PC went back to the previous display setup."
        result == "reverted" -> "Back to the previous display setup."
        action == "extend_all" -> "Windows changed nothing. A connected screen can still be off."
        action == "profile" -> "This layout is already on."
        else -> "Nothing to change."
    }
    "failed" -> when (detail) {
        DisplayChangeDetail.NOT_RESTORED -> "Going back did not work. Check the picture on the PC."
        DisplayChangeDetail.UNVERIFIED -> "Display setup unverified. Check the picture on the PC."
        else -> "The PC couldn't complete the display action. Try again."
    }
    "ok" -> if (detail == DEFAULT_SAVED) "Default primary display saved." else null
    "stale" -> "The displays changed in the meantime. Look at the list, then try again."
    "not_found" -> if (action == "profile") "That profile can’t be used any more. The list is up to date now."
        else "That display is gone (switched off?). The list is up to date now."
    "unsupported" -> "The PC can't rename this display."
    "unavailable" -> "This PC can't list its displays."
    "last_display" -> "At least one display has to stay on."
    "rejected" -> "Windows doesn't allow that display setup."
    "not_allowed" -> "The PC doesn't allow that over Tailscale."
    "busy" -> "The last display change isn't finished yet."
    else -> null
}

/** [displayResultHint], for as long as it takes to read it. */
@Composable
internal fun displayNotice(state: DisplayUiState): String? {
    val result = displayResultHint(state.lastResult, state.lastDetail, state.lastAction)
    var shown by remember(result, state.resultCount) { mutableStateOf(result) }
    val timeout = LocalAccessibilityManager.current
        ?.calculateRecommendedTimeoutMillis(4000L, containsText = true) ?: 4000L
    LaunchedEffect(result, state.resultCount) {
        delay(timeout)
        shown = null
    }
    return shown
}

/** What is wrong with the PC's displays now, and the way out on the PC itself. */
fun displayNote(note: String?): String? = when (note) {
    DisplayChangeDetail.TEMPORARY -> "Temporary layout. Windows could not save the change, so it may be gone " +
        "after a restart or when a screen is unplugged."
    DisplayChangeDetail.NOT_RESTORED -> "The previous display setup did not come back. This list shows what is on " +
        "now. $RESCUE"
    DisplayChangeDetail.UNVERIFIED -> "Layout unverified. Check the picture on the PC. $RESCUE"
    else -> null
}

private const val RESCUE = "If a screen is missing, press Win+P on the PC or use Windows display settings."
