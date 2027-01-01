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
        ButtonGroup(group, height) {
            if (browser != null && !overlay && live) {
                BrowserButtons(browser, browserRef, onBrowser) { send(it) }
            } else if (!overlay) {
                GroupButton("Back", Glyphs.ArrowLeft, Modifier.weight(1f).testTag("btn_back"), live) {
                    send(KeyMessage("browser_back"))
                }
                GroupButton("Forward", Glyphs.ArrowRight, Modifier.weight(1f).testTag("btn_forward"), live) {
                    send(KeyMessage("browser_forward"))
                }
            }
            GroupButton("Scroll up", Glyphs.ArrowUp, Modifier.weight(1f).testTag("btn_scroll_up"), live, repeat = true) {
                send(ScrollMessage(0f, 1f))
            }
            GroupButton("Scroll down", Glyphs.ArrowDown, Modifier.weight(1f).testTag("btn_scroll_down"), live, repeat = true) {
                send(ScrollMessage(0f, -1f))
            }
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
                    move(Modifier.weight(if (browser != null && !overlay) 6f else 4f))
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
