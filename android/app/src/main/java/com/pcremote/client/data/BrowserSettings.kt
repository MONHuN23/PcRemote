package com.pcremote.client.data

enum class BrowserPlacement(val label: String) {
    DOCK("Navigation row"), OVERLAY("Touchpad overlay"), PANEL("More button only")
}

enum class BrowserAction(val label: String) {
    BACK("Back"), FORWARD("Forward"), CLOSE_TAB("Close tab"), NEW_TAB("New tab"),
    REOPEN("Reopen tab"), PREVIOUS_TAB("Previous tab"), NEXT_TAB("Next tab"), REFRESH("Refresh"),
    ADDRESS("Address bar"), FIND("Find on page"), DOWNLOADS("Downloads"), HISTORY("History"), MENU("Browser menu");

    val wire get() = name.lowercase()
}

data class BrowserSettings(
    val enabled: Boolean = true,
    val automatic: Boolean = true,
    val placement: BrowserPlacement = BrowserPlacement.DOCK,
    val quick: List<BrowserAction> = listOf(BrowserAction.BACK, BrowserAction.FORWARD, BrowserAction.CLOSE_TAB),
) {
    fun choose(index: Int, action: BrowserAction): BrowserSettings {
        val buttons = quick.toMutableList()
        val previous = buttons.indexOf(action)
        if (previous >= 0) buttons[previous] = buttons[index]
        buttons[index] = action
        return copy(quick = buttons)
    }

    fun encode() = "$enabled,$automatic,$placement," + quick.joinToString(",")

    companion object {
        fun decode(value: String?): BrowserSettings {
            val fields = value?.split(',') ?: return BrowserSettings()
            if (fields.size != 6) return BrowserSettings()
            return try {
                val actions = fields.drop(3).map(BrowserAction::valueOf)
                require(actions.distinct().size == 3)
                BrowserSettings(fields[0].toBooleanStrict(), fields[1].toBooleanStrict(),
                    BrowserPlacement.valueOf(fields[2]), actions)
            } catch (_: IllegalArgumentException) {
                BrowserSettings()
            }
        }
    }
}
