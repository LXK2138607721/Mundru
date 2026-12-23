package com.lumina.cleaner.ui.deck

import android.content.Context
import android.graphics.drawable.Animatable
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.sp
import coil.Coil
import coil.compose.AsyncImage
import coil.memory.MemoryCache
import coil.request.ImageRequest
import com.lumina.cleaner.core.util.profileImageSource
import coil.size.Precision
import coil.size.Scale
import com.lumina.cleaner.MundruApp
import com.lumina.cleaner.core.model.PhotoDisplayAspectCache
import com.lumina.cleaner.BuildConfig
import com.lumina.cleaner.core.model.PhotoItem
import com.lumina.cleaner.core.util.HapticFeedback
import com.lumina.cleaner.core.util.MundruPerfTrace
import com.lumina.cleaner.core.util.formatFileSize
import com.lumina.cleaner.ui.glass.LiquidGlassSurface
import com.lumina.cleaner.ui.glass.LocalDeckRenderPolicy
import com.lumina.cleaner.ui.glass.MotionStyle
import com.lumina.cleaner.ui.glass.liquidBackdropSource
import com.lumina.cleaner.ui.glass.rememberLiquidBackdropState
import com.lumina.cleaner.ui.motion.MotionPhotoPlayer
import com.lumina.cleaner.ui.motion.MotionScaleType
import com.lumina.cleaner.ui.viewer.PhotoTransform
import kotlin.math.abs
import kotlin.math.roundToInt

private val PhotoCornerRadius = 24.dp
private val PhotoShape = RoundedCornerShape(PhotoCornerRadius)
private val TrashVermilion = Color(0xFFEA4335)
private const val MIN_DECK_PORTRAIT_RATIO = 9f / 16f
private const val MAX_DECK_LANDSCAPE_RATIO = 3.2f

/**
 * 卡片显示画幅计算：
 * - 保留 9:16 至 3.2:1 区间内所有竖图、方图、横图与横向长图（含 16:9、2.1:1、20:9、21:9）的真实显示比例，
 *   做到主界面不裁切、不拉伸、不旋转，并与全屏大图查看器 1:1 比例无缝衔接；
 * - 仅对极端超长竖图（< 9:16）与极端全景长条（> 3.2:1）施加安全上下限，保障纵图卡堆高度与触控热区舒适稳定。
 */
internal fun deckCardAspectRatio(aspectRatio: Float): Float {
    if (!aspectRatio.isFinite() || aspectRatio <= 0f) return 3f / 4f
    return aspectRatio.coerceIn(MIN_DECK_PORTRAIT_RATIO, MAX_DECK_LANDSCAPE_RATIO)
}

internal fun deckCardTargetWidthPx(screenWidthDp: Int, density: Float): Int =
    ((screenWidthDp - 48).coerceAtLeast(240) * density).roundToInt().coerceIn(360, 1280)

internal val retainedDeckBlurDp = DeckDepthModel.interpolateThirdLayer(0f).blurDp

internal fun PhotoItem.canReuseDeckBitmap(): Boolean =
    width > 0 && height > 0 && !isHdr && !isLivePhoto &&
        (displayName.endsWith(".jpg", true) || displayName.endsWith(".jpeg", true) ||
            displayName.endsWith(".png", true))

internal fun PhotoItem.needsDeckAspectCorrection(actualRatio: Float): Boolean =
    width <= 0 || height <= 0 || abs(actualRatio - aspectRatio) / aspectRatio.coerceAtLeast(0.01f) > 0.04f

internal data class DeckCardImageSpec(
    val width: Int,
    val height: Int,
    val cacheKey: String,
    val useFastThumb: Boolean
)

internal fun deckCardImageSpec(photo: PhotoItem, targetWidthPx: Int): DeckCardImageSpec {
    val width = targetWidthPx.coerceIn(360, 1280)
    // The measured display ratio can change after decoding. Keep request dimensions stable
    // throughout prewarming, rendering and undo by sizing from the same media metadata.
    val height = (width / deckCardAspectRatio(photo.aspectRatio)).roundToInt().coerceIn(240, 2100)
    val useFastThumb = photo.uri.scheme == "content" && !photo.isHdr &&
        photo.size >= 2_500_000L && photo.displayName.endsWith(".png", ignoreCase = true)
    val prefix = if (useFastThumb) "deck_png" else "deck_card"
    val key = "${prefix}_${photo.uri}_${photo.dateModified}_${photo.size}_${width}x${height}"
    return DeckCardImageSpec(width, height, key, useFastThumb)
}

internal fun deckCardMemoryCacheKey(photo: PhotoItem, targetWidthPx: Int): String =
    deckCardImageSpec(photo, targetWidthPx).cacheKey

internal fun hasFastThumbOnDisk(context: Context, photo: PhotoItem, targetWidthPx: Int): Boolean {
    val spec = deckCardImageSpec(photo, targetWidthPx)
    return spec.useFastThumb &&
        (context.applicationContext as? MundruApp)?.deckFastThumbCache?.contains(spec.cacheKey) == true
}

/**
 * 统一的主舞台卡片解码请求：
 * 预解码阶段与 DeckCard 渲染阶段共享完全一致的目标像素与 memoryCacheKey，
 * 避免对「大图专清」中的 50MP 巨图按原尺寸并发解码，确保切换模式首帧 100% 命中显存零发白。
 */
internal fun buildDeckCardImageRequest(
    context: Context,
    photo: PhotoItem,
    targetWidthPx: Int,
    origin: String = "deck-display"
): ImageRequest {
    val spec = deckCardImageSpec(photo, targetWidthPx)
    return ImageRequest.Builder(context)
        .data(photo.uri)
        .profileImageSource(origin)
        .size(spec.width, spec.height)
        .scale(Scale.FILL)
        .precision(Precision.INEXACT)
        .memoryCacheKey(spec.cacheKey)
        .placeholderMemoryCacheKey(spec.cacheKey)
        .apply {
            if (!photo.isLivePhoto && !photo.isHdr && !photo.displayName.endsWith(".gif", ignoreCase = true)) {
                allowHardware(true)
            }
            if (spec.useFastThumb) setParameter(FAST_THUMB_PARAM_KEY, spec.cacheKey, memoryCacheKey = null)
        }
        .crossfade(false)
        .build()
}

// Cache the moving face *and its shadow* in local coordinates. The two opposite insets
// leave the measured size and hit box unchanged and give the shadow room in the texture.
private val MovingCardLayer = Modifier.layout { measurable, constraints ->
    val gutter = 48.dp.roundToPx()
    val layer = measurable.measure(constraints.offset(gutter * 2, gutter * 2))
    layout(layer.width - gutter * 2, layer.height - gutter * 2) { layer.place(-gutter, -gutter) }
}.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .then(
        if (BuildConfig.TRACE_DECK_RENDERING) {
            Modifier.drawWithContent {
                MundruPerfTrace.deckRenderSection("card-cache-record", size.width, size.height) { drawContent() }
            }
        } else Modifier
    )
    .padding(48.dp)

/** 先在照片本地坐标中生成透明边缘，再对整个轮廓旋转、缩放和平移。 */
private val SmoothPhotoOutlineMask = Modifier
    .drawWithCache {
        // 一个透明纹素加一小段覆盖过渡。使用物理像素，不随屏幕密度加宽。
        val inset = minOf(1.25f, size.minDimension / 2f)
        val innerRadiusPx = (PhotoCornerRadius.toPx() - inset).coerceAtLeast(0f)
        if (Build.VERSION.SDK_INT >= 29) {
            val outerRectF = android.graphics.RectF(-1f, -1f, size.width + 1f, size.height + 1f)
            val innerRectF = android.graphics.RectF(inset, inset, size.width - inset, size.height - inset)
            val clearPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                blendMode = android.graphics.BlendMode.CLEAR
            }
            onDrawWithContent {
                drawContent()
                MundruPerfTrace.deckRenderSection("card-outline-mask", size.width, size.height) {
                    drawContext.canvas.nativeCanvas.drawDoubleRoundRect(
                        outerRectF, 0f, 0f, innerRectF, innerRadiusPx, innerRadiusPx, clearPaint
                    )
                }
            }
        } else {
            val outside = Path().apply {
                fillType = PathFillType.EvenOdd
                addRect(Rect(-1f, -1f, size.width + 1f, size.height + 1f))
                addRoundRect(
                    RoundRect(
                        Rect(inset, inset, size.width - inset, size.height - inset),
                        CornerRadius(innerRadiusPx)
                    )
                )
            }
            onDrawWithContent {
                drawContent()
                MundruPerfTrace.deckRenderSection("card-outline-mask", size.width, size.height) {
                    drawPath(outside, Color.Black, blendMode = BlendMode.Clear)
                }
            }
        }
    }

/**
 * Mundru 核心相册卡片组件 (DeckCard)
 * 品牌释义：Mundru 源自格陵兰语（Greenlandic），意为「擦掉 / 擦除」。
 * 单体设计：高保真原图呈现、LIVE / HDR / GIF / 体积 真·液态玻璃折射徽标、平滑连续圆角与实时微光张力。
 */
@Composable
fun DeckCard(
    photo: PhotoItem,
    onClick: () -> Unit = {},
    enableGestures: Boolean = true,
    enableBadgeGestures: Boolean = enableGestures,
    modifier: Modifier = Modifier,
    onDoubleClick: ((Offset) -> Unit)? = null,
    depthBlurRadiusDp: () -> Float = { 0f },
    depthScrimAlpha: () -> Float = { 0f },
    trashGlowAlpha: () -> Float = { 0f },
    smoothOutline: Boolean = false,
    cacheMovingCard: Boolean = false,
    cacheFixedBlur: Boolean = false,
    cacheVortexBlur: Boolean = false,
    depthLayer: Modifier? = null,
    deferImage: Boolean = false,
    showFileSize: Boolean = false,
    isFront: Boolean = enableGestures,
    isLivePressingExternal: Boolean = false,
    isVortexActive: Boolean = false,
    hideRimStroke: () -> Boolean = { isVortexActive },
    showLoadingSurface: Boolean = false,
    onImageLoaded: ((succeeded: Boolean) -> Unit)? = null,
    onInteractiveDraw: (() -> Unit)? = null
) {
    val interactiveDraw by rememberUpdatedState(onInteractiveDraw)
    val renderPolicy = LocalDeckRenderPolicy.current
    val isSimpleMode = renderPolicy.style == MotionStyle.SIMPLE
    val allowDepthBlur = renderPolicy.allowDepthBlur
    val latestTrashGlow by rememberUpdatedState(trashGlowAlpha)
    val resolvedTrashGlow = remember {
        derivedStateOf(structuralEqualityPolicy()) { latestTrashGlow().coerceIn(0f, 1f) }
    }
    val context = LocalContext.current
    val density = LocalDensity.current
    val configuration = LocalConfiguration.current
    val cardTargetWidthPx = remember(configuration.screenWidthDp, density.density) {
        deckCardTargetWidthPx(configuration.screenWidthDp, density.density)
    }
    val cardCacheKey = deckCardMemoryCacheKey(photo, cardTargetWidthPx)
    val cardImageRequest = remember(context, cardCacheKey) {
        buildDeckCardImageRequest(context, photo, cardTargetWidthPx)
    }
    val scrimColor = MaterialTheme.colorScheme.surfaceVariant
    val isDarkTheme = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val glassRimColors = remember(isDarkTheme) {
        if (isDarkTheme) {
            listOf(
                Color.White.copy(alpha = 0.46f),
                Color.White.copy(alpha = 0.20f),
                Color.White.copy(alpha = 0.07f),
                Color.White.copy(alpha = 0.13f),
                Color.White.copy(alpha = 0.28f)
            )
        } else {
            listOf(
                Color.White.copy(alpha = 0.78f),
                Color.White.copy(alpha = 0.36f),
                Color.White.copy(alpha = 0.12f),
                Color.White.copy(alpha = 0.22f),
                Color.White.copy(alpha = 0.50f)
            )
        }
    }
    val blurCache = if (allowDepthBlur && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) remember {
        DeckBlurCache { px ->
            android.graphics.RenderEffect.createBlurEffect(
                px, px, android.graphics.Shader.TileMode.CLAMP
            ).asComposeRenderEffect()
        }
    } else null
    val currentOnClick by rememberUpdatedState(onClick)
    val currentOnDoubleClick by rememberUpdatedState(onDoubleClick)

    // An animated drawable redraws every frame; keep it and live/HDR content on their original path.
    // showFileSize 采用自绘烟熏微光斜角玻璃胶囊，不挂载嵌套 cardBackdrop，确保「大图专清」100% 保留 MovingCardLayer 120fps 缓存！
    var animatedFace by remember(photo.uri) { mutableStateOf(false) }
    var animatableDrawable by remember(photo.uri) { mutableStateOf<Animatable?>(null) }
    val shouldPlayAnim = isFront && !isVortexActive
    val latestShouldPlayAnim by rememberUpdatedState(shouldPlayAnim)
    DisposableEffect(animatableDrawable, shouldPlayAnim) {
        val anim = animatableDrawable
        if (anim != null) {
            if (shouldPlayAnim) {
                if (!anim.isRunning) anim.start()
            } else {
                if (anim.isRunning) anim.stop()
            }
        }
        onDispose {
            anim?.stop()
        }
    }
    val isGif = photo.displayName.endsWith(".gif", ignoreCase = true)
    val hasGlassBadges = isFront && (photo.isHdr || photo.isLivePhoto || isGif)
    val enableBadgeBackdrop = hasGlassBadges && !isVortexActive
    val reuseMovingLayer = cacheMovingCard && !photo.isLivePhoto && !photo.isHdr && !isGif && !animatedFace && !hasGlassBadges
    // HDR 照片切入 FRONT 时跳过 Offscreen 轮廓层，避免 Gainmap 降格导致的亮暗闪变
    val applySmoothOutline = smoothOutline && !photo.isHdr

    val readyBitmap = remember(context, photo, cardCacheKey, deferImage) {
        if (deferImage || !photo.canReuseDeckBitmap()) null else {
            Coil.imageLoader(context).memoryCache?.get(MemoryCache.Key(cardCacheKey))
                ?.bitmap?.takeUnless {
                    photo.needsDeckAspectCorrection(it.width.toFloat() / it.height)
                }
        }
    }
    val ready = remember(readyBitmap) { readyBitmap?.asImageBitmap() }

    // 点击播放单次标志
    var badgeImageReady by remember(photo.id, cardImageRequest) { mutableStateOf(false) }
    var isLivePlaying by remember(photo.id, isFront) { mutableStateOf(false) }
    // 按住卡片主体/徽标临时预览标志
    var isLivePressingLocal by remember(photo.id, isFront) { mutableStateOf(false) }
    val isPlayingLive = isLivePlaying || isLivePressingLocal || isLivePressingExternal

    // 真实显示比例：优先使用已纠偏或 MediaStore 旋转规整后的比例；解码后若发现异常元数据差异 >4% 则自动原地自愈
    var decodedAspectRatio by remember(photo.id, photo.uri) {
        mutableStateOf(PhotoDisplayAspectCache.get(photo.id))
    }
    val effectiveAspectRatio = decodedAspectRatio ?: photo.aspectRatio
    val cardAspectRatio = remember(effectiveAspectRatio) {
        deckCardAspectRatio(effectiveAspectRatio)
    }

    val canLiveLongPress = photo.isLivePhoto && photo.motionVideoLength > 0

    val gestureModifier = if (enableGestures) {
        Modifier.pointerInput(photo.id, canLiveLongPress) {
            detectSnappyTapAndLivePress(
                doubleTapWindowMs = 135L,
                enableLongPress = canLiveLongPress,
                onLongPressStart = {
                    if (!isLivePlaying) {
                        HapticFeedback.tick(context)
                        isLivePressingLocal = true
                    }
                },
                onLongPressEnd = {
                    isLivePressingLocal = false
                },
                onTap = { currentOnClick() },
                onDoubleTap = onDoubleClick?.let {
                    { position ->
                        val focus = PhotoTransform.imageFocusFromCrop(
                            position.x, position.y, effectiveAspectRatio, size.width, size.height
                        )
                        currentOnDoubleClick?.invoke(Offset(focus.x, focus.y))
                    }
                }
            )
        }
    } else {
        Modifier
    }

    // 仅在卡片处于静止/交互态且需要渲染液态玻璃徽标时启用局部采样源；漩涡期间跳过嵌套离屏重录，消除双重 AGSL 尖峰
    val cardBackdrop = if (renderPolicy.allowGlass && hasGlassBadges) rememberLiquidBackdropState() else null
    val activeBadgeBackdrop = if (enableBadgeBackdrop) cardBackdrop else null

    val cardFrameModifier = modifier
        .fillMaxWidth()
        .aspectRatio(cardAspectRatio)
        .then(if (reuseMovingLayer && !isSimpleMode) MovingCardLayer else Modifier)
        .then(
            if (isSimpleMode) {
                Modifier
            } else if (MundruPerfTrace.skipVortexCardShadow) {
                Modifier.graphicsLayer {
                    shadowElevation = if (hideRimStroke()) 0f else 20.dp.toPx()
                    shape = PhotoShape
                    clip = false
                    ambientShadowColor = Color.Black.copy(alpha = 0.06f)
                    spotShadowColor = Color.Black.copy(alpha = 0.10f)
                }
            } else {
                Modifier.shadow(
                    elevation = 20.dp,
                    shape = PhotoShape,
                    clip = false,
                    ambientColor = Color.Black.copy(alpha = 0.06f),
                    spotColor = Color.Black.copy(alpha = 0.10f)
                )
            }
        )
        .then(
            if (isSimpleMode || !applySmoothOutline) Modifier
            else if (reuseMovingLayer) SmoothPhotoOutlineMask
            else Modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .then(SmoothPhotoOutlineMask)
        )
        .then(gestureModifier)

    val cardInnerContent: @Composable () -> Unit = {
        // Third and fourth cards share a fixed local blur. Keep their geometry,
        // opacity, rounded clip and elevation outside the retained pixels.
        val depth = depthLayer ?: Modifier
            .then(
                if ((cacheFixedBlur || cacheVortexBlur) && blurCache != null) {
                    Modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                } else Modifier
            )
            .graphicsLayer {
                // The fourth slot is invisible before its reveal. Keep its filter
                // attached through the reveal and promotion to the third slot.
                val blurDp = if (cacheFixedBlur) retainedDeckBlurDp else depthBlurRadiusDp()
                val px = with(density) { blurDp.dp.toPx() }
                val blurEffect = if (blurDp > 0.5f && px > 1f) {
                    MundruPerfTrace.deckRenderSection("card-depth-effect", size.width, size.height) {
                        blurCache?.at(px).also { renderEffect = it }
                    }
                } else {
                    renderEffect = null
                    null
                }
                // 漩涡期间 2/3 号卡内容与模糊半径恒定，临时缓存模糊后的硬件图层避免每帧重跑双通道高斯模糊；落定即还原 Auto 零静息占用
                compositingStrategy = if (blurEffect != null && hideRimStroke()) {
                    CompositingStrategy.Offscreen
                } else {
                    CompositingStrategy.Auto
                }
            }
        val contentBoxModifier = Modifier.fillMaxSize()
            .then(depth)
            .drawWithCache {
                val w = size.width.coerceAtLeast(1f)
                val h = size.height.coerceAtLeast(1f)
                val cornerPx = PhotoCornerRadius.toPx()
                val sealInset = 0.8f
                val sealCorner = CornerRadius((cornerPx - sealInset).coerceAtLeast(0f))
                val sealTopLeft = Offset(sealInset, sealInset)
                val sealSize = Size((w - sealInset * 2f).coerceAtLeast(1f), (h - sealInset * 2f).coerceAtLeast(1f))
                val sealColor = Color.Black.copy(alpha = if (isDarkTheme) 0.22f else 0.13f)
                val sealStroke = Stroke(width = 0.55.dp.toPx())

                val rimInset = 1.6f
                val rimCorner = CornerRadius((cornerPx - rimInset).coerceAtLeast(0f))
                val rimTopLeft = Offset(rimInset, rimInset)
                val rimSize = Size((w - rimInset * 2f).coerceAtLeast(1f), (h - rimInset * 2f).coerceAtLeast(1f))
                val rimBrush = Brush.linearGradient(
                    colors = glassRimColors,
                    start = Offset.Zero,
                    end = Offset(w, h)
                )
                val rimStroke = Stroke(width = 1.15.dp.toPx())
                val trashStroke = Stroke(width = 2.6.dp.toPx())
                val trashWashBrush = Brush.verticalGradient(
                    colors = listOf(
                        TrashVermilion.copy(alpha = 0.24f),
                        Color.Transparent
                    ),
                    startY = 0f,
                    endY = h * 0.36f
                )
                val trashRimBrush = Brush.verticalGradient(
                    colors = listOf(
                        TrashVermilion.copy(alpha = 0.92f),
                        TrashVermilion.copy(alpha = 0.42f)
                    )
                )
                val outerCorner = CornerRadius(cornerPx, cornerPx)

                onDrawWithContent {
                    drawContent()
                    interactiveDraw?.let { if (badgeImageReady) it() }
                    // 上滑回收蓄力期：Draw-Phase 零重组零分配绘制精致朱红光学高光边与顶部柔和晕染；
                    // 常态下以单层半透微光斜角玻璃相框包边（深浅照片皆立体通透，绝无双圈感）
                    val glow = resolvedTrashGlow.value
                    val glassAlpha = (1f - glow * 1.15f).coerceIn(0f, 1f)
                    if (isSimpleMode) {
                        if (glow > 0.01f) {
                            drawRoundRect(
                                color = TrashVermilion,
                                cornerRadius = outerCorner,
                                alpha = glow,
                                style = trashStroke
                            )
                        } else {
                            drawRoundRect(
                                color = sealColor,
                                topLeft = sealTopLeft,
                                size = sealSize,
                                cornerRadius = sealCorner,
                                style = Stroke(width = 1.dp.toPx())
                            )
                        }
                    } else {
                        if (!hideRimStroke() && glassAlpha > 0.01f) {
                            drawRoundRect(
                                color = sealColor.copy(alpha = sealColor.alpha * glassAlpha),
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
                                alpha = glassAlpha,
                                style = rimStroke
                            )
                        }
                        if (glow > 0.01f) {
                            drawRect(
                                brush = trashWashBrush,
                                alpha = glow
                            )
                            drawRoundRect(
                                brush = trashRimBrush,
                                cornerRadius = outerCorner,
                                alpha = glow,
                                style = trashStroke
                            )
                        }
                    }
                }
            }

        Box(modifier = contentBoxModifier) {
            // 底层静态图片 + 实况层（作为角标液态玻璃的兄弟采样底层；漩涡期间暂停离屏复录）
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        if (showLoadingSurface) {
                            Modifier.background(
                                Brush.verticalGradient(listOf(MaterialTheme.colorScheme.surface, scrimColor))
                            )
                        } else Modifier
                    )
                    .then(
                        if (cardBackdrop != null) {
                            Modifier.liquidBackdropSource(
                                cardBackdrop,
                                enabled = enableBadgeBackdrop,
                                invalidationKey = badgeImageReady
                            )
                        } else Modifier
                    )
            ) {
                // A prewarmed static photo already has its final pixels. Keep Coil's
                // drawable path for animations, badge sources and aspect repairs.
                if (ready != null) {
                    Image(
                        bitmap = ready,
                        contentDescription = photo.displayName,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                    LaunchedEffect(ready) {
                        if (!badgeImageReady) badgeImageReady = true
                        onImageLoaded?.invoke(true)
                    }
                } else if (!deferImage) {
                    AsyncImage(
                        model = cardImageRequest,
                        onSuccess = { state ->
                            badgeImageReady = true
                            val drawable = state.result.drawable
                            val anim = drawable as? Animatable
                            animatedFace = anim != null
                            animatableDrawable = anim
                            if (anim != null) {
                                if (latestShouldPlayAnim) {
                                    if (!anim.isRunning) anim.start()
                                } else {
                                    if (anim.isRunning) anim.stop()
                                }
                            }
                            val dw = drawable.intrinsicWidth
                            val dh = drawable.intrinsicHeight
                            if (dw > 0 && dh > 0) {
                                val actualRatio = dw.toFloat() / dh.toFloat()
                                if (photo.needsDeckAspectCorrection(actualRatio)) {
                                    PhotoDisplayAspectCache.put(photo.id, actualRatio)
                                    if (decodedAspectRatio == null || abs(decodedAspectRatio!! - actualRatio) > 0.01f) {
                                        decodedAspectRatio = actualRatio
                                    }
                                }
                            }
                            onImageLoaded?.invoke(true)
                        },
                        onError = { onImageLoaded?.invoke(false) },
                        contentDescription = photo.displayName,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }

                // 实况照片播放器层（播放激活时平滑浮现渲染，保持等比裁切，绝不拉伸变形）
                if (photo.isLivePhoto && photo.motionVideoLength > 0) {
                    // A retained card keeps its image, but never retains an active player offstage.
                    key(isFront) {
                        MotionPhotoPlayer(
                            imageUri = photo.uri,
                            videoOffset = photo.motionVideoOffset,
                            videoLength = photo.motionVideoLength,
                            isPlaying = isPlayingLive,
                            scaleType = MotionScaleType.CROP,
                            photoWidth = photo.width,
                            photoHeight = photo.height,
                            onPlaybackComplete = {
                                isLivePlaying = false
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }

            // HDR、实况照片（Live Photo）与 GIF 动图真·液态玻璃折射徽标组（静态一次烘焙 + 漩涡零嵌套开销）
            if (isFront && (photo.isHdr || photo.isLivePhoto || isGif)) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (isGif) {
                        LiquidGlassSurface(
                            backdrop = activeBadgeBackdrop,
                            isDark = true,
                            cornerRadius = 11.dp,
                            blurRadius = 12.dp,
                            refractionStrengthDp = 8.dp,
                            tintColor = if (activeBadgeBackdrop != null) Color(0x520E1016) else Color(0x88101218),
                            elevation = 4.dp,
                            pressBounce = false,
                            staticBackdropCache = true,
                            backdropCacheKey = photo.id to badgeImageReady,
                            modifier = Modifier.pointerInput(photo.id, enableBadgeGestures) {
                                if (!enableBadgeGestures) return@pointerInput
                                detectTapGestures(onTap = { HapticFeedback.tick(context) })
                            }
                        ) {
                            Text(
                                text = "GIF",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                            )
                        }
                    }

                    if (photo.isHdr) {
                        LiquidGlassSurface(
                            backdrop = activeBadgeBackdrop,
                            isDark = true,
                            cornerRadius = 11.dp,
                            blurRadius = 12.dp,
                            refractionStrengthDp = 8.dp,
                            tintColor = if (activeBadgeBackdrop != null) Color(0x520E1016) else Color(0x88101218),
                            elevation = 4.dp,
                            pressBounce = false,
                            staticBackdropCache = true,
                            backdropCacheKey = photo.id to badgeImageReady,
                            modifier = Modifier.pointerInput(photo.id, enableBadgeGestures) {
                                if (!enableBadgeGestures) return@pointerInput
                                detectTapGestures(onTap = { HapticFeedback.tick(context) })
                            }
                        ) {
                            Text(
                                text = "HDR",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                            )
                        }
                    }

                    if (photo.isLivePhoto) {
                        LiquidGlassSurface(
                            backdrop = activeBadgeBackdrop,
                            isDark = true,
                            cornerRadius = 11.dp,
                            blurRadius = 12.dp,
                            refractionStrengthDp = 8.dp,
                            tintColor = if (isPlayingLive) Color(0x991E824C) else if (activeBadgeBackdrop != null) Color(0x520E1016) else Color(0x88101218),
                            elevation = 4.dp,
                            pressBounce = false,
                            staticBackdropCache = !isPlayingLive,
                            backdropCacheKey = photo.id to badgeImageReady,
                            modifier = Modifier.pointerInput(photo.id, enableBadgeGestures, photo.motionVideoLength) {
                                if (!enableBadgeGestures || photo.motionVideoLength <= 0) return@pointerInput
                                detectTapGestures(
                                    onTap = {
                                        HapticFeedback.click(context)
                                        isLivePlaying = !isLivePlaying
                                    },
                                    onLongPress = {
                                        if (!isLivePlaying) {
                                            HapticFeedback.tick(context)
                                            isLivePressingLocal = true
                                        }
                                    },
                                    onPress = {
                                        try {
                                            tryAwaitRelease()
                                        } finally {
                                            isLivePressingLocal = false
                                        }
                                    }
                                )
                            }
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    text = if (isPlayingLive) "▶ 播放中" else "LIVE",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White
                                )
                            }
                        }
                    }
                }
            }

            if (isFront && showFileSize) {
                val sizeLabel = remember(photo.size) { formatFileSize(photo.size) }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(16.dp)
                        .drawWithCache {
                            val r = 11.dp.toPx()
                            val corner = CornerRadius(r, r)
                            val bodyBrush = Brush.linearGradient(
                                colors = listOf(Color(0xBC181B24), Color(0xCC0D0F15)),
                                start = Offset.Zero,
                                end = Offset(size.width, size.height)
                            )
                            val rimBrush = Brush.linearGradient(
                                colors = listOf(
                                    Color.White.copy(alpha = 0.44f),
                                    Color.White.copy(alpha = 0.16f),
                                    Color.White.copy(alpha = 0.08f),
                                    Color.White.copy(alpha = 0.26f)
                                ),
                                start = Offset.Zero,
                                end = Offset(size.width, size.height)
                            )
                            val rimStroke = Stroke(width = 0.8.dp.toPx())
                            onDrawWithContent {
                                drawRoundRect(brush = bodyBrush, cornerRadius = corner)
                                drawContent()
                                drawRoundRect(brush = rimBrush, cornerRadius = corner, style = rimStroke)
                            }
                        }
                ) {
                    Text(
                        text = sizeLabel,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            // API 28~30 降级遮罩：仅在 Android 12 以下渲染，通过动态 alpha 降低对比度，不拦截事件
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            alpha = depthScrimAlpha().coerceIn(0f, 1f)
                        }
                        .background(scrimColor)
                )
            }
        }
    }

    Surface(
        shape = PhotoShape,
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = cardFrameModifier
    ) {
        cardInnerContent()
    }
}
