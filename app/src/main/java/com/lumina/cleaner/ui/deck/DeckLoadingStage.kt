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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

private val SkeletonCardCornerRadius = 24.dp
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
    val secondMetrics = remember { DeckDepthModel.interpolateSecondLayer(0f) }
    val thirdMetrics = remember { DeckDepthModel.interpolateThirdLayer(0f) }

    val transition = rememberInfiniteTransition(label = "deck_darkroom_shimmer")
    val sweepPhase by transition.animateFloat(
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

    val thirdSurfaceColor = if (isDarkTheme) Color(0xFF111216) else Color(0xFFE5E5E0)
    val secondSurfaceColor = if (isDarkTheme) Color(0xFF15161B) else Color(0xFFEBEBE6)
    val frontTopColor = if (isDarkTheme) Color(0xFF1B1C22) else Color(0xFFF5F5F1)
    val frontBottomColor = if (isDarkTheme) Color(0xFF14151A) else Color(0xFFECECE7)

    val frontRimColors = remember(isDarkTheme) {
        if (isDarkTheme) {
            listOf(
                Color.White.copy(alpha = 0.34f),
                Color.White.copy(alpha = 0.14f),
                Color.White.copy(alpha = 0.05f),
                Color.White.copy(alpha = 0.10f),
                Color.White.copy(alpha = 0.22f)
            )
        } else {
            listOf(
                Color.White.copy(alpha = 0.86f),
                Color.White.copy(alpha = 0.42f),
                Color.White.copy(alpha = 0.14f),
                Color.White.copy(alpha = 0.26f),
                Color.White.copy(alpha = 0.56f)
            )
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp),
        contentAlignment = Alignment.Center
    ) {
        // 第 3 层：远景沉底磨砂卡
        SkeletonDepthLayerCard(
            baseColor = thirdSurfaceColor,
            rimAlpha = if (isDarkTheme) 0.10f else 0.42f,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.75f)
                .graphicsLayer {
                    scaleX = thirdMetrics.scale
                    scaleY = thirdMetrics.scale
                    translationY = with(density) { thirdMetrics.offsetYDp.dp.toPx() }
                }
        )

        // 第 2 层：中景过渡磨砂卡
        SkeletonDepthLayerCard(
            baseColor = secondSurfaceColor,
            rimAlpha = if (isDarkTheme) 0.17f else 0.58f,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.75f)
                .graphicsLayer {
                    scaleX = secondMetrics.scale
                    scaleY = secondMetrics.scale
                    translationY = with(density) { secondMetrics.offsetYDp.dp.toPx() }
                }
        )

        // 第 1 层：前景液态玻璃暗房显影卡（斜向柔光扫掠 + 五段斜角玻璃亮边）
        Surface(
            shape = SkeletonCardShape,
            color = frontBottomColor,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.75f)
                .shadow(
                    elevation = 20.dp,
                    shape = SkeletonCardShape,
                    clip = false,
                    ambientColor = Color.Black.copy(alpha = if (isDarkTheme) 0.24f else 0.06f),
                    spotColor = Color.Black.copy(alpha = if (isDarkTheme) 0.30f else 0.10f)
                )
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithCache {
                        val w = size.width.coerceAtLeast(1f)
                        val h = size.height.coerceAtLeast(1f)
                        val cornerPx = SkeletonCardCornerRadius.toPx()
                        val baseBrush = Brush.verticalGradient(
                            colors = listOf(frontTopColor, frontBottomColor),
                            startY = 0f,
                            endY = h
                        )
                        val sealInset = 0.8f
                        val sealCorner = CornerRadius((cornerPx - sealInset).coerceAtLeast(0f))
                        val sealTopLeft = Offset(sealInset, sealInset)
                        val sealSize = Size((w - sealInset * 2f).coerceAtLeast(1f), (h - sealInset * 2f).coerceAtLeast(1f))
                        val sealColor = Color.Black.copy(alpha = if (isDarkTheme) 0.24f else 0.10f)
                        val sealStroke = Stroke(width = 0.55.dp.toPx())

                        val rimInset = 1.6f
                        val rimCorner = CornerRadius((cornerPx - rimInset).coerceAtLeast(0f))
                        val rimTopLeft = Offset(rimInset, rimInset)
                        val rimSize = Size((w - rimInset * 2f).coerceAtLeast(1f), (h - rimInset * 2f).coerceAtLeast(1f))
                        val rimBrush = Brush.linearGradient(
                            colors = frontRimColors,
                            start = Offset.Zero,
                            end = Offset(w, h)
                        )
                        val rimStroke = Stroke(width = 1.15.dp.toPx())

                        val sweepPeakColor = Color.White.copy(alpha = if (isDarkTheme) 0.065f else 0.36f)
                        val sweepEdgeColor = Color.White.copy(alpha = if (isDarkTheme) 0.022f else 0.12f)
                        val bandWidth = w * 0.62f

                        onDrawBehind {
                            drawRect(brush = baseBrush)

                            // 斜向暗房微光扫掠（低对比、慢节奏、无廉价闪光感）
                            val centerX = sweepPhase * w
                            val shimmerBrush = Brush.linearGradient(
                                colors = listOf(
                                    Color.Transparent,
                                    sweepEdgeColor,
                                    sweepPeakColor,
                                    sweepEdgeColor,
                                    Color.Transparent
                                ),
                                start = Offset(centerX - bandWidth, 0f),
                                end = Offset(centerX + bandWidth, h * 0.52f)
                            )
                            drawRect(brush = shimmerBrush)

                            drawRoundRect(
                                color = sealColor,
                                topLeft = sealTopLeft,
                                size = sealSize,
                                cornerRadius = sealCorner,
                                style = sealStroke
                            )
                            drawRoundRect(
                                brush = rimBrush,
                                topLeft = rimTopLeft,
                                size = rimSize,
                                cornerRadius = rimCorner,
                                style = rimStroke
                            )
                        }
                    }
            )
        }
    }
}

@Composable
private fun SkeletonDepthLayerCard(
    baseColor: Color,
    rimAlpha: Float,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = SkeletonCardShape,
        color = baseColor,
        modifier = modifier
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawWithCache {
                    val w = size.width.coerceAtLeast(1f)
                    val h = size.height.coerceAtLeast(1f)
                    val inset = 1.4f
                    val cornerPx = (SkeletonCardCornerRadius.toPx() - inset).coerceAtLeast(0f)
                    val rimBrush = Brush.linearGradient(
                        colors = listOf(
                            Color.White.copy(alpha = rimAlpha),
                            Color.White.copy(alpha = rimAlpha * 0.25f),
                            Color.White.copy(alpha = rimAlpha * 0.45f)
                        ),
                        start = Offset.Zero,
                        end = Offset(w, h)
                    )
                    val rimStroke = Stroke(width = 1.dp.toPx())
                    onDrawBehind {
                        drawRoundRect(
                            brush = rimBrush,
                            topLeft = Offset(inset, inset),
                            size = Size((w - inset * 2f).coerceAtLeast(1f), (h - inset * 2f).coerceAtLeast(1f)),
                            cornerRadius = CornerRadius(cornerPx, cornerPx),
                            style = rimStroke
                        )
                    }
                }
        )
    }
}
