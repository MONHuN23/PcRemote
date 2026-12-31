package com.pcremote.client.ui.timer

import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.protocol.*
import com.pcremote.client.ui.NOT_DONE
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The timer that runs on the PC, as last reported. */
data class PcTimer(
    val id: String,
    val revision: Long,
    /** null = one that a newer PC knows. */
    val action: TimerAction?,
    val seconds: Int,
    /** On the phone's own clock, so that neither side's time of day matters. */
    val endsAtMs: Long,
    val executing: Boolean = false,
) {
    fun secondsLeft(nowMs: Long): Int = ((endsAtMs - nowMs).coerceAtLeast(0L) + 999).div(1000).toInt()
}

data class TimerUiState(
    /** What the PC's timer offers. null: no timer there; empty: the PC doesn't allow it now. */
    val actions: List<TimerAction>? = null,
    val running: PcTimer? = null,
    /** The connection is gone: [running] is only what was known then. */
    val stale: Boolean = false,
    val last: TimerOutcome? = null,
    /** A command waits for the PC's answer. */
    val busy: Boolean = false,
    /** Why the last command changed nothing. */
    val problem: String? = null,
) {
    /** Sleep, restart and shut down have to wait for it. */
    val active: Boolean get() = running != null && !stale
}

/**
 * The phone's side of the PC's sleep timer. The PC owns it: this only shows what the PC reports,
 * and after a lost answer it asks again instead of repeating the command.
 */
internal class TimerLink(
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val send: (ClientMessage) -> Boolean,
    private val state: () -> TimerUiState,
    private val update: (TimerUiState) -> Unit,
    private val notify: (String) -> Unit,
    /** The PC begins with the action. */
    private val begins: (TimerAction?) -> Unit,
    /** What became of it, with the text for the user (null: nothing to say). */
    private val ended: (text: String?, stillGoing: Boolean) -> Unit,
) {
    private var pending: String? = null
    private var timeout: Job? = null
    private var warning: Job? = null
    private var warned: Pair<String, Long>? = null
    /** The first answer of a connection is no news. */
    private var known = false

    fun sessionChanged(connected: ConnectionState.Connected?) {
        settle()
        known = false
        warning?.cancel()
        val old = state()
        if (connected == null) {
            if (old.actions == null) return
            // One that was being carried out isn't running any more, whatever came of it.
            update(old.copy(stale = true, busy = false, problem = null, running = old.running?.takeUnless { it.executing }))
            return
        }
        if (connected.timer == null) return update(TimerUiState())
        update(TimerUiState(connected.timer, old.running, stale = true))
        refresh()
    }

    fun refresh() {
        if (state().actions != null && pending == null) send(TimerGetMessage(newId()))
    }

    /** The user looks at it: what went wrong before is old news. */
    fun opened() {
        if (pending == null) update(state().copy(problem = null))
        refresh()
    }

    /** Start one, or replace exactly [replaces]. */
    fun set(action: TimerAction, seconds: Int, replaces: PcTimer?) =
        command { TimerSetMessage(it, action, seconds, replaces?.id, replaces?.revision) }

    fun cancel(timer: PcTimer) = command { TimerCancelMessage(it, timer.id, timer.revision) }

    private fun command(message: (String) -> ClientMessage) {
        if (pending != null) return
        val id = newId()
        if (!send(message(id))) return
        pending = id
        update(state().copy(busy = true, problem = null))
        timeout = scope.launch {
            delay(ANSWER_WAIT_MS)
            settle()
            update(state().copy(busy = false, problem = "The PC didn’t answer. This is what it says now."))
            refresh() // never the command again: it may have arrived
        }
    }

    /** The other phone took control: the timer is as it was. */
    fun giveUp(): Boolean {
        if (pending == null) return false
        settle()
        update(state().copy(busy = false, problem = NOT_DONE))
        refresh()
        return true
    }

    private fun settle() {
        timeout?.cancel()
        pending = null
    }

    fun onState(msg: TimerStateMessage) {
        val old = state()
        if (old.actions == null) return
        val timer = msg.timer?.let {
            PcTimer(it.id, it.revision, TimerAction.of(it.action), it.seconds,
                clock() + it.remainingMs.coerceIn(0L, MAX_LEFT_MS), it.state != "running")
        }
        var next = TimerUiState(msg.actions.mapNotNull(TimerAction::of).distinct(), timer, last = msg.last,
            busy = pending != null, problem = old.problem)
        if (msg.requestId != null && msg.requestId == pending) {
            settle()
            next = next.copy(busy = false, problem = refusal(msg.result))
            if (msg.result == "ok" && timer != null) notify("Timer started on the PC")
        }
        val first = !known
        known = true
        update(next)
        when {
            timer?.executing == true -> if (first || old.running?.executing != true) begins(timer.action)
            timer != null -> watchLastMinute(timer)
            // On a new connection only if this phone last saw it running.
            msg.last != null && msg.last != old.last && (!first || old.running != null) ->
                ended(outcomeNews(msg.last), msg.last.result == "accepted")
        }
        if (timer == null || timer.executing) warning?.cancel()
    }

    private fun watchLastMinute(timer: PcTimer) {
        val key = timer.id to timer.revision
        if (warned == key) return
        warning?.cancel()
        warning = scope.launch {
            delay((timer.endsAtMs - clock() - LAST_MINUTE_MS).coerceAtLeast(0L))
            warned = key
            // Whoever sets less than a minute has just read the same.
            if (timer.seconds * 1000L > LAST_MINUTE_MS) {
                notify("The PC ${timer.action.will} in less than a minute. Save your work.")
            }
        }
    }

    private fun newId() = UUID.randomUUID().toString()

    companion object {
        const val ANSWER_WAIT_MS = 5000L
        const val LAST_MINUTE_MS = 60_000L
        private const val MAX_LEFT_MS = TimerLimits.MAX_SECONDS * 1000L
    }
}

private fun refusal(result: String?): String? = when (result) {
    "ok", null -> null
    "stale" -> "The timer has changed meanwhile. This is what the PC says now."
    "too_late" -> "Too late: the PC has already begun."
    "disabled" -> null // the page says how to allow it
    "unavailable" -> "This PC doesn’t offer that now."
    else -> "The PC couldn’t save the timer, so nothing changed."
}
