package com.pcremote.client.protocol

private const val MAX_HOSTNAME = 64
private const val MAX_LABEL = 256
private const val MAX_DISPLAYS = 16
private const val MAX_MEDIA_SESSIONS = 32
private const val MAX_DISPLAY_SIDE = 32_768
private const val MAX_DISPLAY_OFFSET = 200_000
private const val MAX_WINDOWS = 64
private const val MAX_ACTIONS = 8
private const val MAX_PROFILES = 13 // 12 saved ones and All displays

private fun isPlace(x: Int, y: Int, width: Int, height: Int) =
    width in 1..MAX_DISPLAY_SIDE && height in 1..MAX_DISPLAY_SIDE &&
        x in -MAX_DISPLAY_OFFSET..MAX_DISPLAY_OFFSET && y in -MAX_DISPLAY_OFFSET..MAX_DISPLAY_OFFSET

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
        displays = displays.filter { isPlace(it.x, it.y, it.width, it.height) }.take(MAX_DISPLAYS).map {
            it.copy(name = it.name.take(MAX_LABEL), nickname = it.nickname?.take(MAX_LABEL))
        },
    )
    is DisplaySetupMessage -> copy(
        targets = targets.distinctBy { it.id }.take(MAX_DISPLAYS).map {
            it.copy(name = it.name.take(MAX_LABEL), nickname = it.nickname?.take(MAX_LABEL))
        },
        profiles = profiles.distinctBy { it.id }.take(MAX_PROFILES).map { profile ->
            // A layout that can't be drawn can't be shown before it is tried: then it isn't ready either.
            val drawable = profile.displays.size <= MAX_DISPLAYS &&
                profile.displays.all { isPlace(it.x, it.y, it.width, it.height) }
            profile.copy(name = profile.name.take(MAX_LABEL), displays = if (drawable) profile.displays else emptyList(),
                missing = profile.missing.take(MAX_DISPLAYS).map { it.take(MAX_LABEL) })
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
    is WindowListMessage -> copy(
        // Two rows that stand for the same window would be one of them too many.
        windows = windows.distinctBy { it.ref }.take(MAX_WINDOWS).map { it.bounded() },
        partial = partial || windows.size > MAX_WINDOWS,
    )
    is WindowResultMessage -> copy(window = window?.bounded())
    else -> this
}

private fun ListedWindow.bounded() = copy(name = name.take(MAX_LABEL), title = title?.take(MAX_LABEL),
    appIds = appIds.take(MAX_WINDOWS), actions = actions.take(MAX_ACTIONS))
