package com.lumina.cleaner.ui.deck

import kotlin.math.roundToInt

/** Small per-layer cache for the blur radii traversed repeatedly by a drag. */
internal class DeckBlurCache<T : Any>(private val create: (Float) -> T) {
    private val effects = LinkedHashMap<Int, T>(24, 0.75f, true)

    fun at(px: Float): T? {
        if (!px.isFinite() || px <= 0f) return null
        val radius = px.roundToInt().coerceAtLeast(1)
        return effects.getOrPut(radius) {
            if (effects.size == 24) effects.remove(effects.keys.first())
            create(radius.toFloat())
        }
    }
}
