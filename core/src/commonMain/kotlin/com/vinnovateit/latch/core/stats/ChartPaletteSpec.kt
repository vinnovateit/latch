package com.vinnovateit.latch.core.stats

/**
 * Pure (non-Compose) chart palette definitions shared by Android and Desktop.
 * Colors are stored as ARGB Long values so `:core` stays free of UI dependencies.
 */
data class ChartPaletteSpec(
    val name: String,
    val description: String,
    val downloadColorArgb: Long,
    val uploadColorArgb: Long,
    val isDynamic: Boolean = false
)

object ChartPaletteSpecs {
    const val DEFAULT_NAME = "Material Dynamic"

    val ALL: List<ChartPaletteSpec> = listOf(
        ChartPaletteSpec(
            name = DEFAULT_NAME,
            description = "Adaptive primary & tertiary based on your theme",
            downloadColorArgb = 0xFFC01221L,
            uploadColorArgb = 0xFF7D00B8L,
            isDynamic = true
        ),
        ChartPaletteSpec(
            name = "Emerald & Ocean",
            description = "Classic green download & blue upload",
            downloadColorArgb = 0xFF10B981L,
            uploadColorArgb = 0xFF3B82F6L
        ),
        ChartPaletteSpec(
            name = "Sunset & Violet",
            description = "Warm amber download & deep violet upload",
            downloadColorArgb = 0xFFF59E0BL,
            uploadColorArgb = 0xFF8B5CF6L
        ),
        ChartPaletteSpec(
            name = "Neon Teal & Coral",
            description = "Vibrant teal download & energetic coral upload",
            downloadColorArgb = 0xFF14B8A6L,
            uploadColorArgb = 0xFFF43F5EL
        ),
        ChartPaletteSpec(
            name = "Neon Lime & Magenta",
            description = "",
            downloadColorArgb = 0xFF10E88AL,
            uploadColorArgb = 0xFFFF007FL
        )
    )

    fun findByName(name: String): ChartPaletteSpec =
        ALL.firstOrNull { it.name == name } ?: ALL.first()
}
