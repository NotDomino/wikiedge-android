package com.dom.wikiedge.storage

/**
 * User-selectable ambient background artwork for the main Chat screen.
 */
enum class ChatBackgroundStyle(
    val id: String,
    val label: String,
    val subtitle: String,
) {
    ASCII_WATER(
        id = "ascii_water",
        label = "ASCII Water",
        subtitle = "Dark still water with ASCII raindrops, live finger wakes, and idle gesture ripples",
    ),
    INTERLOCKING_WEAVE(
        id = "interlocking_weave",
        label = "Woven Lattice",
        subtitle = "Interlocking 45° etched ribbon weave with carved corner swipe cutouts",
    ),
    NONE(
        id = "none",
        label = "Minimal",
        subtitle = "Pure dark obsidian background with no ambient animation",
    );

    companion object {
        val DEFAULT: ChatBackgroundStyle = ASCII_WATER

        fun fromId(raw: String?): ChatBackgroundStyle =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: DEFAULT
    }
}
