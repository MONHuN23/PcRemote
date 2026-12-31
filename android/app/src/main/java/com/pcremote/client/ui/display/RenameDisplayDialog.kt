package com.pcremote.client.ui.display

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.pcremote.client.protocol.DisplayInfo
import com.pcremote.client.protocol.ProtocolConstants.MAX_DISPLAY_NICKNAME_LENGTH
import com.pcremote.client.ui.*
import com.pcremote.client.ui.theme.*

@Composable
internal fun RenameDisplayDialog(
    display: DisplayInfo,
    onDismiss: () -> Unit,
    onSave: (String?) -> Unit,
) {
    var nickname by rememberSaveable(display.id) { mutableStateOf(display.nickname.orEmpty()) }
    var sent by remember { mutableStateOf(false) }
    val usable = canAct()
    fun save(value: String = nickname) {
        if (sent || !usable) return
        sent = true
        onSave(value.trim().ifEmpty { null })
    }
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false)) {
        BoxWithConstraints(Modifier.imePadding().padding(horizontal = 16.dp).widthIn(max = 400.dp)
            .background(SlateSurface, RoundedCornerShape(20.dp)).padding(20.dp)) {
            val stack = widths()("Cancel") + widths()("Save") + 56.dp > maxWidth
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { focus.requestFocus() }
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Rename display", style = Title)
                Text(display.name, color = TextSecondary, style = Detail)
                Row {
                    Text("Nickname", Modifier.weight(1f), style = Action)
                    Text("${nickname.codePointCount(0, nickname.length)}/32", style = Detail)
                }
                OutlinedTextField(nickname, { value ->
                    val count = minOf(value.codePointCount(0, value.length), MAX_DISPLAY_NICKNAME_LENGTH)
                    nickname = value.substring(0, value.offsetByCodePoints(0, count))
                }, Modifier.fillMaxWidth().focusRequester(focus).testTag("display_nickname"),
                    placeholder = { Text(display.name) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { save() }))
                ActionTile("Use monitor name", flat = true) { save("") }
                val actions: @Composable () -> Unit = {
                    OnThisPhone { ActionTile("Cancel", flat = true, click = onDismiss) }
                    ActionTile("Save", primary = true) { save() }
                }
                if (stack) Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.End) { actions() }
                else Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp, Alignment.End)) { actions() }
            }
        }
    }
}
