package com.pcremote.client.ui.controls

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.pcremote.client.data.BrowserSettings
import com.pcremote.client.protocol.ClientMessage
import com.pcremote.client.protocol.KeyMessage
import com.pcremote.client.protocol.MediaMessage
import com.pcremote.client.protocol.ScrollMessage
import com.pcremote.client.ui.*
import com.pcremote.client.ui.theme.*

/**
 * Experimental F-06 preview arrangement: splits the dock navigation row into a fixed left
 * navigation/browser group and a fixed right scroll group so Scroll Up/Down never shift when
 * browser focus changes. Flip to `false` to restore the classic single-pill navigation row
 * without affecting the global Back/Forward fallback fix or any other UX refinement.
 */
internal const val EXPERIMENTAL_SPLIT_BROWSER_DOCK = true

/** Back, Forward and scrolling, then the PC's volume and the keyboard. */
@Composable
fun QuickControlsDock(
    hapticsEnabled: Boolean,
    isKeyboardOpen: Boolean,
    onSendMessage: (ClientMessage) -> Boolean,
    onToggleKeyboard: () -> Unit,
    modifier: Modifier = Modifier,
    connected: Boolean = true,
    single: Boolean = false,
    /** A PC text field is focused but the keyboard didn't pop up (Manual / Smart mode): show a dot. */
    keyboardHint: Boolean = false,
    muted: Boolean = false,
    keyboardEnabled: Boolean = true,
    browser: BrowserSettings? = null,
    browserRef: String = "",
    onBrowser: () -> Unit = {},
    overlay: Boolean = false,
) {
    val haptic = LocalHapticFeedback.current
    fun send(message: ClientMessage): Boolean {
        if (!onSendMessage(message)) return false
        if (hapticsEnabled) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        return true
    }
    // A held button must not go on after the app was left.
    var epoch by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { epoch++ }

    val blocked = LocalBlocked.current
    val live = connected && !blocked
    val height = if (single) 48.dp else 52.dp
    val move: @Composable (Modifier) -> Unit = { group ->
        if (EXPERIMENTAL_SPLIT_BROWSER_DOCK) {
            SplitNavigationRow(group, height, browser, browserRef, overlay, live, onBrowser, ::send)
        } else {
            ClassicNavigationRow(group, height, browser, browserRef, overlay, live, onBrowser, ::send)
        }
    }
    val volume: @Composable (Modifier) -> Unit = { group ->
        VolumeButtons("btn", muted, live, group, height) { send(MediaMessage(it)) }
    }
    val keyboard: @Composable (Modifier) -> Unit = { group ->
        val badge = connected && keyboardHint && !isKeyboardOpen
        Box(group) {
            OnThisPhone {
                ButtonGroup(Modifier.fillMaxWidth(), height) {
                    GroupButton("Keyboard", Glyphs.Keyboard, Modifier.weight(1f).testTag("btn_keyboard")
                        .semantics { if (badge) stateDescription = "PC text field focused" }, keyboardEnabled && !blocked,
                        chosen = isKeyboardOpen) { onToggleKeyboard(); true }
                }
            }
            if (badge) Box(Modifier.align(Alignment.TopEnd).padding(10.dp).size(8.dp)
                .background(HintDot, CircleShape).testTag("keyboard_hint_badge"))
        }
    }
    Box(modifier.fillMaxWidth().testTag("quick_controls_dock"), Alignment.Center) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            key(epoch) {
                if (single) Row(
                    Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                    Arrangement.spacedBy(8.dp),
                ) {
                    val moveWeight = if (EXPERIMENTAL_SPLIT_BROWSER_DOCK || browser == null || overlay) 4f else 6f
                    move(Modifier.weight(moveWeight))
                    volume(Modifier.weight(3f))
                    keyboard(Modifier.weight(1f))
                } else Column(
                    Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(horizontal = 12.dp).padding(vertical = 8.dp),
                    Arrangement.spacedBy(8.dp),
                ) {
                    move(Modifier.fillMaxWidth())
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        volume(Modifier.weight(3f))
                        keyboard(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

/**
 * Isolated F-06 experimental split dock row: keeps [Scroll up | Scroll down] anchored in the fixed
 * right half regardless of whether browser controls are active in the left half.
 */
@Composable
private fun SplitNavigationRow(
    modifier: Modifier,
    height: Dp,
    browser: BrowserSettings?,
    browserRef: String,
    overlay: Boolean,
    live: Boolean,
    onBrowser: () -> Unit,
    send: (ClientMessage) -> Boolean,
) {
    if (overlay) {
        ButtonGroup(modifier.testTag("dock_scroll_group"), height) {
            ScrollGroupButtons(live, send)
        }
        return
    }
    Row(modifier.testTag("dock_split_row"), Arrangement.spacedBy(8.dp)) {
        ButtonGroup(Modifier.weight(1f).testTag("dock_nav_group"), height) {
            if (browser != null && live) {
                BrowserButtons(browser, browserRef, onBrowser, fallbackGlobal = !browser.automatic, sendKey = send) {
                    send(it)
                }
            } else {
                GlobalNavButtons(live, send)
            }
        }
        ButtonGroup(Modifier.weight(1f).testTag("dock_scroll_group"), height) {
            ScrollGroupButtons(live, send)
        }
    }
}

/** Classic single-pill navigation row (retained for instant F-06 experimental revert if needed). */
@Composable
private fun ClassicNavigationRow(
    modifier: Modifier,
    height: Dp,
    browser: BrowserSettings?,
    browserRef: String,
    overlay: Boolean,
    live: Boolean,
    onBrowser: () -> Unit,
    send: (ClientMessage) -> Boolean,
) {
    ButtonGroup(modifier, height) {
        if (browser != null && !overlay && live) {
            BrowserButtons(browser, browserRef, onBrowser, fallbackGlobal = !browser.automatic, sendKey = send) {
                send(it)
            }
        } else if (!overlay) {
            GlobalNavButtons(live, send)
        }
        ScrollGroupButtons(live, send)
    }
}

@Composable
private fun RowScope.GlobalNavButtons(live: Boolean, send: (ClientMessage) -> Boolean) {
    GroupButton("Back", Glyphs.ArrowLeft, Modifier.weight(1f).testTag("btn_back"), live) {
        send(KeyMessage("browser_back"))
    }
    GroupButton("Forward", Glyphs.ArrowRight, Modifier.weight(1f).testTag("btn_forward"), live) {
        send(KeyMessage("browser_forward"))
    }
}

@Composable
private fun RowScope.ScrollGroupButtons(live: Boolean, send: (ClientMessage) -> Boolean) {
    GroupButton("Scroll up", Glyphs.ArrowUp, Modifier.weight(1f).testTag("btn_scroll_up"), live, repeat = true) {
        send(ScrollMessage(0f, 1f))
    }
    GroupButton("Scroll down", Glyphs.ArrowDown, Modifier.weight(1f).testTag("btn_scroll_down"), live, repeat = true) {
        send(ScrollMessage(0f, -1f))
    }
}
