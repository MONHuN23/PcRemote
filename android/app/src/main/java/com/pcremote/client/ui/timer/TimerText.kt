package com.pcremote.client.ui.timer

import com.pcremote.client.protocol.TimerAction
import com.pcremote.client.protocol.TimerOutcome

internal object TimerLimits {
    const val MIN_SECONDS = 1
    const val MAX_SECONDS = 86_400
}

internal enum class TimerUnit(val label: String, val seconds: Int) {
    SECONDS("Seconds", 1), MINUTES("Minutes", 60), HOURS("Hours", 3600);

    /** [text] of this unit in seconds, null when it isn't a whole number within the PC's limits. */
    fun toSeconds(text: String): Int? {
        if (text.isEmpty() || text.length > 6 || text.any { it !in '0'..'9' }) return null
        val total = text.toLong() * seconds
        return total.toInt().takeIf { total in TimerLimits.MIN_SECONDS..TimerLimits.MAX_SECONDS }
    }

    companion object {
        /** Minutes, as in the presets, where they come out even. */
        fun of(seconds: Int) = if (seconds % 60 == 0) MINUTES else SECONDS
    }
}

internal val TimerAction?.label: String get() = when (this) {
    TimerAction.SLEEP -> "Sleep"
    TimerAction.SHUTDOWN -> "Shut down"
    TimerAction.HIBERNATE -> "Hibernate"
    null -> "Power action"
}

internal val TimerAction?.will: String get() = when (this) {
    TimerAction.SLEEP -> "goes to sleep"
    TimerAction.SHUTDOWN -> "shuts down"
    TimerAction.HIBERNATE -> "hibernates"
    null -> "goes off"
}

/** "28:42", "1:02:05" */
internal fun countdown(seconds: Int): String {
    val rest = "%02d".format(seconds % 60)
    return if (seconds < 3600) "${seconds / 60}:$rest" else "${seconds / 3600}:${"%02d".format(seconds / 60 % 60)}:$rest"
}

/** "1 hour 30 minutes" */
internal fun duration(seconds: Int): String = listOf(
    seconds / 3600 to "hour", seconds / 60 % 60 to "minute", seconds % 60 to "second",
).filter { it.first > 0 }.joinToString(" ") { (n, unit) -> "$n $unit${if (n == 1) "" else "s"}" }

/** How the last timer ended, as a sentence. */
internal fun outcomeText(outcome: TimerOutcome): String {
    val action = TimerAction.of(outcome.action)
    val shutdown = action == TimerAction.SHUTDOWN
    return when (outcome.result) {
        "done" -> if (action == TimerAction.HIBERNATE) "The PC hibernated." else "The PC went to sleep."
        "accepted" -> "Windows accepted the shutdown."
        "blocked" -> "The PC is still on. An app may be waiting for you there."
        "unverified" -> "It started, but the PC can’t tell what came of it."
        "failed" -> if (shutdown) "Windows didn’t shut down." else "Windows didn’t go to sleep."
        "other_users" -> "Someone else is signed in too, so Windows didn’t shut down."
        "locked" -> "Windows didn’t shut down, because the PC was locked."
        "canceled" -> "Timer canceled."
        "interrupted" -> "PcRemote was closed on the PC, which ended the timer."
        "missed" -> "Skipped: the PC was asleep or too busy at that time."
        "revoked" -> "Canceled: the PC’s PIN or its permission for the timer changed."
        "display_trial" -> "Skipped: a display change was waiting for an answer."
        "busy" -> "Skipped: another power command was running."
        "not_saved" -> "Skipped: the PC couldn’t save its settings."
        "unavailable" -> "Skipped: the PC no longer offers this."
        else -> "The timer ended without its action."
    }
}

internal fun TimerOutcome.isProblem() = result !in setOf("done", "accepted", "canceled")

/** What to say the moment it ends; null where the screen already shows it. */
internal fun outcomeNews(outcome: TimerOutcome): String? =
    if (outcome.result == "done" || outcome.result == "accepted") null else outcomeText(outcome)
