package com.vinnovateit.latch.ui.theme

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AccentSeedsTest {

    @Test
    fun pinkResolvesToPinkNotRedFallback() {
        assertEquals(Color(0xFFD81B60), AccentSeeds.forName("Pink"))
    }

    @Test
    fun yellowResolvesToYellow() {
        assertEquals(Color(0xFFF5B300), AccentSeeds.forName("Yellow"))
    }

    @Test
    fun customHexResolvesToThatColor() {
        assertEquals(Color(0xFF112233), AccentSeeds.forName("#112233"))
    }

    @Test
    fun unknownFallsBackToRed() {
        assertEquals(AccentSeeds.Red, AccentSeeds.forName("Chartreuse"))
        assertEquals(AccentSeeds.Red, AccentSeeds.forName("#XYZ"))
    }

    @Test
    fun parseHexRejectsMalformed() {
        assertNull(AccentSeeds.parseHexOrNull("#12345"))
        assertNull(AccentSeeds.parseHexOrNull("nothex!"))
    }
}
