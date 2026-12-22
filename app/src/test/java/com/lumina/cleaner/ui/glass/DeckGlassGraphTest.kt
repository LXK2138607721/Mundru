package com.lumina.cleaner.ui.glass

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeckGlassGraphTest {
    private val circle = GlassRegion(130, 130, -30f, -100f, 65f, 39f, false)

    @Test
    fun fullResolutionToolbarAndProgressFitTogether() {
        val toolbar = listOf(circle, circle.copy(width = 418, height = 136), circle,
            circle.copy(width = 131), circle.copy(width = 177, height = 104))
        assertTrue(canPackGlass(toolbar))
        assertTrue(canPackGlass(toolbar + circle.copy(width = 200)))
        assertFalse(canPackGlass(toolbar + listOf(circle, circle)))
    }

    @Test
    fun invalidOrOversizedRegionsFallBackWithoutDownscaling() {
        assertFalse(canPackGlass(emptyList()))
        assertFalse(canPackGlass(listOf(circle.copy(width = 0))))
        assertFalse(canPackGlass(listOf(circle.copy(height = -1))))
        assertFalse(canPackGlass(listOf(circle.copy(width = Int.MAX_VALUE))))
        assertTrue(canPackGlass(List(2) { circle.copy(width = 2048) }))
        assertFalse(canPackGlass(List(2) { circle.copy(width = 2049) }))
    }

    @Test
    fun localLensCoordinatesAndClampAreSharedWithTheOriginalOptics() {
        val shader = packedGlassShader()
        assertTrue(shader.contains("renderGlass(pos - origin, origin"))
        assertTrue(shader.contains(GLASS_OPTICS))
        for (channel in "RGB") assertTrue(shader.contains("content.eval(origin + uv$channel)"))
    }
}
