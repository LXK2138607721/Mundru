package com.lumina.cleaner.ui.deck

import org.junit.Assert.*
import org.junit.Test

class DeckBlurCacheTest {
    @Test
    fun `nearby radii share an effect and recent effects are reused`() {
        val created = mutableListOf<Float>()
        val cache = DeckBlurCache { px -> created.add(px); Any() }
        val original = cache.at(12f)
        repeat(119) { assertSame(original, cache.at(12f)) }
        assertSame(original, cache.at(12.001f))
        assertNotSame(original, cache.at(12.7f))
        assertNull(cache.at(0f))
        assertNull(cache.at(0f))
        assertSame(original, cache.at(12f))
        assertEquals(listOf(12f, 13f), created)
        for (radius in 14..37) cache.at(radius.toFloat())
        assertNotSame(original, cache.at(12f))
    }
}
