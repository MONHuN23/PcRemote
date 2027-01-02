package com.pcremote.client.ui.timer

import android.text.format.DateFormat
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pcremote.client.protocol.TimerAction
import com.pcremote.client.ui.*
import com.pcremote.client.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

private val PRESETS = listOf(15, 30, 45, 60)
private const val OFF_ON_PC =
    "The PC doesn’t allow the timer yet. In the PcRemote window on the PC, turn on Require PIN and Sleep timer."

/** Counts down by itself: a second that passes is no change of the app's state. */
@Composable
internal fun secondsLeft(timer: PcTimer, now: () -> Long): Int {
    var left by remember(timer) { mutableIntStateOf(timer.secondsLeft(now())) }
    LaunchedEffect(timer) {
        while (left > 0) {
            delay((timer.endsAtMs - now()).coerceAtLeast(1L).minus(1) % 1000 + 1) // to the next full second
            left = timer.secondsLeft(now())
        }
    }
    return left
}

@Composable
internal fun timeOfDayIn(seconds: Int): String =
    DateFormat.getTimeFormat(LocalContext.current).format(Date(System.currentTimeMillis() + seconds * 1000L))

/** The same with seconds, for the finish of a timer that isn't running yet. */
@Composable
private fun clockIn(seconds: Int): String {
    val hours = if (DateFormat.is24HourFormat(LocalContext.current)) "HH:mm:ss" else "h:mm:ss a"
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000 - System.currentTimeMillis() % 1000)
            now = System.currentTimeMillis()
        }
    }
    return SimpleDateFormat(hours, Locale.getDefault()).format(Date(now + seconds * 1000L))
}

/** The Sleep timer page of Controls. */
@Composable
internal fun TimerPanel(
    state: TimerUiState, now: () -> Long,
    editing: Boolean, onEdit: (Boolean) -> Unit,
    onSet: (TimerAction, Int, PcTimer?) -> Unit, onCancel: (PcTimer) -> Unit, onRefresh: () -> Unit,
    /** What the form starts with, such as Good Night's. */
    preset: Pair<TimerAction, Int>? = null,
) {
    val timer = state.running?.takeUnless { state.stale }
    if (state.problem != null) Hint(state.problem, "timer_problem", WarningColor)
    when {
        timer != null && !(editing && state.actions.orEmpty().isNotEmpty()) ->
            Running(timer, state, now, onEdit = { onEdit(true) }, onCancel)
        state.actions.isNullOrEmpty() -> {
            Hint(OFF_ON_PC, "timer_off")
            OutlineButton("Check again", Modifier.fillMaxWidth().testTag("timer_refresh"), click = onRefresh)
        }
        state.stale -> LoadingHint("Asking the PC…", "timer_loading")
        else -> Form(state, timer, preset, onSet, onDiscard = { onEdit(false) })
    }
}

@Composable
private fun Running(timer: PcTimer, state: TimerUiState, now: () -> Long, onEdit: () -> Unit, onCancel: (PcTimer) -> Unit) {
    val left = secondsLeft(timer, now)
    val urgent = left <= 60
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag("timer_running"),
        Arrangement.spacedBy(9.dp), Alignment.CenterHorizontally) {
        Icon(Glyphs.Sleep, null, Modifier.size(24.dp), if (urgent) WarningColor else TextPrimary)
        Text(timer.action.label, style = Headline)
        if (timer.executing) {
            Text("Starting now", color = WarningColor, style = Section)
        } else {
            Text(countdown(left), Modifier.semantics { contentDescription = "${duration(left)} left" },
                if (urgent) WarningColor else AccentBlue, style = Title.copy(fontSize = 42.sp, lineHeight = 48.sp,
                    fontWeight = FontWeight.SemiBold, letterSpacing = (-1).sp))
            Text("Running on PC · Ends at ${timeOfDayIn(left)}", color = TextSecondary, style = Detail)
        }
    }
    if (timer.executing) return
    Box(Modifier.fillMaxWidth().height(5.dp).clip(CircleShape).background(ControlDivider)) {
        Box(Modifier.fillMaxWidth((left.toFloat() / timer.seconds).coerceIn(0f, 1f)).fillMaxHeight()
            .background(if (urgent) WarningColor else AccentBlue, CircleShape))
    }
    Hint("Runs on the PC even if this phone disconnects.", "timer_hint")
    TimerButtons(timer, state, now, urgent, onEdit, onCancel)
}

/** Edit and Cancel, the second one with a question. */
@Composable
private fun TimerButtons(timer: PcTimer, state: TimerUiState, now: () -> Long, urgent: Boolean, onEdit: () -> Unit, onCancel: (PcTimer) -> Unit) {
    var asking by rememberSaveable(timer.id, timer.revision) { mutableStateOf(false) }
    if (urgent) Hint("Less than a minute left. Save your work.", "timer_warning", WarningColor)
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), Arrangement.spacedBy(8.dp)) {
        val place = Modifier.weight(1f).fillMaxHeight()
        ActionTile("Edit", place.testTag("timer_edit"), enabled = !state.busy && state.actions.orEmpty().isNotEmpty(),
            fill = Selected, ink = OnSelectedBlue, click = onEdit)
        OutlineButton("Cancel timer", place.testTag("timer_cancel"), enabled = !state.busy) { asking = true }
    }
    if (asking) ConfirmDialog("Cancel timer?", "${timer.action.label} at ${timeOfDayIn(secondsLeft(timer, now))}", "Cancel timer", "timer_stop", no = "Keep it",
        onCancel = { asking = false }) {
        asking = false
        onCancel(timer)
    }
}

/** What the way to the timer says about it. */
@Composable
internal fun timerDetail(state: TimerUiState, now: () -> Long): String {
    val timer = state.running?.takeUnless { state.stale }
        ?: return if (state.actions.orEmpty().isEmpty()) "Off on the PC" else "Schedule PC sleep or shutdown"
    val left = secondsLeft(timer, now)
    return if (timer.executing) "${timer.action.label} · starting now" else "${timer.action.label} in ${countdown(left)}"
}

/** On the first page of Controls: the active timer, or what was last known of it. */
@Composable
internal fun TimerCard(state: TimerUiState, now: () -> Long, onEdit: () -> Unit, onCancel: (PcTimer) -> Unit) {
    val timer = state.running ?: return
    val left = secondsLeft(timer, now)
    val urgent = !state.stale && left <= 60
    OutlineCard(Modifier.testTag("timer_card")) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Icon(Glyphs.Timer, null, Modifier.size(24.dp), if (urgent || state.stale) WarningColor else TextPrimary)
            Column(Modifier.weight(1f)) {
                Text(if (state.stale) "Last seen · ${timer.action.label}" else timer.action.label, style = Body)
                Text(when {
                    timer.executing -> "Starting now"
                    state.stale && left == 0 -> "Its time is over. Reconnect to see what came of it."
                    state.stale -> "Ends at ${timeOfDayIn(left)}. Reconnect to check or cancel it."
                    else -> "Ends at ${timeOfDayIn(left)} · PC timer"
                }, color = TextSecondary, style = Detail)
            }
            if (!state.stale && !timer.executing) {
                Text(countdown(left), color = if (urgent) WarningColor else StatusNoteBlue, style = Headline)
            }
        }
        if (!state.stale && !timer.executing) TimerButtons(timer, state, now, urgent, onEdit, onCancel)
    }
}

@Composable
private fun Form(
    state: TimerUiState, replaces: PcTimer?, preset: Pair<TimerAction, Int>?,
    onSet: (TimerAction, Int, PcTimer?) -> Unit, onDiscard: () -> Unit,
) {
    val actions = state.actions.orEmpty()
    var picked by rememberSaveable { mutableStateOf(replaces?.action ?: preset?.first) }
    val action = picked?.takeIf { it in actions } ?: actions.first()
    val start = replaces?.seconds ?: preset?.second ?: (30 * 60)
    var unit by rememberSaveable { mutableStateOf(TimerUnit.of(start)) }
    var amount by rememberSaveable { mutableStateOf((start / unit.seconds).toString()) }
    var reviewing by rememberSaveable { mutableStateOf(false) }
    val seconds = unit.toSeconds(amount)
    val focus = LocalFocusManager.current

    if (replaces != null) Hint("Editing replaces the running timer after confirmation.", "timer_replaces", WarningColor)
    else state.last?.let { Hint("Last timer: ${outcomeText(it)}", "timer_last", if (it.isProblem()) WarningColor else StatusNoteBlue) }

    SelectField("Action", action, actions, { it.label }, "timer_action",
        optionTag = { "timer_action_${it.name.lowercase()}" }) { picked = it }
    CategoryLabel("Duration")
    Grid(4, PRESETS.map { minutes ->
        { place ->
            ActionTile("$minutes min", place.testTag("timer_preset_${minutes}_min"), chosen = seconds == minutes * 60,
                fill = ControlSurface, padding = 4.dp) {
                unit = TimerUnit.MINUTES
                amount = minutes.toString()
                focus.clearFocus()
            }
        }
    })
    val custom: @Composable (Modifier) -> Unit = { place -> Amount(amount, seconds != null, place, { focus.clearFocus() }) { amount = it } }
    val units: @Composable (Modifier) -> Unit = { place ->
        SelectField("Unit", unit, TimerUnit.entries, { it.label }, "timer_unit", place,
            optionTag = { "timer_unit_${it.name.lowercase()}" }) { unit = it }
    }
    if (largeText) {
        custom(Modifier)
        units(Modifier)
    } else Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
        custom(Modifier.weight(1f))
        units(Modifier.weight(1.6f))
    }
    if (seconds == null) Hint("From 1 second to 24 hours", "timer_invalid", WarningColor)
    else OutlineCard {
        val finish: @Composable () -> Unit = { Text(clockIn(seconds), Modifier.testTag("timer_finish"), StatusNoteBlue, style = Headline) }
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Icon(Glyphs.Clock, null, Modifier.size(24.dp), TextPrimary)
            Column(Modifier.weight(1f)) {
                Text("Estimated finish", style = Body)
                Text("Phone time", color = TextSecondary, style = Detail)
                if (largeText) finish()
            }
            if (!largeText) finish()
        }
    }
    Hint("Keep PcRemote running on Windows. Save unsaved work before the timer ends.", "timer_note")
    ActionTile(if (replaces != null) "Review changes" else "Review timer", Modifier.fillMaxWidth().testTag("timer_review"),
        enabled = seconds != null && !state.busy, primary = true) {
        focus.clearFocus()
        reviewing = true
    }
    if (replaces != null) ActionTile("Discard changes", Modifier.fillMaxWidth().testTag("timer_discard"), flat = true, click = onDiscard)

    if (reviewing && seconds != null) ConfirmDialog(
        if (replaces != null) "Replace active timer?" else "Start sleep timer?",
        "${countdown(seconds)} from confirmation · Ends around ${timeOfDayIn(seconds)}",
        if (replaces != null) "Replace" else "Start timer", "timer_start", danger = false, subject = action.label,
        caution = "Save your work. Apps can block shutdown. The PC timer continues if your phone disconnects.",
        onCancel = { reviewing = false },
    ) {
        reviewing = false
        onSet(action, seconds, replaces)
    }
}

/** The number of [TimerUnit]s, typed. */
@Composable
private fun Amount(value: String, valid: Boolean, modifier: Modifier, done: () -> Unit, change: (String) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Column(modifier) {
        Text("Custom", Modifier.padding(bottom = 5.dp).clearAndSetSemantics {}, TextSecondary, style = Detail)
        BasicTextField(
            value, { text -> change(text.filter { it in '0'..'9' }.take(6)) },
            Modifier.fillMaxWidth().heightIn(min = 48.dp).background(FieldSurface, fieldShape)
                .border(if (focused) 2.dp else 1.dp, if (!valid) WarningColor else if (focused) AccentBlue else FieldLine, fieldShape)
                .onFocusChanged { focused = it.isFocused }.semantics { contentDescription = "Custom duration" }.testTag("timer_amount"),
            textStyle = Field.copy(color = TextPrimary), cursorBrush = SolidColor(AccentBlue), singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { done() }),
            decorationBox = { input ->
                Box(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), Alignment.CenterStart) { input() }
            },
        )
    }
}
