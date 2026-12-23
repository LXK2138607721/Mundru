package com.lumina.cleaner.ui.deck

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.lumina.cleaner.ui.glass.LocalDeckRenderPolicy
import com.lumina.cleaner.ui.glass.MotionStyle
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

private val SkeletonCardCornerRadius = DEFAULT_PAPER_OUTER_RADIUS_DP.dp
private val SkeletonCardShape = RoundedCornerShape(SkeletonCardCornerRadius)
private val DarkroomRevealEasing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

/**
 * 冷启动三层景深液态玻璃骨架 + 140ms 极速隐形门控 (DeckGlassLoadingOverlay)
 *
 * 视觉与性能约束：
 * 1. 与 [CardStack] / [DeckCard] 严格共享水平边距 (24.dp)、圆角 (24.dp) 及三层静息景深坐标
 *    ([DeckDepthModel.interpolateSecondLayer] / [DeckDepthModel.interpolateThirdLayer])，首图就绪后原地显影零跳变；
 * 2. 若冷启动在 [ColdStartLoadPolicy.SKELETON_REVEAL_DELAY_MS] (140ms) 内完成，则全程不渲染骨架，避免一闪而过；
 * 3. 加载结束并完成淡出后，无限光带动画随 [AnimatedVisibility] 彻底移出组合树，主界面静置保持严格 0 帧刷新。
 */
@Composable
internal fun DeckGlassLoadingOverlay(
    isLoading: Boolean,
    isDarkTheme: Boolean,
    modifier: Modifier = Modifier
) {
    var skeletonRevealed by remember { mutableStateOf(false) }

    LaunchedEffect(isLoading) {
        if (isLoading) {
            delay(ColdStartLoadPolicy.SKELETON_REVEAL_DELAY_MS)
            skeletonRevealed = true
        } else {
            skeletonRevealed = false
        }
    }

    AnimatedVisibility(
        visible = skeletonRevealed,
        enter = fadeIn(animationSpec = tween(durationMillis = ColdStartLoadPolicy.SKELETON_FADE_IN_MS)),
        exit = fadeOut(animationSpec = tween(durationMillis = ColdStartLoadPolicy.SKELETON_FADE_OUT_MS)),
        modifier = modifier
    ) {
        DeckGlassSkeletonStack(isDarkTheme = isDarkTheme)
    }
}

/**
 * 真实卡堆首次冷启动暗房显影容器：
 * 仅在首次由加载态落盘为真图时执行一次 230ms 极克制显影（透明度 0->1、缩放 0.976->1、微上浮 6dp->0），
 * 动画落定后 [hasSettled] 置真，零常驻图层与零额外开销。
 */
@Composable
internal fun DeckDarkroomRevealBox(
    revealed: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val progress = remember { Animatable(if (revealed) 1f else 0f) }
    var hasSettled by remember { mutableStateOf(revealed) }

    LaunchedEffect(revealed) {
        if (revealed && !hasSettled) {
            progress.snapTo(0f)
            progress.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = ColdStartLoadPolicy.DARKROOM_REVEAL_DURATION_MS,
                    easing = DarkroomRevealEasing
                )
            )
            hasSettled = true
        }
    }

    val density = LocalDensity.current
    val initialOffsetPx = with(density) { ColdStartLoadPolicy.DARKROOM_REVEAL_INITIAL_OFFSET_Y_DP.dp.toPx() }

    Box(
        modifier = modifier.then(
            if (!revealed) {
                Modifier.graphicsLayer { alpha = 0f }
            } else if (hasSettled) {
                Modifier
            } else {
                Modifier.graphicsLayer {
                    val p = progress.value.coerceIn(0f, 1f)
                    alpha = p
                    val scale = ColdStartLoadPolicy.DARKROOM_REVEAL_INITIAL_SCALE +
                        (1f - ColdStartLoadPolicy.DARKROOM_REVEAL_INITIAL_SCALE) * p
                    scaleX = scale
                    scaleY = scale
                    translationY = initialOffsetPx * (1f - p)
                }
            }
        ),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

@Composable
private fun DeckGlassSkeletonStack(
    isDarkTheme: Boolean,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val isSimpleMode = LocalDeckRenderPolicy.current.style == MotionStyle.SIMPLE
    val paperColors = remember(isDarkTheme) { deckPhotoPaperColors(isDarkTheme) }
    val secondMetrics = remember { DeckDepthModel.interpolateSecondLayer(0f) }
    val thirdMetrics = remember { DeckDepthModel.interpolateThirdLayer(0f) }

    val sweepPhase: Float = if (isSimpleMode) {
        -1f
    } else {
        val transition = rememberInfiniteTransition(label = "deck_darkroom_shimmer")
        val animated by transition.animateFloat(
            initialValue = -0.55f,
            targetValue = 1.55f,
            animationSpec = infiniteRepeatable(
                animation = tween(
                    durationMillis = ColdStartLoadPolicy.SHIMMER_CYCLE_MS,
                    easing = LinearEasing
                ),
                repeatMode = RepeatMode.Restart
            ),
            label = "deck_darkroom_sweep"
        )
        animated
    }

    val photoTopColor = if (isDarkTheme) Color(0xFF1B1C22) else Color(0xFFEEECE6)
    val photoBottomColor = if (isDarkTheme) Color(0xFF14151A) else Color(0xFFE5E3DD)
    val paperGeomModifier = Modifier.layout { measurable, constraints ->
        val maxW = if (constraints.hasBoundedWidth) constraints.maxWidth else (320.dp.roundToPx())
        val maxH = if (constraints.hasBoundedHeight) constraints.maxHeight else (426.dp.roundToPx())
        val geom = measurePaper(maxW, maxH, DEFAULT_PAPER_PHOTO_RATIO, density.density)
        val child = measurable.measure(Constraints.fixed(geom.outerWidthPx, geom.outerHeightPx))
        layout(geom.outerWidthPx, geom.outerHeightPx) {
            child.place(0, 0)
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp),
        contentAlignment = Alignment.Center
    ) {
        if (!isSimpleMode) {
            // 第 3 层：远景沉底相片纸卡
            SkeletonDepthLayerCard(
                paperColors = paperColors,
                innerFillColor = if (isDarkTheme) Color(0xFF111216) else Color(0xFFE2E0DA),
                rimAlpha = if (isDarkTheme) 0.14f else 0.45f,
                modifier = paperGeomModifier
                    .graphicsLayer {
                        scaleX = thirdMetrics.scale
                        scaleY = thirdMetrics.scale
                        translationY = with(density) { thirdMetrics.offsetYDp.dp.toPx() }
                    }
            )

            // 第 2 层：中景过渡相片纸卡
            SkeletonDepthLayerCard(
                paperColors = paperColors,
                innerFillColor = if (isDarkTheme) Color(0xFF15161B) else Color(0xFFE8E6E0),
                rimAlpha = if (isDarkTheme) 0.22f else 0.62f,
                modifier = paperGeomModifier
                    .graphicsLayer {
                        scaleX = secondMetrics.scale
                        scaleY = secondMetrics.scale
                        translationY = with(density) { secondMetrics.offsetYDp.dp.toPx() }
                    }
            )
        }

        // 第 1 层：前景相片纸占位卡（暖白/石墨相纸框 + 内图区压边与可选斜向柔光扫掠）
        Surface(
            shape = SkeletonCardShape,
            color = paperColors.surface,
            modifier = paperGeomModifier.then(
                if (isSimpleMode) {
                    Modifier
                } else {
                    Modifier.shadow(
                        elevation = 20.dp,
                        shape = SkeletonCardShape,
                        clip = false,
                        ambientColor = Color.Black.copy(alpha = if (isDarkTheme) 0.24f else 0.06f),
                        spotColor = Color.Black.copy(alpha = if (isDarkTheme) 0.30f else 0.10f)
                    )
                }
            )
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithCache {
                        val w = size.width.coerceAtLeast(1f)
                        val h = size.height.coerceAtLeast(1f)
                        val defaultInset = (DEFAULT_PAPER_INSET_DP * density.density).roundToInt()
                        val maxInset = ((minOf(w, h) * MAX_PAPER_INSET_FRACTION).toInt()).coerceAtLeast(0)
                        val inset = minOf(defaultInset, maxInset).toFloat()
                        val radiusScale = if (defaultInset > 0) (inset / defaultInset).coerceIn(0f, 1f) else 1f
                        val outerR = (DEFAULT_PAPER_OUTER_RADIUS_DP * density.density * radiusScale)
                            .coerceIn(inset, minOf(w, h) * 0.5f)
                        val innerR = (outerR - inset).coerceAtLeast(0f)
                        val innerW = (w - inset * 2f).coerceAtLeast(1f)
                        val innerH = (h - inset * 2f).coerceAtLeast(1f)
                        val innerCorner = CornerRadius(innerR, innerR)
                        val innerTopLeft = Offset(inset, inset)
                        val innerSize = Size(innerW, innerH)
                        val innerClipPath = Path().apply {
                            addRoundRect(RoundRect(inset, inset, inset + innerW, inset + innerH, innerCorner))
                        }

                        val photoBrush = Brush.verticalGradient(
                            colors = listOf(photoTopColor, photoBottomColor),
                            startY = inset,
                            endY = inset + innerH
                        )
                        val borderWidth = if (isSimpleMode) 1.dp.toPx() else 0.75.dp.toPx()
                        val borderInset = borderWidth * 0.5f
                        val borderCorner = CornerRadius((outerR - borderInset).coerceAtLeast(0f))
                        val borderStroke = Stroke(width = borderWidth)
                        val matStroke = Stroke(width = maxOf(0.5.dp.toPx(), 1f))

                        val sweepPeakColor = Color.White.copy(alpha = if (isDarkTheme) 0.065f else 0.36f)
                        val sweepEdgeColor = Color.White.copy(alpha = if (isDarkTheme) 0.022f else 0.12f)
                        val bandWidth = innerW * 0.62f

                        onDrawBehind {
                            drawRoundRect(
                                brush = photoBrush,
                                topLeft = innerTopLeft,
                                size = innerSize,
                                cornerRadius = innerCorner
                            )
                            if (!isSimpleMode) {
                                clipPath(innerClipPath) {
                                    val centerX = inset + sweepPhase * innerW
                                    val shimmerBrush = Brush.linearGradient(
                                        colors = listOf(
                                            Color.Transparent,
                                            sweepEdgeColor,
                                            sweepPeakColor,
                                            sweepEdgeColor,
                                            Color.Transparent
                                        ),
                                        start = Offset(centerX - bandWidth, inset),
                                        end = Offset(centerX + bandWidth, inset + innerH * 0.52f)
                                    )
                                    drawRect(brush = shimmerBrush, topLeft = innerTopLeft, size = innerSize)
                                }
                            }
                            drawRoundRect(
                                color = paperColors.innerMatBorder,
                                topLeft = innerTopLeft,
                                size = innerSize,
                                cornerRadius = innerCorner,
                                style = matStroke
                            )
                            drawRoundRect(
                                color = paperColors.outerBorder,
                                topLeft = Offset(borderInset, borderInset),
                                size = Size((w - borderInset * 2f).coerceAtLeast(1f), (h - borderInset * 2f).coerceAtLeast(1f)),
                                cornerRadius = borderCorner,
                                style = borderStroke
                            )
                        }
                    }
            )
        }
    }
}

@Composable
private fun SkeletonDepthLayerCard(
    paperColors: PhotoPaperColors,
    innerFillColor: Color,
    rimAlpha: Float,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    Surface(
        shape = SkeletonCardShape,
        color = paperColors.surface,
        modifier = modifier
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawWithCache {
                    val w = size.width.coerceAtLeast(1f)
                    val h = size.height.coerceAtLeast(1f)
                    val defaultInset = (DEFAULT_PAPER_INSET_DP * density.density).roundToInt()
                    val maxInset = ((minOf(w, h) * MAX_PAPER_INSET_FRACTION).toInt()).coerceAtLeast(0)
                    val inset = minOf(defaultInset, maxInset).toFloat()
                    val radiusScale = if (defaultInset > 0) (inset / defaultInset).coerceIn(0f, 1f) else 1f
                    val outerR = (DEFAULT_PAPER_OUTER_RADIUS_DP * density.density * radiusScale)
                        .coerceIn(inset, minOf(w, h) * 0.5f)
                    val innerR = (outerR - inset).coerceAtLeast(0f)
                    val innerCorner = CornerRadius(innerR, innerR)
                    val innerTopLeft = Offset(inset, inset)
                    val innerSize = Size((w - inset * 2f).coerceAtLeast(1f), (h - inset * 2f).coerceAtLeast(1f))
                    val borderWidth = 0.75.dp.toPx()
                    val borderInset = borderWidth * 0.5f
                    val borderCorner = CornerRadius((outerR - borderInset).coerceAtLeast(0f))
                    val borderStroke = Stroke(width = borderWidth)
                    val matStroke = Stroke(width = maxOf(0.5.dp.toPx(), 1f))
                    onDrawBehind {
                        drawRoundRect(
                            color = innerFillColor,
                            topLeft = innerTopLeft,
                            size = innerSize,
                            cornerRadius = innerCorner
                        )
                        drawRoundRect(
                            color = paperColors.innerMatBorder.copy(alpha = paperColors.innerMatBorder.alpha * rimAlpha),
                            topLeft = innerTopLeft,
                            size = innerSize,
                            cornerRadius = innerCorner,
                            style = matStroke
                        )
                        drawRoundRect(
                            color = paperColors.outerBorder.copy(alpha = paperColors.outerBorder.alpha * rimAlpha.coerceAtLeast(0.5f)),
                            topLeft = Offset(borderInset, borderInset),
                            size = Size((w - borderInset * 2f).coerceAtLeast(1f), (h - borderInset * 2f).coerceAtLeast(1f)),
                            cornerRadius = borderCorner,
                            style = borderStroke
                        )
                    }
                }
        )
    }
}
