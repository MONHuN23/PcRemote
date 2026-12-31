package com.pcremote.client.data

import com.pcremote.client.protocol.KeyMessage
import com.pcremote.client.protocol.KeyModifier

enum class KeyboardShortcut(
    val label: String,
    val message: KeyMessage,
    val repeatable: Boolean = false,
    val spokenLabel: String = label,
) {
    LEFT("←", KeyMessage("left"), true, "Left arrow"),
    RIGHT("→", KeyMessage("right"), true, "Right arrow"),
    COPY("Copy", KeyMessage("c", listOf(KeyModifier.CTRL))),
    SELECT_ALL("Select all", KeyMessage("a", listOf(KeyModifier.CTRL))),
    ESCAPE("Esc", KeyMessage("escape")),
    UP("↑", KeyMessage("up"), true, "Up arrow"),
    DOWN("↓", KeyMessage("down"), true, "Down arrow"),
    TAB("Tab", KeyMessage("tab")),
    BACKSPACE("Backspace", KeyMessage("backspace"), true),
    ENTER("Enter", KeyMessage("enter")),
    SPACE("Space", KeyMessage("space")),
    PASTE("Paste", KeyMessage("v", listOf(KeyModifier.CTRL))),
    CUT("Cut", KeyMessage("x", listOf(KeyModifier.CTRL))),
    UNDO("Undo", KeyMessage("z", listOf(KeyModifier.CTRL))),
    F("F", KeyMessage("f")),
    CTRL_L("Ctrl+L", KeyMessage("l", listOf(KeyModifier.CTRL))),
    CTRL_T("Ctrl+T", KeyMessage("t", listOf(KeyModifier.CTRL))),
    CTRL_W("Ctrl+W", KeyMessage("w", listOf(KeyModifier.CTRL))),

    // Single taps only. They act on whatever window is in front on the PC.
    PREVIOUS_APP("Previous app", KeyMessage("tab", listOf(KeyModifier.ALT))),
    SHOW_DESKTOP("Show desktop", KeyMessage("d", listOf(KeyModifier.WIN))),
    MOVE_WINDOW_LEFT("Move window left", KeyMessage("left", listOf(KeyModifier.WIN, KeyModifier.SHIFT))),
    MOVE_WINDOW_RIGHT("Move window right", KeyMessage("right", listOf(KeyModifier.WIN, KeyModifier.SHIFT)));

    companion object {
        const val LIMIT = 5
        val defaults = listOf(LEFT, RIGHT, COPY, SELECT_ALL, ESCAPE)
        fun decode(saved: String?): List<KeyboardShortcut> = saved?.split(",")?.mapNotNull { id ->
            entries.find { it.name == id }
        }?.distinct()?.take(LIMIT) ?: defaults
    }
}
