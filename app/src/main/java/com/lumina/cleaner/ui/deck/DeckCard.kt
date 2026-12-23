package com.lumina.cleaner.ui.deck

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Animatable
import android.graphics.drawable.BitmapDrawable
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy as LayerCompositingStrategy
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.sp
import coil.Coil
import coil.compose.AsyncImage
import coil.memory.MemoryCache
import coil.request.ImageRequest
import coil.size.Precision
import coil.size.Scale
import com.lumina.cleaner.BuildConfig
import com.lumina.cleaner.MundruApp
import com.lumina.cleaner.core.model.PhotoDisplayAspectCache
import com.lumina.cleaner.core.model.PhotoItem
import com.lumina.cleaner.core.util.HapticFeedback
import com.lumina.cleaner.core.util.MundruPerfTrace
import com.lumina.cleaner.core.util.formatFileSize
import com.lumina.cleaner.core.util.profileImageSource
import com.lumina.cleaner.ui.glass.LiquidGlassSurface
import com.lumina.cleaner.ui.glass.LocalDeckRenderPolicy
import com.lumina.cleaner.ui.glass.MotionStyle
import com.lumina.cleaner.ui.glass.liquidBackdropSource
import com.lumina.cleaner.ui.glass.rememberLiquidBackdropState
import com.lumina.cleaner.ui.motion.MotionPhotoPlayer
import com.lumina.cleaner.ui.motion.MotionScaleType
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

class DeckCardGeometrySlot {
    internal var geometry: PaperGeometry? = null
    internal var imageRatio: Float = DEFAULT_PAPER_PHOTO_RATIO
    internal var previewKey: String = ""
}

private class BakedDepthBlurState {
    var sourceBitmap: Bitmap? = null
    var targetWidth: Int = -1
    var targetHeight: Int = -1
    var resumeEpoch: Int = -1
    var baked: Boolean = false
}

/**
 * 卡片内照片区显示画幅计算：
 * - 将内照片区宽高比约束至 `[9/16, 16/9]` 区间，极端长图/宽图居中裁切显示主体；
 * - 常规 3:4、4:3、方图、16:9 保持原比例意象，并与全屏大图查看器 Fit 原图无缝衔接。
 */
internal fun deckCardAspectRatio(aspectRatio: Float): Float = clampedPaperPhotoRatio(aspectRatio)

/**
 * 统一的主舞台内照片区目标解码宽度（扣除舞台左右 48dp 与两侧实体相纸白边）。
 * 四处调用方（冷启动预热、主屏、卡片渲染、查看器首帧）共享同一稳定键。
 */
internal fun deckCardTargetWidthPx(screenWidthDp: Int, density: Float): Int {
    val safeD = if (density.isFinite() && density > 0f) density else 1f
    val outerWidthPx = ((screenWidthDp - 48).coerceAtLeast(240) * safeD).roundToInt().coerceIn(360, 1280)
    val defaultInsetPx = (DEFAULT_PAPER_SIDE_INSET_DP * safeD).roundToInt().coerceAtLeast(0)
    val maxInsetByShortSide = floor(outerWidthPx * MAX_PAPER_INSET_FRACTION).toInt().coerceAtLeast(0)
    val insetPx = minOf(defaultInsetPx, maxInsetByShortSide, ((outerWidthPx - 1) / 2).coerceAtLeast(0))
    return (outerWidthPx - insetPx * 2).coerceIn(360, 1280)
}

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

// 在本地坐标缓存移动主卡及其 18dp 投影：32dp 外扩留白兼顾投影完整不裁切与显著缩小离屏纹理占用。
private val MovingCardLayer: Modifier = Modifier.layout { measurable, constraints ->
    val gutter = 32.dp.roundToPx()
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
    .padding(32.dp)

/** 先在直角相片纸本地坐标中生成 1.25px 透明抗锯齿边缘，旋转与倾斜时保持丝滑锐利无阶梯锯齿。 */
private val SmoothPhotoOutlineMask: Modifier = Modifier.drawWithCache {
    val inset = minOf(1.25f, size.minDimension / 2f)
    val clearPaint = if (Build.VERSION.SDK_INT >= 29) {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            blendMode = android.graphics.BlendMode.CLEAR
        }
    } else null
    val outerRectF = android.graphics.RectF(-1f, -1f, size.width + 1f, size.height + 1f)
    val innerRectF = android.graphics.RectF(inset, inset, size.width - inset, size.height - inset)
    val fallbackPath = if (Build.VERSION.SDK_INT < 29) {
        Path().apply {
            fillType = PathFillType.EvenOdd
            addRect(Rect(-1f, -1f, size.width + 1f, size.height + 1f))
            addRect(Rect(inset, inset, size.width - inset, size.height - inset))
        }
    } else null

    onDrawWithContent {
        drawContent()
        MundruPerfTrace.deckRenderSection("card-outline-mask", size.width, size.height) {
            if (Build.VERSION.SDK_INT >= 29 && clearPaint != null) {
                drawContext.canvas.nativeCanvas.drawDoubleRoundRect(
                    outerRectF, 0f, 0f, innerRectF, 0f, 0f, clearPaint
                )
            } else {
                fallbackPath?.let { drawPath(it, Color.Black, blendMode = BlendMode.Clear) }
            }
        }
    }
}

/**
 * Mundru 核心相册卡片组件 (DeckCard)
 * 品牌释义：Mundru 源自格陵兰语（Greenlandic），意为「擦掉 / 擦除」。
 * 单体设计：四边直角实体印相纸（拍立得比例）、内凹照片窗口、1/4 分辨率单次烘焙景深模糊、LIVE / HDR / GIF / 体积真·液态玻璃徽标。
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
    enableTrashGlow: Boolean = true,
    cardShadowElevationDp: Float = 18f,
    blurResumeEpoch: () -> Int = { 0 },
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
    lockGeometry: Boolean = false,
    paperFrameAlphaProvider: () -> Float = { 1f },
    geometrySlot: DeckCardGeometrySlot? = null,
    onImageLoaded: ((succeeded: Boolean) -> Unit)? = null,
    onInteractiveDraw: (() -> Unit)? = null
) {
    val interactiveDraw by rememberUpdatedState(onInteractiveDraw)
    val latestPaperFrameAlpha by rememberUpdatedState(paperFrameAlphaProvider)
    val latestBlurResumeEpoch by rememberUpdatedState(blurResumeEpoch)
    val renderPolicy = LocalDeckRenderPolicy.current
    val isSimpleMode = renderPolicy.style == MotionStyle.SIMPLE
    val allowDepthBlur = renderPolicy.allowDepthBlur
    val latestTrashGlow by rememberUpdatedState(trashGlowAlpha)
    val resolvedTrashGlow = if (enableTrashGlow) {
        remember {
            derivedStateOf(structuralEqualityPolicy()) { latestTrashGlow().coerceIn(0f, 1f) }
        }
    } else null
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
    val paperColors = remember(isDarkTheme) { deckPhotoPaperColors(isDarkTheme) }
    val localGeomSlot = remember(photo.id) { DeckCardGeometrySlot() }
    val activeGeomSlot = geometrySlot ?: localGeomSlot
    val currentOnClick by rememberUpdatedState(onClick)
    val currentOnDoubleClick by rememberUpdatedState(onDoubleClick)

    // An animated drawable redraws every frame; keep it and live/HDR content on their original path.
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
    var loadedStillBitmap by remember(photo.id, cardCacheKey) { mutableStateOf<Bitmap?>(null) }
    val rawBlurBitmap = if (!photo.isHdr && !isGif && !animatedFace) (readyBitmap ?: loadedStillBitmap) else null
    val eligibleFastBlurBitmap = rawBlurBitmap?.takeIf { bmp ->
        !bmp.isRecycled && bmp.width > 0 && bmp.height > 0 &&
            !(Build.VERSION.SDK_INT >= 34 && bmp.hasGainmap())
    }
    val fastBlurImageBitmap = remember(eligibleFastBlurBitmap) {
        eligibleFastBlurBitmap?.asImageBitmap()
    }
    val canUseFastBakedBlur = allowDepthBlur && !isSimpleMode && depthLayer == null &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
        eligibleFastBlurBitmap != null && fastBlurImageBitmap != null

    // 1/4 分辨率单次烘焙景深层（仅在开启景深且 API 31+ 分配，单卡仅 ~0.35 MB，滑动全程零高斯模糊重算）
    val tinyBlurSourceLayer = if (allowDepthBlur && !isSimpleMode && depthLayer == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        rememberGraphicsLayer()
    } else null
    val tinyBlurBakedLayer = if (allowDepthBlur && !isSimpleMode && depthLayer == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        rememberGraphicsLayer()
    } else null
    val bakedBlurState = remember(photo.id, cardCacheKey) { BakedDepthBlurState() }
    val staticQuarterBlurEffect = if (allowDepthBlur && !isSimpleMode && depthLayer == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        remember(density.density) {
            val qPx = (14f * density.density * 0.25f).coerceAtLeast(1.5f)
            android.graphics.RenderEffect.createBlurEffect(
                qPx, qPx, android.graphics.Shader.TileMode.CLAMP
            ).asComposeRenderEffect()
        }
    } else null

    // 兜底动态模糊缓存（仅服务 HDR / GIF / 首帧尚未落位位图；量化步进减少 RenderEffect 抖动）
    val fallbackBlurCache = if (allowDepthBlur && !canUseFastBakedBlur && depthLayer == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        remember {
            DeckBlurCache { px ->
                android.graphics.RenderEffect.createBlurEffect(
                    px, px, android.graphics.Shader.TileMode.CLAMP
                ).asComposeRenderEffect()
            }
        }
    } else null

    // 点击播放单次标志
    var badgeImageReady by remember(photo.id, cardImageRequest) { mutableStateOf(false) }
    var isLivePlaying by remember(photo.id, isFront) { mutableStateOf(false) }
    // 按住卡片主体/徽标临时预览标志
    var isLivePressingLocal by remember(photo.id, isFront) { mutableStateOf(false) }
    val isPlayingLive = isLivePlaying || isLivePressingLocal || isLivePressingExternal

    // 真实显示比例：优先使用已纠偏或 MediaStore 旋转规整后的比例；手势/飞行期间锁住几何，落定后应用纠偏
    var decodedAspectRatio by remember(photo.id, photo.uri) {
        mutableStateOf(PhotoDisplayAspectCache.get(photo.id))
    }
    var appliedAspectRatio by remember(photo.id, photo.uri) {
        mutableStateOf(decodedAspectRatio ?: photo.aspectRatio)
    }
    LaunchedEffect(decodedAspectRatio, lockGeometry, photo.aspectRatio) {
        if (!lockGeometry) {
            val target = decodedAspectRatio ?: photo.aspectRatio
            if (abs(appliedAspectRatio - target) > 0.001f) {
                appliedAspectRatio = target
            }
        }
    }
    activeGeomSlot.imageRatio = appliedAspectRatio
    activeGeomSlot.previewKey = cardCacheKey

    val canLiveLongPress = photo.isLivePhoto && photo.motionVideoLength > 0

    val gestureModifier = if (enableGestures) {
        Modifier.pointerInput(photo.id, canLiveLongPress, appliedAspectRatio) {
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
                        val g = activeGeomSlot.geometry
                        val focus = if (g != null) {
                            mapInnerPointToImageFocus(
                                localX = position.x - g.insetSidePx,
                                localY = position.y - g.insetTopPx,
                                sourceAspectRatio = appliedAspectRatio,
                                innerWidth = g.photo.width,
                                innerHeight = g.photo.height
                            )
                        } else {
                            mapInnerPointToImageFocus(
                                localX = position.x,
                                localY = position.y,
                                sourceAspectRatio = appliedAspectRatio,
                                innerWidth = size.width.toFloat(),
                                innerHeight = size.height.toFloat()
                            )
                        }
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

    val paperLayoutModifier = Modifier.layout { measurable, constraints ->
        val fallbackW = ((configuration.screenWidthDp - 48).coerceAtLeast(240) * density.density).roundToInt()
        val fallbackH = (configuration.screenHeightDp * density.density * 0.78f).roundToInt().coerceAtLeast(240)
        val availW = if (constraints.hasBoundedWidth) constraints.maxWidth else fallbackW
        val availH = if (constraints.hasBoundedHeight) constraints.maxHeight else fallbackH
        val geom = measurePaper(availW, availH, appliedAspectRatio, density.density)
        activeGeomSlot.geometry = geom
        activeGeomSlot.imageRatio = appliedAspectRatio
        activeGeomSlot.previewKey = cardCacheKey
        val placeable = measurable.measure(Constraints.fixed(geom.outerWidthPx, geom.outerHeightPx))
        layout(geom.outerWidthPx, geom.outerHeightPx) {
            placeable.place(0, 0)
        }
    }

    // 仅视觉前卡挂载删除高光层，且在首次出现拉动高光时按需惰性构建 Path/Brush，普通左右滑 0 分配
    val trashGlowOverlayModifier = if (resolvedTrashGlow != null) {
        Modifier.drawWithCache {
            val w = size.width.coerceAtLeast(1f)
            val h = size.height.coerceAtLeast(1f)
            val trashStrokeWidth = 2.6.dp.toPx()
            val trashInset = trashStrokeWidth * 0.5f
            val trashTopLeft = Offset(trashInset, trashInset)
            val trashSize = Size((w - trashInset * 2f).coerceAtLeast(1f), (h - trashInset * 2f).coerceAtLeast(1f))
            val trashStroke = Stroke(width = trashStrokeWidth)
            var lazyRingPath: Path? = null
            var lazyWashBrush: Brush? = null
            var lazyRimBrush: Brush? = null

            onDrawWithContent {
                drawContent()
                val glow = resolvedTrashGlow.value
                if (glow <= 0.01f) return@onDrawWithContent
                val frameAlpha = latestPaperFrameAlpha().coerceIn(0f, 1f)
                if (frameAlpha <= 0.01f) return@onDrawWithContent
                if (isSimpleMode) {
                    drawRect(
                        color = paperColors.trashHighlight,
                        topLeft = trashTopLeft,
                        size = trashSize,
                        alpha = glow * frameAlpha,
                        style = trashStroke
                    )
                } else {
                    val ringPath = lazyRingPath ?: run {
                        val geom = activeGeomSlot.geometry
                        val sidePx = (geom?.insetSidePx ?: (DEFAULT_PAPER_SIDE_INSET_DP * density.density).roundToInt()).toFloat()
                            .coerceIn(0f, w * 0.45f)
                        val topPx = (geom?.insetTopPx ?: sidePx.roundToInt()).toFloat()
                            .coerceIn(0f, h * 0.45f)
                        val bottomPx = (geom?.insetBottomPx ?: (DEFAULT_PAPER_BOTTOM_INSET_DP * density.density).roundToInt()).toFloat()
                            .coerceIn(0f, (h - topPx - 1f).coerceAtLeast(0f))
                        val innerW = (w - sidePx * 2f).coerceAtLeast(1f)
                        val innerH = (h - topPx - bottomPx).coerceAtLeast(1f)
                        Path().apply {
                            fillType = PathFillType.EvenOdd
                            addRect(Rect(0f, 0f, w, h))
                            addRect(Rect(sidePx, topPx, sidePx + innerW, topPx + innerH))
                        }.also { lazyRingPath = it }
                    }
                    val washBrush = lazyWashBrush ?: Brush.verticalGradient(
                        colors = listOf(paperColors.trashHighlight.copy(alpha = 0.26f), Color.Transparent),
                        startY = 0f,
                        endY = h * 0.38f
                    ).also { lazyWashBrush = it }
                    val rimBrush = lazyRimBrush ?: Brush.verticalGradient(
                        colors = listOf(
                            paperColors.trashHighlight.copy(alpha = 0.92f),
                            paperColors.trashHighlight.copy(alpha = 0.46f)
                        )
                    ).also { lazyRimBrush = it }
                    clipPath(ringPath) {
                        drawRect(brush = washBrush, alpha = glow * frameAlpha)
                    }
                    drawRect(
                        brush = rimBrush,
                        topLeft = trashTopLeft,
                        size = trashSize,
                        alpha = glow * frameAlpha,
                        style = trashStroke
                    )
                }
            }
        }
    } else Modifier

    val cardFrameModifier = modifier
        .then(paperLayoutModifier)
        .then(trashGlowOverlayModifier)
        .then(if (reuseMovingLayer && !isSimpleMode) MovingCardLayer else Modifier)
        .then(
            if (isSimpleMode || cardShadowElevationDp <= 0.01f) {
                Modifier
            } else {
                val ambientAlpha = if (isDarkTheme) 0.30f else 0.09f
                val spotAlpha = if (isDarkTheme) 0.44f else 0.17f
                Modifier.graphicsLayer {
                    val frameAlpha = latestPaperFrameAlpha().coerceIn(0f, 1f)
                    val skipShadow = (MundruPerfTrace.skipVortexCardShadow && hideRimStroke()) || frameAlpha <= 0.01f
                    shadowElevation = if (skipShadow) 0f else cardShadowElevationDp.dp.toPx() * frameAlpha
                    shape = RectangleShape
                    clip = false
                    ambientShadowColor = Color.Black.copy(alpha = ambientAlpha * frameAlpha)
                    spotShadowColor = Color.Black.copy(alpha = spotAlpha * frameAlpha)
                }
            }
        )
        .then(
            if (isSimpleMode || !applySmoothOutline) Modifier
            else if (reuseMovingLayer) SmoothPhotoOutlineMask
            else Modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .then(SmoothPhotoOutlineMask)
        )
        .then(gestureModifier)

    // 景深模糊严格限定在直角内照片区容器内部（零四边色块外溢）：
    // - 常规静态图走 1/4 分辨率单次烘焙离屏层 + 焦段平滑淡出（0 每帧高斯模糊，显存压低 >95%）；
    // - HDR/GIF 或首帧占位回退量化动态 RenderEffect。
    val photoDepthModifier = when {
        depthLayer != null -> depthLayer
        canUseFastBakedBlur && tinyBlurSourceLayer != null && tinyBlurBakedLayer != null && staticQuarterBlurEffect != null -> {
            val bmp = eligibleFastBlurBitmap!!
            val imgBmp = fastBlurImageBitmap!!
            Modifier.drawWithContent {
                val blurDp = if (cacheFixedBlur) retainedDeckBlurDp else depthBlurRadiusDp()
                if (blurDp <= 0.5f || size.width < 2f || size.height < 2f || bmp.isRecycled) {
                    drawContent()
                    return@drawWithContent
                }
                val t = (blurDp / 12f).coerceIn(0f, 1f)
                val blurAlpha = t * t * (3f - 2f * t)
                val dstW = (size.width * 0.25f).roundToInt().coerceIn(32, 320)
                val dstH = (size.height * 0.25f).roundToInt().coerceIn(32, 560)
                val epoch = latestBlurResumeEpoch()
                if (!bakedBlurState.baked ||
                    bakedBlurState.sourceBitmap !== bmp ||
                    bakedBlurState.targetWidth != dstW ||
                    bakedBlurState.targetHeight != dstH ||
                    bakedBlurState.resumeEpoch != epoch
                ) {
                    val crop = computeCenterCropMapping(
                        sourceWidth = bmp.width.toFloat(),
                        sourceHeight = bmp.height.toFloat(),
                        targetWidth = dstW.toFloat(),
                        targetHeight = dstH.toFloat()
                    )
                    val drawW = (bmp.width * crop.scale).roundToInt().coerceAtLeast(1)
                    val drawH = (bmp.height * crop.scale).roundToInt().coerceAtLeast(1)
                    val offX = crop.offsetX.roundToInt()
                    val offY = crop.offsetY.roundToInt()
                    tinyBlurSourceLayer.renderEffect = staticQuarterBlurEffect
                    tinyBlurSourceLayer.clip = true
                    tinyBlurSourceLayer.record(size = IntSize(dstW, dstH)) {
                        drawImage(
                            image = imgBmp,
                            dstOffset = IntOffset(offX, offY),
                            dstSize = IntSize(drawW, drawH),
                            filterQuality = FilterQuality.Low
                        )
                    }
                    tinyBlurBakedLayer.compositingStrategy = LayerCompositingStrategy.Offscreen
                    tinyBlurBakedLayer.clip = true
                    tinyBlurBakedLayer.record(size = IntSize(dstW, dstH)) {
                        drawLayer(tinyBlurSourceLayer)
                    }
                    bakedBlurState.sourceBitmap = bmp
                    bakedBlurState.targetWidth = dstW
                    bakedBlurState.targetHeight = dstH
                    bakedBlurState.resumeEpoch = epoch
                    bakedBlurState.baked = true
                }
                if (blurAlpha < 0.995f) {
                    drawContent()
                }
                tinyBlurBakedLayer.alpha = blurAlpha
                scale(
                    scaleX = size.width / dstW.toFloat(),
                    scaleY = size.height / dstH.toFloat(),
                    pivot = Offset.Zero
                ) {
                    drawLayer(tinyBlurBakedLayer)
                }
            }
        }
        fallbackBlurCache != null -> {
            Modifier
                .then(
                    if (cacheFixedBlur || cacheVortexBlur) {
                        Modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                    } else Modifier
                )
                .graphicsLayer {
                    val blurDp = if (cacheFixedBlur) retainedDeckBlurDp else depthBlurRadiusDp()
                    val rawPx = with(density) { blurDp.dp.toPx() }
                    val quantizedPx = if (blurDp > 0.5f && rawPx > 1f) ((rawPx / 3f).roundToInt().coerceAtLeast(1) * 3f) else 0f
                    val blurEffect = if (quantizedPx > 0f) {
                        MundruPerfTrace.deckRenderSection("card-depth-effect", size.width, size.height) {
                            fallbackBlurCache.at(quantizedPx).also { renderEffect = it }
                        }
                    } else {
                        renderEffect = null
                        null
                    }
                    clip = true
                    shape = RectangleShape
                    compositingStrategy = if (blurEffect != null && hideRimStroke()) {
                        CompositingStrategy.Offscreen
                    } else {
                        CompositingStrategy.Auto
                    }
                }
        }
        else -> Modifier
    }

    val drawFineCraft = !isSimpleMode && (isFront || enableTrashGlow)

    val contentBoxModifier = Modifier.fillMaxSize()
        .drawWithCache {
            val w = size.width.coerceAtLeast(1f)
            val h = size.height.coerceAtLeast(1f)
            val geom = activeGeomSlot.geometry
            val sidePx = (geom?.insetSidePx ?: (DEFAULT_PAPER_SIDE_INSET_DP * density.density).roundToInt()).toFloat()
                .coerceIn(0f, w * 0.45f)
            val topPx = (geom?.insetTopPx ?: sidePx.roundToInt()).toFloat()
                .coerceIn(0f, h * 0.45f)
            val bottomPx = (geom?.insetBottomPx ?: (DEFAULT_PAPER_BOTTOM_INSET_DP * density.density).roundToInt()).toFloat()
                .coerceIn(0f, (h - topPx - 1f).coerceAtLeast(0f))
            val innerW = (w - sidePx * 2f).coerceAtLeast(1f)
            val innerH = (h - topPx - bottomPx).coerceAtLeast(1f)
            val innerTopLeft = Offset(sidePx, topPx)
            val innerSize = Size(innerW, innerH)

            val paperBrush = if (drawFineCraft) {
                Brush.verticalGradient(
                    colors = listOf(paperColors.surfaceTop, paperColors.surfaceBottom),
                    startY = 0f,
                    endY = h
                )
            } else null
            val recessBandPx = maxOf(1.5.dp.toPx(), 1.5f)
            val topRecessBrush = if (drawFineCraft) {
                Brush.verticalGradient(
                    colors = listOf(paperColors.innerRecessShadow, Color.Transparent),
                    startY = topPx,
                    endY = topPx + recessBandPx
                )
            } else null
            val leftRecessBrush = if (drawFineCraft) {
                Brush.horizontalGradient(
                    colors = listOf(paperColors.innerRecessShadow.copy(alpha = paperColors.innerRecessShadow.alpha * 0.65f), Color.Transparent),
                    startX = sidePx,
                    endX = sidePx + recessBandPx
                )
            } else null

            val borderWidthPx = if (isSimpleMode) 1.dp.toPx() else 0.75.dp.toPx()
            val borderInset = borderWidthPx * 0.5f
            val borderTopLeft = Offset(borderInset, borderInset)
            val borderSize = Size((w - borderInset * 2f).coerceAtLeast(1f), (h - borderInset * 2f).coerceAtLeast(1f))
            val borderStroke = Stroke(width = borderWidthPx)
            val matStroke = Stroke(width = maxOf(0.6.dp.toPx(), 1f))
            val bevelPx = maxOf(0.8.dp.toPx(), 1f)

            onDrawWithContent {
                val frameAlpha = latestPaperFrameAlpha().coerceIn(0f, 1f)
                if (frameAlpha > 0.01f) {
                    if (paperBrush != null) {
                        drawRect(brush = paperBrush, alpha = frameAlpha)
                    } else {
                        drawRect(color = paperColors.surface, alpha = frameAlpha)
                    }
                }
                drawContent()
                interactiveDraw?.let { if (badgeImageReady) it() }

                if (frameAlpha > 0.01f) {
                    if (topRecessBrush != null && leftRecessBrush != null) {
                        drawRect(
                            brush = topRecessBrush,
                            topLeft = innerTopLeft,
                            size = Size(innerW, minOf(recessBandPx, innerH)),
                            alpha = frameAlpha
                        )
                        drawRect(
                            brush = leftRecessBrush,
                            topLeft = innerTopLeft,
                            size = Size(minOf(recessBandPx, innerW), innerH),
                            alpha = frameAlpha
                        )
                    }
                    drawRect(
                        color = paperColors.innerMatBorder,
                        topLeft = innerTopLeft,
                        size = innerSize,
                        alpha = frameAlpha,
                        style = matStroke
                    )
                }

                // 后排堆叠自然压暗层：仅在景深后卡 (scrim > 0) 施加极轻纸面投影感，晋升至前卡时平滑归零
                val depthDim = depthScrimAlpha().coerceIn(0f, 1f)
                if (!isSimpleMode && depthDim > 0.005f && frameAlpha > 0.01f) {
                    val veilAlpha = depthDim * (if (isDarkTheme) 0.62f else 0.24f) * frameAlpha
                    drawRect(color = Color.Black.copy(alpha = veilAlpha))
                }

                if (frameAlpha > 0.01f && (isSimpleMode || !hideRimStroke())) {
                    if (drawFineCraft) {
                        drawLine(
                            color = paperColors.edgeHighlight,
                            start = Offset(borderWidthPx, borderWidthPx),
                            end = Offset(w - borderWidthPx, borderWidthPx),
                            strokeWidth = bevelPx,
                            alpha = frameAlpha
                        )
                        drawLine(
                            color = paperColors.edgeHighlight,
                            start = Offset(borderWidthPx, borderWidthPx),
                            end = Offset(borderWidthPx, h - borderWidthPx),
                            strokeWidth = bevelPx,
                            alpha = frameAlpha
                        )
                        drawLine(
                            color = paperColors.edgeShadow,
                            start = Offset(borderWidthPx, h - borderWidthPx),
                            end = Offset(w - borderWidthPx, h - borderWidthPx),
                            strokeWidth = bevelPx,
                            alpha = frameAlpha
                        )
                        drawLine(
                            color = paperColors.edgeShadow,
                            start = Offset(w - borderWidthPx, borderWidthPx),
                            end = Offset(w - borderWidthPx, h - borderWidthPx),
                            strokeWidth = bevelPx,
                            alpha = frameAlpha
                        )
                    }
                    drawRect(
                        color = paperColors.outerBorder,
                        topLeft = borderTopLeft,
                        size = borderSize,
                        alpha = frameAlpha,
                        style = borderStroke
                    )
                }
            }
        }

    // 零额外开销的直角裁剪外框（替代重型 Material3 Surface，保留严格外裁切杜绝边缘色块）
    Box(modifier = cardFrameModifier.clipToBounds()) {
        Layout(
            modifier = contentBoxModifier,
            content = {
                Box(modifier = Modifier.clipToBounds()) {
                    // 底层静态图片 + 实况层（在直角照片窗内完成景深模糊与徽标采样）
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .then(photoDepthModifier)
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
                                    val bmp = (drawable as? BitmapDrawable)?.bitmap
                                    if (anim == null && bmp != null && !bmp.isRecycled && !photo.isHdr && !isGif) {
                                        if (loadedStillBitmap !== bmp) {
                                            loadedStillBitmap = bmp
                                        }
                                    } else {
                                        loadedStillBitmap = null
                                    }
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

                    // HDR、实况照片（Live Photo）与 GIF 动图真·液态玻璃折射徽标组（位于内图左上角，距内边 10dp）
                    if (isFront && (photo.isHdr || photo.isLivePhoto || isGif)) {
                        Row(
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(10.dp),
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
                        val sizePillShape = remember { RoundedCornerShape(11.dp) }
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(10.dp)
                                .then(
                                    if (isSimpleMode) {
                                        Modifier
                                            .background(Color(0xFF181B24), sizePillShape)
                                            .border(1.dp, Color.White.copy(alpha = 0.24f), sizePillShape)
                                    } else {
                                        Modifier.drawWithCache {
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
                                    }
                                )
                        ) {
                            Text(
                                text = sizeLabel,
                                maxLines = 1,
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
        ) { measurables, constraints ->
            val outerW = constraints.maxWidth.coerceAtLeast(1)
            val outerH = constraints.maxHeight.coerceAtLeast(1)
            val geom = activeGeomSlot.geometry
            val sidePx = (geom?.insetSidePx ?: (DEFAULT_PAPER_SIDE_INSET_DP * density.density).roundToInt())
                .coerceIn(0, ((outerW - 1) / 2).coerceAtLeast(0))
            val topPx = (geom?.insetTopPx ?: sidePx)
                .coerceIn(0, ((outerH - 1) / 2).coerceAtLeast(0))
            val bottomPx = (geom?.insetBottomPx ?: (DEFAULT_PAPER_BOTTOM_INSET_DP * density.density).roundToInt())
                .coerceIn(0, (outerH - topPx - 1).coerceAtLeast(0))
            val innerW = (outerW - sidePx * 2).coerceAtLeast(1)
            val innerH = (outerH - topPx - bottomPx).coerceAtLeast(1)
            val child = measurables.first().measure(Constraints.fixed(innerW, innerH))
            layout(outerW, outerH) {
                child.place(sidePx, topPx)
            }
        }
    }
}
