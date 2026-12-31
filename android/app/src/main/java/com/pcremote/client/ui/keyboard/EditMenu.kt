package com.pcremote.client.ui.keyboard

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pcremote.client.data.KeyboardShortcut
import com.pcremote.client.protocol.KeyMessage
import com.pcremote.client.ui.*
import com.pcremote.client.ui.theme.*

private data class EditActionSpec(val shortcut: KeyboardShortcut, val sublabel: String)

private val editActionRows = listOf(
    listOf(
        EditActionSpec(KeyboardShortcut.COPY, "Ctrl+C"),
        EditActionSpec(KeyboardShortcut.PASTE, "Ctrl+V"),
        EditActionSpec(KeyboardShortcut.CUT, "Ctrl+X"),
    ),
    listOf(
        EditActionSpec(KeyboardShortcut.UNDO, "Ctrl+Z"),
        EditActionSpec(KeyboardShortcut.SELECT_ALL, "Ctrl+A"),
    ),
)

private val extraKeys = listOf(
    KeyboardShortcut.SPACE,
    KeyboardShortcut.F,
    KeyboardShortcut.CTRL_L,
    KeyboardShortcut.CTRL_T,
    KeyboardShortcut.CTRL_W,
    KeyboardShortcut.PREVIOUS_APP,
    KeyboardShortcut.MOVE_WINDOW_LEFT,
    KeyboardShortcut.MOVE_WINDOW_RIGHT,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PcEditPanel(
    available: Boolean,
    busy: Boolean,
    transferPending: Boolean,
    maxHeight: Dp,
    onClose: () -> Unit,
    onSendKey: (message: KeyMessage, isRepeat: Boolean) -> Boolean,
    onTransfer: (Boolean) -> Unit,
) {
    val scroll = rememberScrollState()
    val transferEnabled = canAct(available && !busy && !transferPending)
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .padding(bottom = 8.dp)
            .heightIn(max = maxHeight)
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent()
                }
            }
            .testTag("pc_edit_panel"),
        shape = RoundedCornerShape(16.dp),
        color = PanelSurface,
        border = BorderStroke(1.dp, SlateBorder),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 38.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = EditSquareIcon,
                    contentDescription = null,
                    modifier = Modifier.size(24.dp),
                    tint = AccentBlue,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "PC Edit",
                        color = TextPrimary,
                        style = Title.copy(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold),
                    )
                    Text(
                        text = "Control the focused PC app",
                        color = TextSecondary,
                        style = Detail.copy(fontSize = 12.sp, lineHeight = 16.sp),
                    )
                }
                OnThisPhone {
                    ActionTile(
                        name = "Close",
                        modifier = Modifier.testTag("btn_close_pc_edit"),
                        icon = Icons.Default.Close,
                        flat = true,
                        ink = TextSecondary,
                        click = onClose,
                    )
                }
            }
            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .fillMaxWidth()
                    .verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "EDIT ACTIONS",
                    color = TextSecondary,
                    style = Category.copy(fontSize = 11.sp, lineHeight = 14.sp, letterSpacing = 0.5.sp),
                )
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (row in editActionRows) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            for (spec in row) {
                                EditActionTile(
                                    spec = spec,
                                    modifier = Modifier.weight(1f),
                                    onClick = { onSendKey(spec.shortcut.message, false) },
                                )
                            }
                            repeat(3 - row.size) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
                HorizontalDivider(color = SlateBorder)
                Text(
                    text = "CLIPBOARD TRANSFER",
                    color = TextSecondary,
                    style = Category.copy(fontSize = 11.sp, lineHeight = 14.sp, letterSpacing = 0.5.sp),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TransferActionTile(
                        label = "Phone to PC",
                        toPc = true,
                        enabled = transferEnabled,
                        modifier = Modifier.weight(1f).testTag("transfer_phone_to_pc"),
                        onClick = { onTransfer(true) },
                    )
                    TransferActionTile(
                        label = "PC to phone",
                        toPc = false,
                        enabled = transferEnabled,
                        modifier = Modifier.weight(1f).testTag("transfer_pc_to_phone"),
                        onClick = { onTransfer(false) },
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Shield,
                        contentDescription = null,
                        modifier = Modifier.padding(top = 1.dp).size(16.dp),
                        tint = WarningColor,
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "Replaces the destination clipboard once. Unencrypted transfer — avoid sensitive text.",
                            color = WarningText,
                            style = Detail.copy(fontSize = 11.sp, lineHeight = 15.sp),
                        )
                        if (!available) {
                            Text(
                                text = "Update PcRemote, enable Allow text transfer on PC and reconnect with a PIN.",
                                color = TextSecondary,
                                style = Detail.copy(fontSize = 11.sp, lineHeight = 15.sp),
                            )
                        }
                    }
                }
                HorizontalDivider(color = SlateBorder)
                Text(
                    text = "NAVIGATION & KEYS",
                    color = TextSecondary,
                    style = Category.copy(fontSize = 11.sp, lineHeight = 14.sp, letterSpacing = 0.5.sp),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        PcEditKeyButton(
                            shortcut = KeyboardShortcut.UP,
                            modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                            iconOnly = true,
                            onSendKey = onSendKey,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            PcEditKeyButton(
                                shortcut = KeyboardShortcut.LEFT,
                                modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                                iconOnly = true,
                                onSendKey = onSendKey,
                            )
                            PcEditKeyButton(
                                shortcut = KeyboardShortcut.DOWN,
                                modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                                iconOnly = true,
                                onSendKey = onSendKey,
                            )
                            PcEditKeyButton(
                                shortcut = KeyboardShortcut.RIGHT,
                                modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                                iconOnly = true,
                                onSendKey = onSendKey,
                            )
                        }
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            PcEditKeyButton(
                                shortcut = KeyboardShortcut.ESCAPE,
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                iconOnly = false,
                                onSendKey = onSendKey,
                            )
                            PcEditKeyButton(
                                shortcut = KeyboardShortcut.TAB,
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                iconOnly = false,
                                onSendKey = onSendKey,
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            PcEditKeyButton(
                                shortcut = KeyboardShortcut.BACKSPACE,
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                iconOnly = true,
                                onSendKey = onSendKey,
                            )
                            PcEditKeyButton(
                                shortcut = KeyboardShortcut.ENTER,
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                iconOnly = true,
                                onSendKey = onSendKey,
                            )
                        }
                    }
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    for (shortcut in extraKeys) {
                        PcEditKeyButton(
                            shortcut = shortcut,
                            modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                            iconOnly = false,
                            horizontalPadding = 10.dp,
                            onSendKey = onSendKey,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EditActionTile(
    spec: EditActionSpec,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val usable = canAct()
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val focused by source.collectIsFocusedAsState()
    val shape = RoundedCornerShape(12.dp)
    val bg by animateColorAsState(if (pressed) Selected else ControlSurface, tween(100))
    val fg = if (pressed) OnSelectedBlue else TextPrimary
    val subColor = if (pressed) OnSelectedBlue.copy(alpha = 0.85f) else TextSecondary
    Column(
        modifier = modifier
            .testTag("menu_${spec.shortcut.name.lowercase()}")
            .heightIn(min = 58.dp)
            .alpha(if (usable) 1f else DISABLED_ALPHA)
            .clip(shape)
            .background(bg, shape)
            .then(if (focused) Modifier.border(2.dp, AccentBlue, shape) else Modifier)
            .clickable(source, indication = null, enabled = usable, role = Role.Button, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
    ) {
        Icon(
            imageVector = shortcutIcon(spec.shortcut),
            contentDescription = null,
            modifier = Modifier.size(22.dp),
            tint = fg,
        )
        Text(
            text = spec.shortcut.label,
            color = fg,
            style = Compact.copy(fontSize = 12.sp, lineHeight = 14.sp),
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = spec.sublabel,
            color = subColor,
            style = Detail.copy(fontSize = 10.sp, lineHeight = 12.sp),
            textAlign = TextAlign.Center,
            maxLines = 1,
        )
    }
}

@Composable
private fun TransferActionTile(
    label: String,
    toPc: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val focused by source.collectIsFocusedAsState()
    val shape = RoundedCornerShape(12.dp)
    val bg by animateColorAsState(
        when {
            !enabled -> SlateSurface
            pressed -> Selected
            else -> ButtonSurface
        },
        tween(100),
    )
    val borderColor = when {
        focused -> AccentBlue
        !enabled -> SlateBorder
        else -> TransferBorder
    }
    val iconTint = if (enabled) AccentBlue else DisabledInk
    val labelTint = when {
        !enabled -> DisabledInk
        pressed -> OnSelectedBlue
        else -> TextPrimary
    }
    Column(
        modifier = modifier
            .heightIn(min = 58.dp)
            .clip(shape)
            .background(bg, shape)
            .border(if (focused) 2.dp else 1.dp, borderColor, shape)
            .clickable(source, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (toPc) Icons.Outlined.Smartphone else Icons.Outlined.DesktopWindows,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = iconTint,
            )
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.ArrowForward,
                contentDescription = null,
                modifier = Modifier.size(15.dp),
                tint = iconTint,
            )
            Icon(
                imageVector = if (toPc) Icons.Outlined.DesktopWindows else Icons.Outlined.Smartphone,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = iconTint,
            )
        }
        Text(
            text = label,
            color = labelTint,
            style = Compact.copy(fontSize = 12.sp, lineHeight = 14.sp),
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PcEditKeyButton(
    shortcut: KeyboardShortcut,
    modifier: Modifier = Modifier,
    iconOnly: Boolean = false,
    horizontalPadding: Dp = 6.dp,
    onSendKey: (message: KeyMessage, isRepeat: Boolean) -> Boolean,
) {
    val turns = LocalTurns.current
    val currentOnSendKey by rememberUpdatedState(onSendKey)
    var isPressed by remember { mutableStateOf(false) }
    val currentOnPressedChange = rememberUpdatedState<(Boolean) -> Unit> { isPressed = it }
    val currentOnTrigger = rememberUpdatedState<(Boolean) -> Boolean> { isRepeat ->
        currentOnSendKey(shortcut.message, isRepeat)
    }
    val shape = RoundedCornerShape(12.dp)
    Surface(
        modifier = modifier
            .alpha(if (turns.busy) DISABLED_ALPHA else 1f)
            .clip(shape)
            .testTag("menu_${shortcut.name.lowercase()}")
            .clearAndSetSemantics {
                role = Role.Button
                contentDescription = shortcut.spokenLabel
                if (turns.busy) disabled()
                onClick { currentOnSendKey(shortcut.message, false) }
            }
            .keyRepeatPointerInput(
                repeatable = shortcut.repeatable,
                turns = turns,
                onPressedChange = currentOnPressedChange,
                onTrigger = currentOnTrigger,
            ),
        shape = shape,
        color = if (isPressed) Selected else ControlSurface,
        contentColor = if (isPressed) OnSelectedBlue else TextPrimary,
    ) {
        Box(
            modifier = Modifier.padding(horizontal = if (iconOnly) 0.dp else horizontalPadding, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (iconOnly) {
                Icon(
                    imageVector = shortcutIcon(shortcut),
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = if (isPressed) OnSelectedBlue else TextPrimary,
                )
            } else {
                Text(
                    text = shortcut.displayLabel(),
                    style = Compact.copy(fontSize = 12.sp, lineHeight = 14.sp),
                    color = if (isPressed) OnSelectedBlue else TextPrimary,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
