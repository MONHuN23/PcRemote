package com.pcremote.client.ui.timer

import android.text.format.DateFormat
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pcremote.client.protocol.TimerAction
import com.pcremote.client.ui.*
import com.pcremote.client.ui.theme.*
import java.util.Date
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

/** The Sleep timer page of Controls. */
@Composable
internal fun TimerPanel(
    state: TimerUiState, now: () -> Long,
    editing: Boolean, onEdit: (Boolean) -> Unit,
    onSet: (TimerAction, Int, PcTimer?) -> Unit, onCancel: (PcTimer) -> Unit, onRefresh: () -> Unit,
) {
    val timer = state.running?.takeUnless { state.stale }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (state.problem != null) Hint(state.problem, WarningColor, "timer_problem")
        when {
            timer != null && !(editing && state.actions.orEmpty().isNotEmpty()) ->
                Running(timer, state, now, onEdit = { onEdit(true) }, onCancel)
            state.actions.isNullOrEmpty() -> {
                Hint(OFF_ON_PC, TextSecondary, "timer_off")
                ActionTile("Check again", Modifier.fillMaxWidth().testTag("timer_refresh"), click = onRefresh)
            }
            state.stale -> Hint("Asking the PC…", TextSecondary, "timer_loading")
            else -> Form(state, timer, onSet, onDiscard = { onEdit(false) })
        }
    }
}

@Composable
private fun Hint(text: String, color: Color, tag: String) =
    Text(text, Modifier.testTag(tag).semantics { liveRegion = LiveRegionMode.Polite }, color, style = Detail)

@Composable
private fun Running(timer: PcTimer, state: TimerUiState, now: () -> Long, onEdit: () -> Unit, onCancel: (PcTimer) -> Unit) {
    val left = secondsLeft(timer, now)
    val urgent = left <= 60
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(if (urgent) NoteSurface else CardSurface)
            .padding(18.dp).testTag("timer_running"),
        Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally,
    ) {
        Icon(Glyphs.Timer, null, Modifier.size(24.dp), if (urgent) WarningColor else AccentBlue)
        Text(timer.action.label, style = Headline)
        if (timer.executing) {
            Text("Starting now", color = WarningColor, style = Section)
        } else {
            Text(countdown(left), Modifier.semantics { contentDescription = "${duration(left)} left" },
                if (urgent) WarningColor else AccentBlue, style = Title.copy(fontSize = 42.sp, lineHeight = 48.sp))
            Text("Ends around ${timeOfDayIn(left)}", color = TextSecondary, style = Detail)
            Box(Modifier.padding(top = 6.dp).fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(CardEdge)) {
                Box(Modifier.fillMaxWidth((left.toFloat() / timer.seconds).coerceIn(0f, 1f)).height(4.dp)
                    .background(if (urgent) WarningColor else AccentBlue))
            }
        }
    }
    if (timer.executing) return
    Text("Runs on the PC, even if this phone disconnects.", color = TextSecondary, style = Detail)
    TimerButtons(timer, state, onEdit, onCancel)
}

/** Edit and Cancel, the second one with a question. */
@Composable
private fun TimerButtons(timer: PcTimer, state: TimerUiState, onEdit: () -> Unit, onCancel: (PcTimer) -> Unit) {
    var asking by rememberSaveable(timer.id, timer.revision) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), Arrangement.spacedBy(8.dp)) {
        val place = Modifier.weight(1f).fillMaxHeight()
        ActionTile("Edit", place.testTag("timer_edit"), enabled = !state.busy && state.actions.orEmpty().isNotEmpty(), click = onEdit)
        ActionTile("Cancel timer", place.testTag("timer_cancel"), enabled = !state.busy) { asking = true }
    }
    if (asking) ConfirmDialog("Cancel the timer?", "The PC stays on.", "Cancel timer", "timer_stop", no = "Keep it",
        onCancel = { asking = false }) {
        asking = false
        onCancel(timer)
    }
}

/** What the way to the timer says about it. */
@Composable
internal fun timerDetail(state: TimerUiState, now: () -> Long): String {
    val timer = state.running?.takeUnless { state.stale }
        ?: return if (state.actions.orEmpty().isEmpty()) "Off on the PC" else "Sleep or shut down later"
    val left = secondsLeft(timer, now)
    return if (timer.executing) "${timer.action.label} · starting now" else "${timer.action.label} in ${countdown(left)}"
}

/** On the first page of Controls: the active timer, or what was last known of it. */
@Composable
internal fun TimerCard(state: TimerUiState, now: () -> Long, onEdit: () -> Unit, onCancel: (PcTimer) -> Unit) {
    val timer = state.running ?: return
    val left = secondsLeft(timer, now)
    val amber = state.stale || left <= 60
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(if (amber) NoteSurface else CardSurface)
            .padding(horizontal = 16.dp, vertical = 12.dp).testTag("timer_card"),
        Arrangement.spacedBy(10.dp),
    ) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
            Icon(Glyphs.Timer, null, Modifier.size(22.dp), if (amber) WarningColor else AccentBlue)
            Column(Modifier.weight(1f)) {
                Text(if (state.stale) "Last seen · ${timer.action.label}" else timer.action.label, style = Body)
                Text(when {
                    timer.executing -> "Starting now"
                    state.stale && left == 0 -> "Its time is over. Reconnect to see what came of it."
                    state.stale -> "Ends around ${timeOfDayIn(left)}. Reconnect to check or cancel it."
                    else -> "Ends around ${timeOfDayIn(left)}"
                }, color = TextSecondary, style = Detail)
            }
            if (!state.stale && !timer.executing) {
                Text(countdown(left), color = if (amber) WarningColor else AccentBlue, style = Headline)
            }
        }
        if (!state.stale && !timer.executing) TimerButtons(timer, state, onEdit, onCancel)
    }
}

@Composable
private fun Form(
    state: TimerUiState, replaces: PcTimer?, onSet: (TimerAction, Int, PcTimer?) -> Unit, onDiscard: () -> Unit,
) {
    val actions = state.actions.orEmpty()
    var picked by rememberSaveable { mutableStateOf(replaces?.action) }
    val action = picked?.takeIf { it in actions } ?: actions.first()
    val start = replaces?.seconds ?: (30 * 60)
    var unit by rememberSaveable { mutableStateOf(TimerUnit.of(start)) }
    var amount by rememberSaveable { mutableStateOf((start / unit.seconds).toString()) }
    var reviewing by rememberSaveable { mutableStateOf(false) }
    val seconds = unit.toSeconds(amount)
    val focus = LocalFocusManager.current

    if (replaces != null) Hint("This replaces the running timer once you confirm it.", WarningColor, "timer_replaces")
    else state.last?.let { Hint("Last timer: ${outcomeText(it)}", if (it.isProblem()) WarningColor else TextSecondary, "timer_last") }

    Label("Action")
    Choices(actions.map { it.label to it }, action, "timer_action", 3) { picked = it }
    Label("Duration")
    Choices(PRESETS.map { "$it min" to it * 60 }, seconds, "timer_preset", 4) {
        unit = TimerUnit.MINUTES
        amount = (it / 60).toString()
        focus.clearFocus()
    }
    OutlinedTextField(
        amount, { text -> amount = text.filter { it in '0'..'9' }.take(6) },
        Modifier.fillMaxWidth().testTag("timer_amount"), label = { Text("Custom") }, singleLine = true,
        isError = seconds == null,
        supportingText = if (seconds == null) ({ Text("From 1 second to 24 hours", Modifier.testTag("timer_invalid")) }) else null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
    )
    Choices(TimerUnit.entries.map { it.label to it }, unit, "timer_unit", 3) { unit = it }
    if (seconds != null) {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(CardSurface).padding(16.dp),
            Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
        ) {
            Text("Estimated finish", Modifier.weight(1f), style = Body)
            // Keeps up with the clock while the page is open.
            var tick by remember { mutableIntStateOf(0) }
            LaunchedEffect(Unit) { while (true) { delay(5000); tick++ } }
            key(tick) { Text(timeOfDayIn(seconds), Modifier.testTag("timer_finish"), AccentBlue, style = Headline) }
        }
    }
    Text("Only for the PC: a TV’s own sleep timer is set on the TV. Keep PcRemote running on the PC.",
        color = TextSecondary, style = Detail)
    ActionTile(if (replaces != null) "Review changes" else "Review timer", Modifier.fillMaxWidth().testTag("timer_review"),
        enabled = seconds != null && !state.busy, primary = true) {
        focus.clearFocus()
        reviewing = true
    }
    if (replaces != null) ActionTile("Discard changes", Modifier.fillMaxWidth().testTag("timer_discard"), flat = true, click = onDiscard)

    if (reviewing && seconds != null) ConfirmDialog(
        if (replaces != null) "Replace the running timer?" else "Start the sleep timer?",
        "The PC ${action.will} in ${duration(seconds)}, around ${timeOfDayIn(seconds)}. " +
            "Save your work before that. An app with unsaved work can hold up a shutdown.",
        if (replaces != null) "Replace" else "Start timer", "timer_start", danger = false,
        onCancel = { reviewing = false },
    ) {
        reviewing = false
        onSet(action, seconds, replaces)
    }
}

@Composable
private fun Label(text: String) =
    Text(text, Modifier.padding(top = 4.dp).semantics { heading() }, TextSecondary, style = Category)

@Composable
private fun <T> Choices(items: List<Pair<String, T>>, chosen: T?, tag: String, perRow: Int, pick: (T) -> Unit) {
    val style = Compact.copy(fontWeight = FontWeight.Medium)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val width = widths(style)
        val widest = items.maxOf { width(it.first) } + 16.dp
        // As many as fit without breaking a word, also with large text.
        val columns = (perRow downTo 1).first { it == 1 || (maxWidth - 8.dp * (it - 1)) / it >= widest }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (row in items.chunked(columns)) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                for ((label, value) in row) ActionTile(label, Modifier.weight(1f).testTag("${tag}_${label.lowercase().replace(' ', '_')}"),
                    chosen = value == chosen, fill = ControlSurface, padding = 6.dp, style = style) { pick(value) }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}
