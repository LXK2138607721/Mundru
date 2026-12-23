package com.lumina.cleaner.ui.deck

import android.content.Context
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
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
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

private val PhotoCornerRadius = DEFAULT_PAPER_OUTER_RADIUS_DP.dp
private val PhotoShape = RoundedCornerShape(PhotoCornerRadius)

class DeckCardGeometrySlot {
    internal var geometry: PaperGeometry? = null
    internal var imageRatio: Float = DEFAULT_PAPER_PHOTO_RATIO
    internal var previewKey: String = ""
}

private class DynamicCornerShape(
    private val radiusProvider: () -> Float
) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val r = radiusProvider().coerceIn(0f, size.minDimension * 0.5f)
        return Outline.Rounded(RoundRect(Rect(Offset.Zero, size), CornerRadius(r, r)))
    }
}

/**
 * 卡片内照片区显示画幅计算：
 * - 将内照片区宽高比约束至 `[9/16, 16/9]` 区间，极端长图/宽图居中裁切显示主体；
 * - 常规 3:4、4:3、方图、16:9 保持原比例意象，并与全屏大图查看器 Fit 原图无缝衔接。
 */
internal fun deckCardAspectRatio(aspectRatio: Float): Float = clampedPaperPhotoRatio(aspectRatio)

/**
 * 统一的主舞台内照片区目标解码宽度（扣除舞台左右 48dp 与两侧 8dp 相纸边）。
 * 四处调用方（冷启动预热、主屏、卡片渲染、查看器首帧）共享同一稳定键。
 */
internal fun deckCardTargetWidthPx(screenWidthDp: Int, density: Float): Int {
    val safeD = if (density.isFinite() && density > 0f) density else 1f
    val outerWidthPx = ((screenWidthDp - 48).coerceAtLeast(240) * safeD).roundToInt().coerceIn(360, 1280)
    val defaultInsetPx = (DEFAULT_PAPER_INSET_DP * safeD).roundToInt().coerceAtLeast(0)
    val maxInsetByShortSide = (outerWidthPx * MAX_PAPER_INSET_FRACTION).toInt().coerceAtLeast(0)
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

// Cache the moving face *and its shadow* in local coordinates. The two opposite insets
// leave the measured size and hit box unchanged and give the shadow room in the texture and right-edge curl.
private fun movingCardLayer(bypassOffscreen: () -> Boolean): Modifier = Modifier.layout { measurable, constraints ->
    val gutter = 48.dp.roundToPx()
    val layer = measurable.measure(constraints.offset(gutter * 2, gutter * 2))
    layout(layer.width - gutter * 2, layer.height - gutter * 2) { layer.place(-gutter, -gutter) }
}.graphicsLayer {
    compositingStrategy = if (bypassOffscreen()) CompositingStrategy.Auto else CompositingStrategy.Offscreen
}
    .then(
        if (BuildConfig.TRACE_DECK_RENDERING) {
            Modifier.drawWithContent {
                MundruPerfTrace.deckRenderSection("card-cache-record", size.width, size.height) { drawContent() }
            }
        } else Modifier
    )
    .padding(48.dp)

/** 先在相片纸外框本地坐标中生成透明边缘，再对整个轮廓旋转、缩放和平移。折角激活时跳过平面裁剪。 */
private fun Modifier.smoothPhotoOutlineMask(
    skipMask: () -> Boolean = { false },
    outerRadiusProvider: () -> Float
): Modifier =
    drawWithCache {
        val inset = minOf(1.25f, size.minDimension / 2f)
        val initialRadius = outerRadiusProvider()
        val clearPaint = if (Build.VERSION.SDK_INT >= 29) {
            android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                blendMode = android.graphics.BlendMode.CLEAR
            }
        } else null
        val outerRectF = android.graphics.RectF(-1f, -1f, size.width + 1f, size.height + 1f)
        val innerRectF = android.graphics.RectF(inset, inset, size.width - inset, size.height - inset)
        var cachedRadius = initialRadius
        var cachedInnerRadius = (initialRadius - inset).coerceAtLeast(0f)
        var cachedPath = if (Build.VERSION.SDK_INT < 29) {
            Path().apply {
                fillType = PathFillType.EvenOdd
                addRect(Rect(-1f, -1f, size.width + 1f, size.height + 1f))
                addRoundRect(
                    RoundRect(
                        Rect(inset, inset, size.width - inset, size.height - inset),
                        CornerRadius(cachedInnerRadius)
                    )
                )
            }
        } else null

        onDrawWithContent {
            val currentRadius = outerRadiusProvider()
            if (abs(currentRadius - cachedRadius) > 0.25f) {
                cachedRadius = currentRadius
                cachedInnerRadius = (currentRadius - inset).coerceAtLeast(0f)
                if (Build.VERSION.SDK_INT < 29) {
                    cachedPath = Path().apply {
                        fillType = PathFillType.EvenOdd
                        addRect(Rect(-1f, -1f, size.width + 1f, size.height + 1f))
                        addRoundRect(
                            RoundRect(
                                Rect(inset, inset, size.width - inset, size.height - inset),
                                CornerRadius(cachedInnerRadius)
                            )
                        )
                    }
                }
            }
            drawContent()
            if (skipMask()) return@onDrawWithContent
            MundruPerfTrace.deckRenderSection("card-outline-mask", size.width, size.height) {
                if (Build.VERSION.SDK_INT >= 29 && clearPaint != null) {
                    drawContext.canvas.nativeCanvas.drawDoubleRoundRect(
                        outerRectF, 0f, 0f, innerRectF, cachedInnerRadius, cachedInnerRadius, clearPaint
                    )
                } else {
                    cachedPath?.let { drawPath(it, Color.Black, blendMode = BlendMode.Clear) }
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
    lockGeometry: Boolean = false,
    paperFrameAlphaProvider: () -> Float = { 1f },
    geometrySlot: DeckCardGeometrySlot? = null,
    curlEnabled: Boolean = false,
    curlAmountProvider: () -> Float = { 0f },
    curlInvalidStateProvider: () -> Boolean = { false },
    onCurlDrawDiagnostic: ((eligible: Boolean, active: Boolean, reasonName: String) -> Unit)? = null,
    onImageLoaded: ((succeeded: Boolean) -> Unit)? = null,
    onInteractiveDraw: (() -> Unit)? = null
) {
    val interactiveDraw by rememberUpdatedState(onInteractiveDraw)
    val latestPaperFrameAlpha by rememberUpdatedState(paperFrameAlphaProvider)
    val latestCurlAmount by rememberUpdatedState(curlAmountProvider)
    val latestCurlInvalidState by rememberUpdatedState(curlInvalidStateProvider)
    val latestOnCurlDiagnostic by rememberUpdatedState(onCurlDrawDiagnostic)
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
    val paperColors = remember(isDarkTheme) { deckPhotoPaperColors(isDarkTheme) }
    val defaultOuterRadiusPx = with(density) { PhotoCornerRadius.toPx() }
    val localGeomSlot = remember(photo.id) { DeckCardGeometrySlot() }
    val activeGeomSlot = geometrySlot ?: localGeomSlot
    val dynamicOuterShape = remember(activeGeomSlot, defaultOuterRadiusPx) {
        DynamicCornerShape { activeGeomSlot.geometry?.outerRadiusPx ?: defaultOuterRadiusPx }
    }
    val dynamicInnerShape = remember(activeGeomSlot, density.density) {
        DynamicCornerShape {
            activeGeomSlot.geometry?.innerRadiusPx
                ?: (DEFAULT_PAPER_INNER_RADIUS_DP * density.density)
        }
    }
    val glassRimColors = remember(isDarkTheme) {
        if (isDarkTheme) {
            listOf(
                Color.White.copy(alpha = 0.24f),
                Color.White.copy(alpha = 0.10f),
                Color.White.copy(alpha = 0.04f),
                Color.White.copy(alpha = 0.07f),
                Color.White.copy(alpha = 0.16f)
            )
        } else {
            listOf(
                Color.White.copy(alpha = 0.62f),
                Color.White.copy(alpha = 0.28f),
                Color.White.copy(alpha = 0.08f),
                Color.White.copy(alpha = 0.16f),
                Color.White.copy(alpha = 0.40f)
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
    val bitmapSlot = remember(photo.id, cardCacheKey) { DeckCardBitmapSlot() }
    if (readyBitmap != null && bitmapSlot.bitmap !== readyBitmap) {
        bitmapSlot.update(readyBitmap, cardCacheKey, isAnimated = false)
    }
    DisposableEffect(bitmapSlot) {
        onDispose { bitmapSlot.clear() }
    }
    val curlRenderer = if (curlEnabled && !isSimpleMode && renderPolicy.allowCurl) {
        remember(photo.id) { PaperCurlRenderer() }
    } else null
    DisposableEffect(curlRenderer) {
        onDispose { curlRenderer?.release() }
    }
    val lastCurlDiagRef = remember(photo.id) { arrayOfNulls<CurlFallbackReason>(1) }
    val lastCurlActiveRef = remember(photo.id) { booleanArrayOf(false) }

    fun evaluateCurlReason(canvasHardwareAccelerated: Boolean): CurlFallbackReason {
        if (!curlEnabled || curlRenderer == null) return CurlFallbackReason.LOW_POWER_POLICY
        val bmp = bitmapSlot.bitmap
        val isHdrGainmap = if (bmp != null && Build.VERSION.SDK_INT >= 34 && !bmp.isRecycled) {
            bmp.hasGainmap()
        } else false
        val input = CurlInput(
            hasBitmap = bmp != null,
            bitmapWidth = bmp?.width ?: 0,
            bitmapHeight = bmp?.height ?: 0,
            isBitmapRecycled = bmp?.isRecycled ?: true,
            isAnimatedDrawable = animatedFace || bitmapSlot.isAnimated,
            isCanvasHardwareAccelerated = canvasHardwareAccelerated,
            isHardwareBitmap = bmp?.config == android.graphics.Bitmap.Config.HARDWARE,
            isHardwareMeshAllowed = true,
            bitmapMatchesCacheKey = bitmapSlot.cacheKey == cardCacheKey,
            isHdrBitmap = isHdrGainmap,
            isViewing = false,
            isVortexActive = isVortexActive,
            isTrashArcActive = false,
            isReturning = false,
            isUpOrDownActive = latestCurlInvalidState()
        )
        return PaperCurlModel.curlFallbackReason(photo, input, renderPolicy)
    }

    fun isCurlVisualActive(): Boolean {
        if (curlRenderer == null || latestCurlAmount() <= PaperCurlModel.ACTIVE_EPSILON) return false
        return evaluateCurlReason(canvasHardwareAccelerated = true) == CurlFallbackReason.NONE
    }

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
                                localX = position.x - g.insetPx,
                                localY = position.y - g.insetPx,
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

    val trashGlowOverlayModifier = Modifier.drawWithCache {
        val w = size.width.coerceAtLeast(1f)
        val h = size.height.coerceAtLeast(1f)
        val geom = activeGeomSlot.geometry
        val insetPx = (geom?.insetPx ?: (DEFAULT_PAPER_INSET_DP * density.density).roundToInt()).toFloat()
            .coerceIn(0f, minOf(w, h) * 0.45f)
        val cornerPx = (geom?.outerRadiusPx ?: PhotoCornerRadius.toPx()).coerceIn(0f, minOf(w, h) * 0.5f)
        val innerW = (w - insetPx * 2f).coerceAtLeast(1f)
        val innerH = (h - insetPx * 2f).coerceAtLeast(1f)
        val innerCornerPx = (geom?.innerRadiusPx ?: (cornerPx - insetPx)).coerceIn(0f, minOf(innerW, innerH) * 0.5f)
        val outerCorner = CornerRadius(cornerPx, cornerPx)
        val innerCorner = CornerRadius(innerCornerPx, innerCornerPx)

        val trashStrokeWidth = 2.6.dp.toPx()
        val trashInset = trashStrokeWidth * 0.5f
        val trashCorner = CornerRadius((cornerPx - trashInset).coerceAtLeast(0f))
        val trashTopLeft = Offset(trashInset, trashInset)
        val trashSize = Size((w - trashInset * 2f).coerceAtLeast(1f), (h - trashInset * 2f).coerceAtLeast(1f))
        val trashStroke = Stroke(width = trashStrokeWidth)
        val trashWashBrush = Brush.verticalGradient(
            colors = listOf(
                paperColors.trashHighlight.copy(alpha = 0.28f),
                Color.Transparent
            ),
            startY = 0f,
            endY = h * 0.36f
        )
        val trashRimBrush = Brush.verticalGradient(
            colors = listOf(
                paperColors.trashHighlight.copy(alpha = 0.92f),
                paperColors.trashHighlight.copy(alpha = 0.42f)
            )
        )
        val paperRingPath = Path().apply {
            fillType = PathFillType.EvenOdd
            addRoundRect(RoundRect(0f, 0f, w, h, outerCorner))
            addRoundRect(
                RoundRect(
                    left = insetPx,
                    top = insetPx,
                    right = insetPx + innerW,
                    bottom = insetPx + innerH,
                    cornerRadius = innerCorner
                )
            )
        }

        onDrawWithContent {
            drawContent()
            val glow = resolvedTrashGlow.value
            if (glow <= 0.01f) return@onDrawWithContent
            val frameAlpha = latestPaperFrameAlpha().coerceIn(0f, 1f)
            if (frameAlpha <= 0.01f) return@onDrawWithContent
            if (isSimpleMode) {
                drawRoundRect(
                    color = paperColors.trashHighlight,
                    topLeft = trashTopLeft,
                    size = trashSize,
                    cornerRadius = trashCorner,
                    alpha = glow * frameAlpha,
                    style = trashStroke
                )
            } else {
                clipPath(paperRingPath) {
                    drawRect(
                        brush = trashWashBrush,
                        alpha = glow * frameAlpha
                    )
                }
                drawRoundRect(
                    brush = trashRimBrush,
                    topLeft = trashTopLeft,
                    size = trashSize,
                    cornerRadius = trashCorner,
                    alpha = glow * frameAlpha,
                    style = trashStroke
                )
            }
        }
    }

    val cardFrameModifier = modifier
        .then(paperLayoutModifier)
        .then(trashGlowOverlayModifier)
        .then(if (reuseMovingLayer && !isSimpleMode) movingCardLayer { isCurlVisualActive() } else Modifier)
        .then(
            if (isSimpleMode) {
                Modifier
            } else if (MundruPerfTrace.skipVortexCardShadow) {
                Modifier.graphicsLayer {
                    val frameAlpha = latestPaperFrameAlpha().coerceIn(0f, 1f)
                    val curled = isCurlVisualActive()
                    shadowElevation = if (curled || hideRimStroke() || frameAlpha <= 0.01f) 0f else 20.dp.toPx() * frameAlpha
                    shape = dynamicOuterShape
                    clip = false
                    ambientShadowColor = Color.Black.copy(alpha = 0.06f * frameAlpha)
                    spotShadowColor = Color.Black.copy(alpha = 0.10f * frameAlpha)
                }
            } else {
                Modifier.graphicsLayer {
                    val frameAlpha = latestPaperFrameAlpha().coerceIn(0f, 1f)
                    val curled = isCurlVisualActive()
                    shadowElevation = if (curled || frameAlpha <= 0.01f) 0f else 20.dp.toPx() * frameAlpha
                    shape = dynamicOuterShape
                    clip = false
                    ambientShadowColor = Color.Black.copy(alpha = 0.06f * frameAlpha)
                    spotShadowColor = Color.Black.copy(alpha = 0.10f * frameAlpha)
                }
            }
        )
        .then(
            if (isSimpleMode || !applySmoothOutline) Modifier
            else if (reuseMovingLayer) Modifier.drawWithContent {
                drawContent()
            }.then(
                Modifier.smoothPhotoOutlineMask(skipMask = { isCurlVisualActive() }) {
                    activeGeomSlot.geometry?.outerRadiusPx ?: defaultOuterRadiusPx
                }
            )
            else Modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .smoothPhotoOutlineMask(skipMask = { isCurlVisualActive() }) {
                    activeGeomSlot.geometry?.outerRadiusPx ?: defaultOuterRadiusPx
                }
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
                val geom = activeGeomSlot.geometry
                val insetPx = (geom?.insetPx ?: (DEFAULT_PAPER_INSET_DP * density.density).roundToInt()).toFloat()
                    .coerceIn(0f, minOf(w, h) * 0.45f)
                val cornerPx = (geom?.outerRadiusPx ?: PhotoCornerRadius.toPx()).coerceIn(0f, minOf(w, h) * 0.5f)
                val innerLeft = insetPx
                val innerTop = insetPx
                val innerW = (w - insetPx * 2f).coerceAtLeast(1f)
                val innerH = (h - insetPx * 2f).coerceAtLeast(1f)
                val innerCornerPx = (geom?.innerRadiusPx ?: (cornerPx - insetPx)).coerceIn(0f, minOf(innerW, innerH) * 0.5f)

                val outerCorner = CornerRadius(cornerPx, cornerPx)
                val innerCorner = CornerRadius(innerCornerPx, innerCornerPx)
                val innerTopLeft = Offset(innerLeft, innerTop)
                val innerSize = Size(innerW, innerH)

                val borderWidthPx = if (isSimpleMode) 1.dp.toPx() else 0.75.dp.toPx()
                val borderInset = borderWidthPx * 0.5f
                val borderCorner = CornerRadius((cornerPx - borderInset).coerceAtLeast(0f))
                val borderTopLeft = Offset(borderInset, borderInset)
                val borderSize = Size((w - borderInset * 2f).coerceAtLeast(1f), (h - borderInset * 2f).coerceAtLeast(1f))
                val borderStroke = Stroke(width = borderWidthPx)

                val matStroke = Stroke(width = maxOf(0.5.dp.toPx(), 1f))

                val rimInset = 1.6f
                val rimCorner = CornerRadius((cornerPx - rimInset).coerceAtLeast(0f))
                val rimTopLeft = Offset(rimInset, rimInset)
                val rimSize = Size((w - rimInset * 2f).coerceAtLeast(1f), (h - rimInset * 2f).coerceAtLeast(1f))
                val rimBrush = Brush.linearGradient(
                    colors = glassRimColors,
                    start = Offset.Zero,
                    end = Offset(w, h)
                )
                val rimStroke = Stroke(width = 1.dp.toPx())

                onDrawWithContent {
                    val frameAlpha = latestPaperFrameAlpha().coerceIn(0f, 1f)
                    val curlAmt = if (curlRenderer != null) latestCurlAmount().coerceIn(0f, 1f) else 0f
                    val nativeCanvas = drawContext.canvas.nativeCanvas
                    val geomNow = activeGeomSlot.geometry
                    if (curlRenderer != null && curlAmt > PaperCurlModel.ACTIVE_EPSILON && geomNow != null) {
                        val reason = evaluateCurlReason(nativeCanvas.isHardwareAccelerated)
                        val eligible = reason == CurlFallbackReason.NONE
                        if (lastCurlDiagRef[0] != reason || lastCurlActiveRef[0] != eligible) {
                            lastCurlDiagRef[0] = reason
                            lastCurlActiveRef[0] = eligible
                            latestOnCurlDiagnostic?.invoke(eligible, eligible, reason.name)
                        }
                        val bmp = bitmapSlot.bitmap
                        if (eligible && bmp != null && !bmp.isRecycled) {
                            curlRenderer.draw(
                                canvas = nativeCanvas,
                                bitmap = bmp,
                                geometry = geomNow,
                                paperColors = paperColors,
                                amount = curlAmt,
                                density = density.density,
                                frameAlpha = frameAlpha,
                                hideRimStroke = hideRimStroke()
                            )
                            // Draw content only for the rigid BottomStart file-size pill (photo box fades out under curl).
                            drawContent()
                            return@onDrawWithContent
                        }
                    } else if (lastCurlActiveRef[0]) {
                        lastCurlActiveRef[0] = false
                        lastCurlDiagRef[0] = CurlFallbackReason.NONE
                    }

                    if (frameAlpha > 0.01f) {
                        drawRoundRect(
                            color = paperColors.surface,
                            cornerRadius = outerCorner,
                            alpha = frameAlpha
                        )
                    }
                    drawContent()
                    interactiveDraw?.let { if (badgeImageReady) it() }

                    if (frameAlpha > 0.01f) {
                        drawRoundRect(
                            color = paperColors.innerMatBorder,
                            topLeft = innerTopLeft,
                            size = innerSize,
                            cornerRadius = innerCorner,
                            alpha = frameAlpha,
                            style = matStroke
                        )
                    }
                    if (isSimpleMode) {
                        if (frameAlpha > 0.01f) {
                            drawRoundRect(
                                color = paperColors.outerBorder,
                                topLeft = borderTopLeft,
                                size = borderSize,
                                cornerRadius = borderCorner,
                                alpha = frameAlpha,
                                style = borderStroke
                            )
                        }
                    } else if (!hideRimStroke() && frameAlpha > 0.01f) {
                        drawRoundRect(
                            color = paperColors.outerBorder,
                            topLeft = borderTopLeft,
                            size = borderSize,
                            cornerRadius = borderCorner,
                            alpha = frameAlpha,
                            style = borderStroke
                        )
                        drawRoundRect(
                            brush = rimBrush,
                            topLeft = rimTopLeft,
                            size = rimSize,
                            cornerRadius = rimCorner,
                            alpha = frameAlpha,
                            style = rimStroke
                        )
                    }
                }
            }

        Layout(
            modifier = contentBoxModifier,
            content = {
                Box(
                    modifier = Modifier
                        .graphicsLayer {
                            clip = !isCurlVisualActive()
                            shape = dynamicInnerShape
                        }
                ) {
                    // 底层静态图片 + 实况层（作为角标液态玻璃的兄弟采样底层；折角网格激活时隐藏平面照片避免重绘双影）
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                alpha = if (isCurlVisualActive()) 0f else 1f
                            }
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
                                    if (anim == null && bmp != null && !bmp.isRecycled) {
                                        bitmapSlot.update(bmp, cardCacheKey, isAnimated = false)
                                    } else {
                                        bitmapSlot.update(null, cardCacheKey, isAnimated = anim != null)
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
            val insetPx = (activeGeomSlot.geometry?.insetPx ?: (DEFAULT_PAPER_INSET_DP * density.density).roundToInt())
                .coerceIn(0, ((minOf(outerW, outerH) - 1) / 2).coerceAtLeast(0))
            val innerW = (outerW - insetPx * 2).coerceAtLeast(1)
            val innerH = (outerH - insetPx * 2).coerceAtLeast(1)
            val child = measurables.first().measure(Constraints.fixed(innerW, innerH))
            layout(outerW, outerH) {
                child.place(insetPx, insetPx)
            }
        }
    }

    Box(modifier = cardFrameModifier) {
        cardInnerContent()
    }
}
