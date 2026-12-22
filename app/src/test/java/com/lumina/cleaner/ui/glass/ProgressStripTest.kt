package com.lumina.cleaner.ui.glass

import androidx.compose.ui.unit.Density
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProgressStripTest {
    @Test
    fun centeredPillKeepsFullResolutionAndBlurMargins() {
        val inset = progressStripInset(1224, Density(3.25f))
        assertEquals(288, inset)
        val width = 1224 - inset * 2
        assertEquals(648, width)
        for (pill in listOf(177f, 200f, 260f)) {
            assertTrue(stripContainsPill(inset, width, (1224 - pill) / 2, pill, 45.5f))
        }
        assertFalse(stripContainsPill(inset, width, 469f, 200f, 45.5f))
        assertFalse(stripContainsPill(inset, width, 555f, 200f, 45.5f))
        assertFalse(stripContainsPill(inset, width, 462f, 300f, 45.5f))
    }

    @Test
    fun narrowWindowsAndFullWidthFiltersKeepScreenEdges() {
        assertEquals(0, progressStripInset(600, Density(3.25f)))
        assertTrue(stripContainsPill(0, 600, 0f, 600f, 45.5f))
        for (width in 196..1301) {
            val inset = progressStripInset(width, Density(1f))
            assertEquals(0, inset % 16)
            assertTrue(width - 2 * inset in 196..227)
        }
    }
}
