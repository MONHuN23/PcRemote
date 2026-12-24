package com.pcremote.client.protocol

private const val MAX_HOSTNAME = 64
private const val MAX_LABEL = 256
private const val MAX_DISPLAYS = 16
private const val MAX_MEDIA_SESSIONS = 32
private const val MAX_DISPLAY_SIDE = 32_768
private const val MAX_DISPLAY_OFFSET = 200_000

internal fun boundedHostname(name: String): String =
    name.filterNot { it.isISOControl() }.take(MAX_HOSTNAME)

/**
 * The same message with list lengths, texts and coordinates limited to what a real PC can
 * send, so a broken or hostile one can't overload the UI. Ids stay whole: they are echoed back.
 */
internal fun ServerMessage.bounded(): ServerMessage = when (this) {
    is HelloMessage -> copy(hostname = boundedHostname(hostname))
    is ErrorMessage -> copy(message = message.take(MAX_LABEL))
    is DisplaysMessage -> copy(
        displays = displays.filter {
            it.width in 1..MAX_DISPLAY_SIDE && it.height in 1..MAX_DISPLAY_SIDE &&
                it.x in -MAX_DISPLAY_OFFSET..MAX_DISPLAY_OFFSET && it.y in -MAX_DISPLAY_OFFSET..MAX_DISPLAY_OFFSET
        }.take(MAX_DISPLAYS).map {
            it.copy(name = it.name.take(MAX_LABEL), nickname = it.nickname?.take(MAX_LABEL))
        },
    )
    is MediaStateMessage -> copy(
        sessions = sessions.take(MAX_MEDIA_SESSIONS).map {
            it.copy(
                app = it.app.take(MAX_LABEL),
                title = it.title.take(MAX_LABEL),
                artist = it.artist.take(MAX_LABEL),
                displayName = it.displayName?.take(MAX_LABEL),
            )
        },
    )
    else -> this
}
