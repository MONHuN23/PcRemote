package com.pcremote.client

import com.pcremote.client.protocol.*

/** Two desk monitors with different scales and a TV, as the PC would describe them. */
internal object DisplayDesk {
    val left = DisplayInfo("left", "DELL U2719D", -2560, 0, 2560, 1440, 1.0, 60.0)
    val main = DisplayInfo("main", "LG 27GL850", 0, 0, 2560, 1440, 1.25, 144.0, primary = true, cursor = true)
    val tv = DisplayInfo("tv", "TCL TV", 2560, 0, 3840, 2160, 2.0, 60.0, nickname = "Living room")
    val screens = listOf(left, main, tv)

    fun place(d: DisplayInfo) = ProfilePlace(d.id, d.x, d.y, d.width, d.height)

    val desktop = DisplayProfile("desktop", "Desktop", "ready", primary = "main", displays = listOf(place(left), place(main)))
    val cinema = DisplayProfile("cinema", "Cinema", "ready", primary = "tv", displays = listOf(ProfilePlace("tv", 0, 0, 3840, 2160)))
    val all = DisplayProfile("all", "All displays", "ready", primary = "main", displays = screens.map(::place))

    fun displays(on: List<DisplayInfo>, result: String? = null) = DisplaysMessage(true, on, result = result)

    /** [state] is what a display that isn't in [on] says. */
    fun setup(
        id: String, on: List<DisplayInfo>, screens: List<DisplayInfo> = this.screens, state: String = "available",
        profiles: List<DisplayProfile> = listOf(desktop, cinema, all), revision: String = "r1", result: String? = null,
    ): DisplaySetupMessage {
        val active = on.map { it.id }.toSet()
        return DisplaySetupMessage(
            id, true, result, revision,
            screens.sortedBy { it.id !in active }.map {
                if (it.id in active) DisplayTarget(it.id, it.name, it.nickname, "active", it.primary, it.x, it.y, it.width, it.height)
                else DisplayTarget(it.id, it.name, it.nickname, state, width = it.width, height = it.height)
            },
            profiles.map { p ->
                p.copy(active = p.ready && p.displays.map { it.id }.toSet() == active && on.any { it.primary && it.id == p.primary })
            },
        )
    }
}
