package com.lumina.cleaner.ui.glass

import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas

internal object DeckGlassTrial {
    const val EXTRA = "com.lumina.cleaner.DECK_GLASS_GRAPH"
    val enabled = mutableStateOf(false)
}

internal const val MAX_LENSES = 6

// Only full-resolution controls are eligible. Pack horizontally so each lens keeps
// its original pixel centres and local edge clamps, including during press scaling.
internal data class GlassRegion(
    val width: Int, val height: Int, val dx: Float, val dy: Float,
    val corner: Float, val refraction: Float, val dark: Boolean
)

internal fun canPackGlass(regions: List<GlassRegion>): Boolean =
    regions.size in 1..MAX_LENSES &&
        regions.all { it.width in 1..4096 && it.height in 1..4096 } &&
        regions.sumOf { it.width } <= 4096

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal class DeckGlassGraph {
    private val inputs = LinkedHashMap<Lens, Input>()
    private val shader = RuntimeShader(packedGlassShader())
    private val samples = RenderNode("Mundru.Glass.Samples")
    private val material = RenderNode("Mundru.Glass.Material").apply {
        setUseCompositingLayer(true, null)
    }
    private val recorder = CanvasDrawScope()
    private var needsRepack = false

    fun invalidate() {
        needsRepack = true
    }

    private data class Input(val strip: GraphicsLayer, val region: GlassRegion)

    // Each composable retains its own stable reference even when a sibling is
    // inserted, resized or removed. Never expose atlas offsets to composition.
    inner class Lens {
        private val window = RenderNode("Mundru.Glass.Window")

        fun bind(x: Int, region: GlassRegion) {
            window.setPosition(0, 0, region.width, region.height)
            val c = window.beginRecording()
            try {
                c.clipRect(0, 0, region.width, region.height)
                c.translate(-x.toFloat(), 0f)
                c.drawRenderNode(material)
            } finally {
                window.endRecording()
            }
        }

        fun draw(scope: DrawScope, strip: GraphicsLayer, region: GlassRegion): Boolean {
            val canvas = scope.drawContext.canvas.nativeCanvas
            if (!canvas.isHardwareAccelerated) return false
            val old = inputs[this]
            // HWUI can discard a detached subtree while the Compose handle lives on.
            if (needsRepack || old?.strip !== strip || old.region != region || !window.hasDisplayList() ||
                !samples.hasDisplayList() || !material.hasDisplayList()) {
                val regions = inputs.mapNotNull { (lens, input) -> input.region.takeUnless { lens === this } }
                if (!canPackGlass(regions + region)) {
                    detach()
                    return false
                }
                inputs[this] = Input(strip, region)
                record(scope)
                needsRepack = false
            }
            canvas.drawRenderNode(window)
            return true
        }

        fun detach() {
            if (inputs.remove(this) == null) return
            window.discardDisplayList()
            needsRepack = true
            if (inputs.isEmpty()) {
                material.discardDisplayList()
                samples.discardDisplayList()
            }
        }
    }

    private fun record(scope: DrawScope) {
        val width = inputs.values.sumOf { it.region.width }
        val height = inputs.values.maxOf { it.region.height }
        samples.setPosition(0, 0, width, height)
        val canvas = samples.beginRecording()
        try {
            var left = 0
            inputs.values.forEachIndexed { index, input ->
                val region = input.region
                canvas.save()
                canvas.clipRect(left, 0, left + region.width, region.height)
                canvas.translate(left + region.dx, region.dy)
                recorder.draw(scope, scope.layoutDirection, Canvas(canvas), scope.size) {
                    drawLayer(input.strip)
                }
                canvas.restore()
                shader.setFloatUniform("bounds$index", left.toFloat(), region.width.toFloat(), region.height.toFloat())
                shader.setFloatUniform("optics$index", region.corner, region.refraction, if (region.dark) 1f else 0f)
                left += region.width
            }
        } finally {
            samples.endRecording()
        }
        samples.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "content"))
        material.setPosition(0, 0, width, height)
        val c = material.beginRecording()
        try {
            c.drawRenderNode(samples)
        } finally {
            material.endRecording()
        }
        var left = 0
        inputs.forEach { (lens, input) ->
            lens.bind(left, input.region)
            left += input.region.width
        }
    }
}

internal fun packedGlassShader(): String = buildString {
    appendLine("uniform shader content;")
    for (i in 0 until MAX_LENSES) {
        appendLine("uniform float3 bounds$i; uniform float3 optics$i;")
    }
    appendLine(GLASS_OPTICS)
    appendLine("half4 main(float2 pos) {")
    appendLine("float3 b = bounds0; float3 o = optics0;")
    for (i in 1 until MAX_LENSES) {
        appendLine("if (pos.x >= b.x + b.y) { b = bounds$i; o = optics$i; }")
    }
    appendLine("float2 origin = float2(b.x, 0.0);")
    appendLine("return renderGlass(pos - origin, origin, b.yz, o.x, o.y, o.z > 0.5 ? 0.18 : 0.14, o.z); }")
}
