package com.vinnovateit.latch.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * The accent seed colours the whole scheme is generated from.
 *
 * Single source of truth for the name -> seed mapping: theme generation,
 * the settings picker swatches and the home-screen widget all resolve
 * through here, so they can never disagree. (The widget previously had its
 * own copy and had silently lost Yellow and custom hex values.)
 *
 * Names are the persisted setting values, so they must not change. Pink is
 * no longer offered in the picker but remains resolvable for settings
 * saved before it was dropped.
 */
object AccentSeeds {
    val Red = Color(0xFFC01221)
    val Blue = Color(0xFF005AC1)
    val Green = Color(0xFF0F5223)
    val Purple = Color(0xFF7D00B8)
    val Pink = Color(0xFFD81B60)
    val Yellow = Color(0xFFF5B300)

    /** Display name -> seed, in the order the settings picker shows them. */
    val ordered: List<Pair<String, Color>> = listOf(
        "Red" to Red,
        "Blue" to Blue,
        "Green" to Green,
        "Purple" to Purple,
        "Yellow" to Yellow,
    )

    /**
     * Red is the fallback for any unrecognised value. A "#RRGGBB" hex string
     * (the custom colour picker's persisted form) resolves to that colour.
     */
    fun forName(name: String): Color = when (name) {
        "Blue" -> Blue
        "Green" -> Green
        "Purple" -> Purple
        "Pink" -> Pink
        "Yellow" -> Yellow
        else -> parseHexOrNull(name) ?: Red
    }

    /** Parses "#RRGGBB" (or "RRGGBB"), or null if [value] isn't a valid hex colour. */
    fun parseHexOrNull(value: String): Color? {
        val hex = value.removePrefix("#")
        if (hex.length != 6) return null
        val rgb = hex.toIntOrNull(16) ?: return null
        return Color(0xFF000000.toInt() or rgb)
    }
}
