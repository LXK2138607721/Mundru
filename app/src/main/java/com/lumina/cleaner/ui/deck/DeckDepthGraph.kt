package com.lumina.cleaner.ui.deck

import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.dp
import com.lumina.cleaner.core.model.PhotoItem
import kotlin.math.roundToInt

internal object CardGraphTrial {
    const val EXTRA = "com.lumina.cleaner.CARD_GRAPH"
    val enabled = mutableStateOf(false)
}

internal fun canGroupDepthCards(
    promotedOffset: Int,
    vortex: Boolean,
    rear: List<PhotoItem>
): Boolean = promotedOffset == 0 && !vortex && rear.size in 1..3 &&
    rear.all { it.canReuseDeckBitmap() }

// The rear stack is one render pass in the same parent as the front card.
// Compose retains layout, image callbacks, shadow, rounded shape and border.
// A single draw observer updates all depth nodes from the original motion model.
@RequiresApi(31)
internal class DeckDepthGraph {
    private val effects = DeckBlurCache { px ->
        RenderEffect.createBlurEffect(px, px, Shader.TileMode.CLAMP)
    }

    inner class Card(val id: Long) {
        private val face = RenderNode("Mundru.Card.Face").apply { setClipToBounds(true) }
        private val retained = RenderNode("Mundru.Card.FixedBlur").apply {
            setUseCompositingLayer(true, null)
            setClipToBounds(true)
        }
        private val body = RenderNode("Mundru.Card.Body").apply {
            setClipToBounds(false)
            setHasOverlappingRendering(true)
        }
        private val pose = GraphicsLayerScope()

        val capture = Modifier.drawWithContent { record(body) }

        fun depth(fixed: Boolean) = Modifier.drawWithContent {
            record(face)
            val canvas = drawContext.canvas.nativeCanvas
            if (fixed) {
                val resized = retained.setPosition(0, 0, face.width, face.height)
                if (resized || !retained.hasDisplayList()) {
                    val c = retained.beginRecording()
                    try {
                        c.drawRenderNode(face)
                    } finally {
                        retained.endRecording()
                    }
                }
                canvas.drawRenderNode(retained)
            } else {
                canvas.drawRenderNode(face)
            }
        }

        fun draw(
            scope: DrawScope, slot: Int, frontId: Long, motion: DeckCardMotionState,
            controller: DeckStageMotionController, bloom: Float,
            scatter: DeckScatterPose? = null,
            simpleMode: Boolean = false
        ) {
            // A promoted card can leave a return transform on the previous slot.
            pose.translationX = 0f
            pose.translationY = 0f
            pose.rotationZ = 0f
            pose.scaleX = 1f
            pose.scaleY = 1f
            pose.alpha = 1f
            pose.applyRearDepthTransform(slot, id, 0, frontId, motion, controller, scope, bloom, scatter, simpleMode)
            val blur = if (slot == 1) {
                computeDeckRoleDepthBlurDp(slot, id, frontId, 0, false, motion, controller) { bloom }
            } else retainedDeckBlurDp
            val px = with(scope) { blur.dp.toPx() }
            face.setRenderEffect(if (blur > 0.5f && px > 1f) effects.at(px) else null)

            val left = ((scope.size.width - body.width) * 0.5f).roundToInt()
            val top = ((scope.size.height - body.height) * 0.5f).roundToInt()
            body.setPosition(left, top, left + body.width, top + body.height)
            body.scaleX = pose.scaleX
            body.scaleY = pose.scaleY
            body.translationX = pose.translationX
            body.translationY = pose.translationY
            body.rotationZ = pose.rotationZ
            body.alpha = pose.alpha
            scope.drawContext.canvas.nativeCanvas.drawRenderNode(body)
        }

        fun release() {
            body.discardDisplayList()
            retained.discardDisplayList()
            face.discardDisplayList()
        }
    }

    fun stack(
        cards: List<Card>, frontId: Long, motion: DeckCardMotionState,
        controller: DeckStageMotionController, bloomProgress: () -> Float,
        scatterPoseProvider: ((Long) -> DeckScatterPose)? = null,
        simpleMode: Boolean = false
    ): Modifier = Modifier.graphicsLayer().drawWithContent {
        val bloom = bloomProgress().coerceIn(0f, 1f)
        for (index in cards.indices.reversed()) {
            val card = cards[index]
            card.draw(this, index + 1, frontId, motion, controller, bloom, scatterPoseProvider?.invoke(card.id), simpleMode)
        }
    }

    private fun ContentDrawScope.record(node: RenderNode) {
        val width = size.width.roundToInt()
        val height = size.height.roundToInt()
        if (width < 1 || height < 1) {
            node.discardDisplayList()
            return
        }
        node.setPosition(node.left, node.top, node.left + width, node.top + height)
        val previous = drawContext.canvas
        val recording = node.beginRecording()
        try {
            drawContext.canvas = Canvas(recording)
            drawContent()
        } finally {
            drawContext.canvas = previous
            node.endRecording()
        }
    }
}
