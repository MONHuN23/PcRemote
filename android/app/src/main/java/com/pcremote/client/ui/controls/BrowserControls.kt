package com.pcremote.client.ui.controls

import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.pcremote.client.data.BrowserAction
import com.pcremote.client.data.BrowserPlacement
import com.pcremote.client.data.BrowserSettings
import com.pcremote.client.protocol.BrowserActionMessage
import com.pcremote.client.protocol.KeyMessage
import com.pcremote.client.ui.*
import com.pcremote.client.ui.theme.*

private val BrowserAction.icon get() = when (this) {
    BrowserAction.BACK -> Glyphs.ArrowLeft
    BrowserAction.FORWARD -> Glyphs.ArrowRight
    BrowserAction.CLOSE_TAB -> Glyphs.Close
    BrowserAction.NEW_TAB -> Glyphs.Plus
    BrowserAction.REOPEN -> Glyphs.Restore
    BrowserAction.PREVIOUS_TAB -> Glyphs.Previous
    BrowserAction.NEXT_TAB -> Glyphs.Next
    BrowserAction.REFRESH -> Glyphs.Restart
    BrowserAction.ADDRESS -> Glyphs.Link
    BrowserAction.FIND -> Glyphs.Search
    BrowserAction.DOWNLOADS -> Glyphs.Download
    BrowserAction.HISTORY -> Glyphs.Clock
    BrowserAction.MENU -> Glyphs.Menu
}

@Composable
internal fun RowScope.BrowserButtons(
    settings: BrowserSettings,
    ref: String,
    more: () -> Unit,
    fallbackGlobal: Boolean = false,
    sendKey: (KeyMessage) -> Boolean = { false },
    send: (BrowserActionMessage) -> Boolean,
) {
    key(ref, settings.quick, fallbackGlobal) {
        if (settings.placement == BrowserPlacement.PANEL) {
            GlobalNavButtons(true, sendKey)
        } else for (action in settings.quick) {
            val globalKey = when {
                ref.isNotEmpty() || !fallbackGlobal -> null
                action == BrowserAction.BACK -> KeyMessage("browser_back")
                action == BrowserAction.FORWARD -> KeyMessage("browser_forward")
                else -> null
            }
            val usable = ref.isNotEmpty() || globalKey != null
            GroupButton(action.label, action.icon, Modifier.weight(1f).testTag("browser_" + action.wire), usable) {
                if (globalKey != null) sendKey(globalKey)
                else send(BrowserActionMessage(action.wire, ref))
            }
        }
        GroupButton("More browser shortcuts", Glyphs.More, Modifier.weight(1f).testTag("browser_more")) {
            more()
            true
        }
    }
}

@Composable
internal fun BrowserPanel(ref: String, send: (BrowserActionMessage) -> Unit) {
    if (ref.isEmpty()) {
        Text("Focus Chrome, Edge or Brave on the PC. Shortcuts appear on the next update.", style = Body)
        return
    }
    key(ref) {
        Grid(3, BrowserAction.entries.map { action ->
            @Composable { modifier: Modifier ->
                TileButton(action.label, action.icon, modifier.testTag("panel_" + action.wire)) {
                    send(BrowserActionMessage(action.wire, ref))
                }
            }
        })
    }
    Text("Close tab needs another tab in the same window and a visible tab strip.", color = TextSecondary, style = Detail)
}
