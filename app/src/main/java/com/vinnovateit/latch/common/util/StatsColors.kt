package com.vinnovateit.latch.common.util

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.vinnovateit.latch.core.stats.ChartPaletteSpecs

data class ChartPalette(
    val name: String,
    val description: String,
    val previewDownload: Color,
    val previewUpload: Color
)

object StatsColorPalettes {
    val PALETTES: List<ChartPalette> = ChartPaletteSpecs.ALL.map { spec ->
        ChartPalette(
            name = spec.name,
            description = spec.description,
            previewDownload = Color(spec.downloadColorArgb),
            previewUpload = Color(spec.uploadColorArgb)
        )
    }

    @Composable
    fun resolveColors(paletteName: String): Pair<Color, Color> {
        val primary = MaterialTheme.colorScheme.primary
        val tertiary = MaterialTheme.colorScheme.tertiary
        val spec = ChartPaletteSpecs.findByName(paletteName)
        return if (spec.isDynamic) {
            primary to tertiary
        } else {
            Color(spec.downloadColorArgb) to Color(spec.uploadColorArgb)
        }
    }
}
