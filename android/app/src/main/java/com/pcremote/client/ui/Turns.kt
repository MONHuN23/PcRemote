package com.pcremote.client.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.data.transport.Turns

/**
 * Two phones that share a PC. The buttons read this by themselves: what acts on the PC rests while the other phone is
 * in control. Whatever goes on under a finger has to end when [Turns.lost] goes up.
 */
internal val LocalTurns = compositionLocalOf { Turns() }

internal val UiState.turns: Turns get() = (connectionState as? ConnectionState.Connected)?.turns ?: Turns()

/** For what doesn't act on the PC, such as the way to another panel: it goes on while the other phone is in control. */
@Composable
internal fun OnThisPhone(content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalTurns provides Turns(), content = content)

@Composable
internal fun canAct(enabled: Boolean = true): Boolean = enabled && !LocalTurns.current.busy

internal const val OTHER_PHONE = "The other phone is in control"
internal const val NOT_DONE = "The other phone took control, so this wasn’t done."
