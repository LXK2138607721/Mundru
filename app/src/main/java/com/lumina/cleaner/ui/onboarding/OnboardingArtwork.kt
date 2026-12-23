package com.lumina.cleaner.ui.onboarding

import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.RenderEffect as ComposeRenderEffect
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumina.cleaner.ui.deck.DeckDepthModel
import com.lumina.cleaner.ui.deck.DeckScatterPose
import com.lumina.cleaner.ui.deck.DeckTrashArcModel
import com.lumina.cleaner.ui.deck.DownSlingGestureModel
import com.lumina.cleaner.ui.deck.PaperGeometry
import com.lumina.cleaner.ui.deck.TrashLaunchMode
import com.lumina.cleaner.ui.deck.deckPhotoPaperColors
import com.lumina.cleaner.ui.deck.measurePaper
import com.lumina.cleaner.ui.glass.LocalDeckRenderPolicy
import com.lumina.cleaner.ui.glass.MotionStyle
import kotlin.math.abs
import kotlin.math.roundToInt

@Immutable
internal data class DemoArtCard(
    val serial: Int,
    val title: String,
    val spec: String,
    val badge: String?,
    val palette: List<Color>,
    val accentGlow: Color,
    val style: Int
)

/**
 * 演练场单张卡片在某一帧的完整几何、光学模糊与角标状态（全部由同一 Snapshot 原子推导，杜绝跨帧闪跳）。
 */
internal data class DemoCardFrameState(
    val scale: Float,
    val translationX: Float,
    val translationY: Float,
    val rotationZ: Float,
    val alpha: Float,
    val blurDp: Float,
    val badgeAlpha: Float,
    val trashGlow: Float,
    val rotationX: Float = 0f,
    val rotationY: Float = 0f,
    val scaleX: Float = scale,
    val scaleY: Float = scale
)

internal object OnboardingDeckMotionModel {
    private const val SCATTER_W1 = 1.0f
    private const val SCATTER_W2 = 1.42f
    private const val SCATTER_W3 = 1.78f

    internal fun scatterPoseForSerial(serial: Int): DeckScatterPose {
        val side = if ((serial and 1) == 1) 1f else -1f
        val bucket = ((serial * 37) xor (serial ushr 2)) and 3
        val rot = side * (3.0f + bucket * 0.45f)
        val dx = side * (7.0f + (((serial * 19) and 3) * 1.4f))
        val dy = -2.5f + (((serial * 13) and 3) * 1.4f)
        return DeckScatterPose(offsetXDp = dx, offsetYDp = dy, rotationZ = rot)
    }

    /**
     * 基于 Snapshot 内原子同步的 `delta = cardSerial - virtualCursor` 计算卡片当帧渲染参数：
     * - delta == -1 -> PREV（左侧待回看卡）
     * - delta == 0  -> FRONT（当前主卡）
     * - delta == 1  -> NEXT（第二层景深卡，带自然凌乱偏转）
     * - delta == 2  -> THIRD（第三层景深卡，反向偏转探头）
     * - delta == 3  -> FOURTH（第四层地平线预备卡）
     * - 其余 delta（提交瞬间尚未移出组合树的过期节点）严格输出 alpha = 0f，杜绝 1 帧诈尸闪现。
     */
    fun computeFrameState(
        delta: Int,
        offsetX: Float,
        offsetY: Float,
        depthProgress: Float,
        trashFlyProgress: Float,
        density: Float,
        vThresholdPx: Float,
        pullFromLeftStartX: Float,
        absPullDist: Float,
        trashTargetXPx: Float,
        trashTargetYPx: Float,
        allowPullRight: Boolean = true,
        downPull: Float = 0f,
        downThresholdPx: Float = 54f * density,
        trashLaunchMode: TrashLaunchMode = TrashLaunchMode.UP_FLICK,
        cardSerial: Int? = null,
        simpleMode: Boolean = false
    ): DemoCardFrameState {
        val p = depthProgress.coerceIn(0f, 1f)
        val flyP = trashFlyProgress.coerceIn(0f, 1f)
        val safePullDist = absPullDist.coerceAtLeast(1f)
        // 右手拇指上滑天然略带右偏，必须排除上滑主导态，严防上滑被误判为 pullingRight 引起剧烈跳闪
        val isUpDominant = offsetY < -10f && abs(offsetY) >= abs(offsetX) * 0.72f
        val pullingRight = allowPullRight && !isUpDominant && offsetX > 1f && flyP <= 0.001f
        val rightFrac = if (pullingRight) (offsetX / safePullDist).coerceIn(0f, 1f) else 0f
        val effectiveP = if (pullingRight) 0f else p
        val scatter = if (!simpleMode && cardSerial != null) scatterPoseForSerial(cardSerial) else null

        fun scX(weight: Float): Float = (scatter?.offsetXDp ?: 0f) * weight * density
        fun scY(weight: Float): Float = (scatter?.offsetYDp ?: 0f) * weight * density
        fun scRot(weight: Float): Float = (scatter?.rotationZ ?: 0f) * weight

        return when (delta) {
            3 -> {
                val w = SCATTER_W3 + (SCATTER_W2 - SCATTER_W3) * effectiveP
                DemoCardFrameState(
                    scale = 0.82f + 0.06f * effectiveP,
                    translationX = scX(w),
                    translationY = (-34f + 10f * effectiveP) * density + scY(w),
                    rotationZ = scRot(w),
                    alpha = 0.72f * effectiveP * (1f - rightFrac),
                    blurDp = 6f,
                    badgeAlpha = 0f,
                    trashGlow = 0f
                )
            }

            2 -> {
                val w = if (pullingRight) {
                    SCATTER_W2 + (SCATTER_W3 - SCATTER_W2) * rightFrac
                } else {
                    SCATTER_W2 + (SCATTER_W1 - SCATTER_W2) * effectiveP
                }
                DemoCardFrameState(
                    scale = 0.88f + 0.06f * effectiveP - 0.06f * rightFrac,
                    translationX = scX(w),
                    translationY = (-24f + 11f * effectiveP - 10f * rightFrac) * density + scY(w),
                    rotationZ = scRot(w),
                    alpha = (0.72f + 0.16f * effectiveP) * (1f - rightFrac),
                    blurDp = 6f - 3f * effectiveP,
                    badgeAlpha = 0f,
                    trashGlow = 0f
                )
            }

            1 -> {
                val w = if (pullingRight) {
                    SCATTER_W1 + (SCATTER_W2 - SCATTER_W1) * rightFrac
                } else {
                    SCATTER_W1 * (1f - effectiveP)
                }
                DemoCardFrameState(
                    scale = 0.94f + 0.06f * effectiveP - 0.06f * rightFrac,
                    translationX = scX(w),
                    translationY = (-13f + 13f * effectiveP - 11f * rightFrac) * density + scY(w),
                    rotationZ = scRot(w),
                    alpha = 0.88f + 0.12f * effectiveP - 0.16f * rightFrac,
                    blurDp = (3f * (1f - effectiveP)) + 3f * rightFrac,
                    // 次卡静息时不探头露角标；随左滑/上滑揭露平滑淡入至 1f，交接成主卡时 0 跳变
                    badgeAlpha = if (pullingRight) 0f else ((effectiveP - 0.25f) / 0.75f).coerceIn(0f, 1f),
                    trashGlow = 0f
                )
            }

            0 -> {
                if (flyP > 0.001f) {
                    if (trashLaunchMode == TrashLaunchMode.DOWN_SLINGSHOT) {
                        val arcStart = DeckTrashArcModel.captureTrashFlight(
                            pose = com.lumina.cleaner.ui.deck.ReleasePose(
                                translationX = offsetX,
                                translationY = offsetY,
                                scaleX = DownSlingGestureModel.downDragScale(downPull),
                                rotationX = DownSlingGestureModel.downDragTiltXDegrees(downPull),
                                rotationZ = DownSlingGestureModel.downDragRotationZDegrees(offsetX, downThresholdPx, downPull),
                                pull = downPull,
                                rawDx = offsetX
                            ),
                            targetX = trashTargetXPx,
                            targetY = trashTargetYPx,
                            vx = 0f,
                            vy = 450f * density,
                            mode = TrashLaunchMode.DOWN_SLINGSHOT,
                            density = density
                        )
                        val f = DeckTrashArcModel.frameAt(flyP, arcStart, density)
                        DemoCardFrameState(
                            scale = maxOf(f.scaleX, f.scaleY),
                            translationX = f.x,
                            translationY = f.y,
                            rotationZ = f.rotationZ,
                            alpha = f.alpha,
                            blurDp = 0f,
                            badgeAlpha = 1f,
                            trashGlow = 1f,
                            rotationX = f.rotationX,
                            rotationY = f.rotationY,
                            scaleX = f.scaleX,
                            scaleY = f.scaleY
                        )
                    } else {
                        val s = (1f - 0.76f * flyP).coerceAtLeast(0.20f)
                        val a = (1f - ((flyP - 0.62f) / 0.38f).coerceIn(0f, 1f))
                        DemoCardFrameState(
                            scale = s,
                            translationX = offsetX + (trashTargetXPx - offsetX) * flyP,
                            translationY = offsetY + (trashTargetYPx - offsetY) * flyP - (1f - flyP) * flyP * 40f,
                            rotationZ = 14f * flyP,
                            alpha = a,
                            blurDp = 0f,
                            badgeAlpha = 1f,
                            trashGlow = 1f
                        )
                    }
                } else if (pullingRight) {
                    val w = SCATTER_W1 * rightFrac
                    DemoCardFrameState(
                        scale = 1f - 0.06f * rightFrac,
                        translationX = scX(w),
                        translationY = -13f * rightFrac * density + scY(w),
                        rotationZ = scRot(w),
                        alpha = 1f - 0.12f * rightFrac,
                        blurDp = 3f * rightFrac,
                        // 右滑被推入后排时角标柔和退隐，到 rightFrac = 1 时与新 NEXT (0f) 无缝对齐
                        badgeAlpha = (1f - rightFrac * 1.45f).coerceIn(0f, 1f),
                        trashGlow = 0f
                    )
                } else if (downPull > 0.005f) {
                    val s = DownSlingGestureModel.downDragScale(downPull)
                    val rotX = DownSlingGestureModel.downDragTiltXDegrees(downPull)
                    val rotZ = DownSlingGestureModel.downDragRotationZDegrees(offsetX, downThresholdPx, downPull)
                    DemoCardFrameState(
                        scale = s,
                        translationX = offsetX,
                        translationY = offsetY,
                        rotationZ = rotZ,
                        alpha = 1f,
                        blurDp = 0f,
                        badgeAlpha = 1f,
                        trashGlow = downPull,
                        rotationX = rotX,
                        rotationY = 0f,
                        scaleX = s,
                        scaleY = s
                    )
                } else {
                    val isUpPull = !allowPullRight || isUpDominant
                    val upPull = if (isUpPull && offsetY < 0f) (-offsetY / (vThresholdPx * 1.4f)).coerceIn(0f, 1f) else 0f
                    val s = if (isUpPull && offsetY < 0f) (1f - 0.14f * upPull) else 1f
                    val fadeStart = 185f * density
                    val fadeRange = 95f * density
                    val a = if (offsetX < -fadeStart) {
                        (1f - ((-offsetX - fadeStart) / fadeRange)).coerceIn(0f, 1f)
                    } else 1f
                    DemoCardFrameState(
                        scale = s,
                        translationX = offsetX,
                        translationY = offsetY,
                        rotationZ = (offsetX * 0.036f).coerceIn(-12f, 12f),
                        alpha = a,
                        blurDp = 0f,
                        badgeAlpha = 1f,
                        trashGlow = upPull
                    )
                }
            }

            -1 -> {
                if (!pullingRight) {
                    DemoCardFrameState(
                        scale = 1f,
                        translationX = pullFromLeftStartX,
                        translationY = 0f,
                        rotationZ = 0f,
                        alpha = 0f,
                        blurDp = 0f,
                        badgeAlpha = 0f,
                        trashGlow = 0f
                    )
                } else {
                    DemoCardFrameState(
                        scale = 1f,
                        translationX = pullFromLeftStartX + offsetX,
                        translationY = 0f,
                        rotationZ = -6f * (1f - rightFrac),
                        alpha = 1f,
                        blurDp = 0f,
                        // 拉入全程稳稳显示自身角标，到 rightFrac = 1 时与新 FRONT (1f) 无缝对齐
                        badgeAlpha = 1f,
                        trashGlow = 0f
                    )
                }
            }

            else -> DemoCardFrameState(
                scale = 0.82f,
                translationX = pullFromLeftStartX,
                translationY = 0f,
                rotationZ = 0f,
                alpha = 0f,
                blurDp = 0f,
                badgeAlpha = 0f,
                trashGlow = 0f
            )
        }
    }
}

private val demoArtTemplates = listOf(
    DemoArtCard(0, "落日岩壁", "35mm · f/1.8", "LIVE", listOf(Color(0xFF2B241F), Color(0xFF5D4433), Color(0xFFBA8A64)), Color(0xFFE9BF93), 0),
    DemoArtCard(1, "雾山晨光", "27mm · f/2.0", "HDR", listOf(Color(0xFF1D2021), Color(0xFF404645), Color(0xFFA2A8A3)), Color(0xFFE0E5DF), 1),
    DemoArtCard(2, "银盐暗房", "50mm · f/1.4", null, listOf(Color(0xFF141518), Color(0xFF33353A), Color(0xFF7D8088)), Color(0xFFD0D2D8), 2),
    DemoArtCard(3, "秋日暖窗", "24mm · f/1.9", "LIVE", listOf(Color(0xFF29211B), Color(0xFF6F5642), Color(0xFFD6B790)), Color(0xFFF3E2C6), 0),
    DemoArtCard(4, "苔原松影", "40mm · f/2.2", "HDR", listOf(Color(0xFF181E1B), Color(0xFF394840), Color(0xFF8B9A90)), Color(0xFFCDE0D3), 1),
    DemoArtCard(5, "暮色沙丘", "85mm · f/2.0", null, listOf(Color(0xFF241D1B), Color(0xFF5B453E), Color(0xFFB38E7D)), Color(0xFFE8C8B8), 2)
)

internal fun demoCardAt(virtualIndex: Int): DemoArtCard {
    val size = demoArtTemplates.size
    val mod = ((virtualIndex % size) + size) % size
    return demoArtTemplates[mod].copy(serial = virtualIndex)
}

internal class DemoBlurEffectCache(private val density: Float) {
    private val cache = HashMap<Int, ComposeRenderEffect>(16)

    fun effectForDp(blurDp: Float): ComposeRenderEffect? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || blurDp < 0.5f) return null
        val bucket = (blurDp * 2f).roundToInt().coerceIn(1, 16)
        return cache.getOrPut(bucket) {
            val px = (bucket * 0.5f) * density
            RenderEffect.createBlurEffect(px, px, Shader.TileMode.CLAMP).asComposeRenderEffect()
        }
    }
}

@Composable
internal fun DemoArtCardView(
    card: DemoArtCard,
    blurCache: DemoBlurEffectCache?,
    frameStateProvider: () -> DemoCardFrameState,
    modifier: Modifier = Modifier
) {
    val renderPolicy = LocalDeckRenderPolicy.current
    val isSimpleMode = renderPolicy.style == MotionStyle.SIMPLE
    val allowBlur = renderPolicy.allowDepthBlur && blurCache != null
    val density = LocalDensity.current
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val paperColors = remember(isDark) { deckPhotoPaperColors(isDark) }
    val geomRef = remember { arrayOfNulls<PaperGeometry>(1) }
    val normalRimStroke = remember(density, isSimpleMode) {
        Stroke(width = with(density) { (if (isSimpleMode) 1.dp else 0.75.dp).toPx() })
    }
    val matStroke = remember(density) {
        Stroke(width = maxOf(with(density) { 0.6.dp.toPx() }, 1f))
    }
    val glowRimStroke = remember(density) { Stroke(width = with(density) { 2.dp.toPx() }) }

    Box(
        modifier = modifier
            .aspectRatio(0.76f)
            .graphicsLayer {
                shadowElevation = if (isSimpleMode) 0f else 12.dp.toPx()
                shape = RectangleShape
                clip = true
                ambientShadowColor = Color.Black.copy(alpha = if (isDark) 0.28f else 0.09f)
                spotShadowColor = Color.Black.copy(alpha = if (isDark) 0.42f else 0.16f)
            }
            .background(paperColors.surface)
    ) {
        Layout(
            modifier = Modifier.fillMaxSize(),
            content = {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RectangleShape)
                ) {
                    // 底层风景画布：严格在内照片直角窗内执行景深模糊，杜绝溢出至白边
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                renderEffect = if (allowBlur) blurCache?.effectForDp(frameStateProvider().blurDp) else null
                                clip = true
                                shape = RectangleShape
                            }
                            .drawWithCache {
                                val bgBrush = Brush.verticalGradient(card.palette)
                                val sunCenter = when (card.style) {
                                    0 -> Offset(size.width * 0.68f, size.height * 0.30f)
                                    1 -> Offset(size.width * 0.34f, size.height * 0.26f)
                                    else -> Offset(size.width * 0.50f, size.height * 0.36f)
                                }
                                val glowRadius = size.width * 0.56f
                                val glowBrush = Brush.radialGradient(
                                    colors = listOf(
                                        card.accentGlow.copy(alpha = 0.74f),
                                        card.accentGlow.copy(alpha = 0.16f),
                                        Color.Transparent
                                    ),
                                    center = sunCenter,
                                    radius = glowRadius
                                )
                                val ridge = Path().apply {
                                    when (card.style) {
                                        0 -> {
                                            moveTo(0f, size.height * 0.72f)
                                            quadraticTo(size.width * 0.38f, size.height * 0.52f, size.width * 0.76f, size.height * 0.66f)
                                            lineTo(size.width, size.height * 0.60f)
                                            lineTo(size.width, size.height)
                                            lineTo(0f, size.height)
                                            close()
                                        }
                                        1 -> {
                                            moveTo(0f, size.height * 0.65f)
                                            quadraticTo(size.width * 0.50f, size.height * 0.50f, size.width, size.height * 0.74f)
                                            lineTo(size.width, size.height)
                                            lineTo(0f, size.height)
                                            close()
                                        }
                                        else -> {
                                            moveTo(size.width * 0.18f, size.height)
                                            lineTo(size.width * 0.44f, size.height * 0.50f)
                                            lineTo(size.width, size.height * 0.76f)
                                            lineTo(size.width, size.height)
                                            close()
                                        }
                                    }
                                }
                                val vignetteBrush = Brush.verticalGradient(
                                    colorStops = arrayOf(
                                        0.0f to Color.Transparent,
                                        0.58f to Color.Transparent,
                                        1.0f to Color.Black.copy(alpha = 0.58f)
                                    )
                                )
                                val ridgeColor = Color.Black.copy(alpha = 0.32f)

                                onDrawBehind {
                                    drawRect(brush = bgBrush)
                                    drawCircle(brush = glowBrush, radius = glowRadius, center = sunCenter)
                                    drawPath(path = ridge, color = ridgeColor)
                                    drawRect(brush = vignetteBrush)
                                }
                            }
                    )

                    // HDR / LIVE 角标脱离模糊层并随主卡显露进度平滑控制 alpha
                    if (card.badge != null) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(8.dp)
                                .graphicsLayer {
                                    alpha = frameStateProvider().badgeAlpha
                                }
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isSimpleMode) Color(0xFF0E1016) else Color(0x660E1016))
                                .border(0.5.dp, Color.White.copy(alpha = 0.20f), RoundedCornerShape(8.dp))
                                .padding(horizontal = 7.dp, vertical = 3.dp)
                        ) {
                            Text(
                                text = card.badge,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.5.sp,
                                color = Color.White.copy(alpha = 0.92f)
                            )
                        }
                    }

                    // 底部标题与参数随主卡清晰呈现，后台卡片轻柔隐去避免叠字穿帮
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(horizontal = 10.dp, vertical = 9.dp)
                            .graphicsLayer {
                                alpha = frameStateProvider().badgeAlpha
                            }
                    ) {
                        Text(
                            text = card.title,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White.copy(alpha = 0.94f)
                        )
                        Text(
                            text = card.spec,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                            fontSize = 10.sp,
                            color = Color.White.copy(alpha = 0.62f)
                        )
                    }
                }
            }
        ) { measurables, constraints ->
            val maxW = constraints.maxWidth.coerceAtLeast(1)
            val maxH = constraints.maxHeight.coerceAtLeast(1)
            val geom = measurePaper(maxW, maxH, 0.76f, density.density)
            geomRef[0] = geom
            val side = geom.insetSidePx
            val top = geom.insetTopPx
            val bottom = geom.insetBottomPx
            val innerW = (maxW - side * 2).coerceAtLeast(1)
            val innerH = (maxH - top - bottom).coerceAtLeast(1)
            val child = measurables.first().measure(Constraints.fixed(innerW, innerH))
            layout(maxW, maxH) {
                child.place(side, top)
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawWithCache {
                    val w = size.width.coerceAtLeast(1f)
                    val h = size.height.coerceAtLeast(1f)
                    val geom = geomRef[0]
                    val side = (geom?.insetSidePx ?: 0).toFloat()
                    val top = (geom?.insetTopPx ?: 0).toFloat()
                    val bottom = (geom?.insetBottomPx ?: 0).toFloat()
                    val innerW = (w - side * 2f).coerceAtLeast(1f)
                    val innerH = (h - top - bottom).coerceAtLeast(1f)
                    val borderW = normalRimStroke.width
                    val borderInset = borderW * 0.5f
                    val glowW = glowRimStroke.width
                    val glowInset = glowW * 0.5f
                    val ringPath = Path().apply {
                        fillType = PathFillType.EvenOdd
                        addRect(Rect(0f, 0f, w, h))
                        addRect(Rect(side, top, side + innerW, top + innerH))
                    }
                    onDrawBehind {
                        val fs = frameStateProvider()
                        val glow = fs.trashGlow.coerceIn(0f, 1f)
                        drawRect(
                            color = paperColors.innerMatBorder,
                            topLeft = Offset(side, top),
                            size = Size(innerW, innerH),
                            style = matStroke
                        )
                        if (glow > 0.02f) {
                            if (!isSimpleMode) {
                                clipPath(ringPath) {
                                    drawRect(paperColors.trashHighlight.copy(alpha = glow * 0.24f))
                                }
                            }
                            drawRect(
                                color = paperColors.trashHighlight.copy(alpha = glow * 0.92f),
                                topLeft = Offset(glowInset, glowInset),
                                size = Size((w - glowInset * 2f).coerceAtLeast(1f), (h - glowInset * 2f).coerceAtLeast(1f)),
                                style = glowRimStroke
                            )
                        } else {
                            drawRect(
                                color = paperColors.outerBorder,
                                topLeft = Offset(borderInset, borderInset),
                                size = Size((w - borderInset * 2f).coerceAtLeast(1f), (h - borderInset * 2f).coerceAtLeast(1f)),
                                style = normalRimStroke
                            )
                        }
                    }
                }
        )
    }
}
