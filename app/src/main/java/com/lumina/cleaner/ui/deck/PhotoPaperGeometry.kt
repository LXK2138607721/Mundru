package com.lumina.cleaner.ui.deck

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import com.lumina.cleaner.ui.viewer.ImageFocus
import com.lumina.cleaner.ui.viewer.PhotoTransform
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

internal const val MIN_PAPER_PHOTO_RATIO = 9f / 16f
internal const val MAX_PAPER_PHOTO_RATIO = 16f / 9f
internal const val DEFAULT_PAPER_PHOTO_RATIO = 3f / 4f
internal const val DEFAULT_PAPER_INSET_DP = 8f
internal const val DEFAULT_PAPER_OUTER_RADIUS_DP = 24f
internal const val DEFAULT_PAPER_INNER_RADIUS_DP = 16f
internal const val MAX_PAPER_INSET_FRACTION = 0.04f

@Immutable
internal data class PhotoPaperColors(
    val surface: Color,
    val outerBorder: Color,
    val innerMatBorder: Color,
    val trashHighlight: Color
)

private val LightPhotoPaperColors = PhotoPaperColors(
    surface = Color(0xFFFCFBF8),
    outerBorder = Color(0x240F1720),
    innerMatBorder = Color(0x290F1720),
    trashHighlight = Color(0xFFEA4335)
)

private val DarkPhotoPaperColors = PhotoPaperColors(
    surface = Color(0xFF303236),
    outerBorder = Color(0x36FFFFFF),
    innerMatBorder = Color(0x4D0B0C0F),
    trashHighlight = Color(0xFFEA4335)
)

internal fun deckPhotoPaperColors(isDark: Boolean): PhotoPaperColors =
    if (isDark) DarkPhotoPaperColors else LightPhotoPaperColors

/**
 * 单张相片纸的完整像素几何（同一坐标系内的 px）：
 * - [outer]：包含四边等宽相片纸留白的外纸框矩形；
 * - [photo]：被夹紧至 `[9/16, 16/9]` 后居中放置的内照片区矩形；
 * - [outerRadiusPx] / [innerRadiusPx]：内外圆角半径，恒满足 `outerRadiusPx - innerRadiusPx == insetPx`。
 */
@Immutable
internal data class PaperGeometry(
    val outer: Rect,
    val photo: Rect,
    val outerRadiusPx: Float,
    val innerRadiusPx: Float,
    val insetPx: Int
) {
    val outerWidthPx: Int get() = outer.width.roundToInt().coerceAtLeast(1)
    val outerHeightPx: Int get() = outer.height.roundToInt().coerceAtLeast(1)
    val photoWidthPx: Int get() = photo.width.roundToInt().coerceAtLeast(1)
    val photoHeightPx: Int get() = photo.height.roundToInt().coerceAtLeast(1)
    val photoLocalRect: Rect get() = photo.translate(-outer.left, -outer.top)
}

@Immutable
internal data class CropMapping(
    val scale: Float,
    val offsetX: Float,
    val offsetY: Float
)

@Immutable
internal data class DeckViewerSource(
    val photoId: Long,
    val batchGeneration: Int,
    val innerInRoot: Rect,
    val radiusPx: Float,
    val previewKey: String,
    val imageRatio: Float
)

@Immutable
internal data class DeckFrontCardBounds(
    val photoId: Long,
    val batchGeneration: Int,
    val outerInRoot: Rect,
    val innerInRoot: Rect,
    val innerRadiusPx: Float,
    val imageRatio: Float,
    val previewKey: String
) {
    fun toViewerSource(): DeckViewerSource = DeckViewerSource(
        photoId = photoId,
        batchGeneration = batchGeneration,
        innerInRoot = innerInRoot,
        radiusPx = innerRadiusPx,
        previewKey = previewKey,
        imageRatio = imageRatio
    )
}

/**
 * 约束内照片区展示宽高比至 `[9/16, 16/9]`；非法值安全回退至 `3/4`。
 */
internal fun clampedPaperPhotoRatio(aspectRatio: Float): Float {
    if (!aspectRatio.isFinite() || aspectRatio <= 0f) return DEFAULT_PAPER_PHOTO_RATIO
    return aspectRatio.coerceIn(MIN_PAPER_PHOTO_RATIO, MAX_PAPER_PHOTO_RATIO)
}

/**
 * 根据舞台实际可用约束一次性计算相片纸外框与内照片区几何。
 * 空间受限时先压缩留白至短边 4% 以内并等比缩小半径，再整体收窄照片，杜绝负尺寸与硬拉伸。
 */
internal fun measurePaper(
    maxWidthPx: Int,
    maxHeightPx: Int,
    ratio: Float,
    density: Float
): PaperGeometry {
    val safeW = maxWidthPx.coerceAtLeast(1)
    val safeH = maxHeightPx.coerceAtLeast(1)
    val safeD = if (density.isFinite() && density > 0f) density else 1f
    val clampedRatio = clampedPaperPhotoRatio(ratio)

    val minSide = minOf(safeW, safeH)
    val defaultInsetPx = (DEFAULT_PAPER_INSET_DP * safeD).roundToInt().coerceAtLeast(0)
    val maxInsetByShortSide = floor(minSide * MAX_PAPER_INSET_FRACTION).toInt().coerceAtLeast(0)
    val maxSafeInset = ((minSide - 1) / 2).coerceAtLeast(0)
    val insetPx = minOf(defaultInsetPx, maxInsetByShortSide, maxSafeInset).coerceAtLeast(0)

    val radiusScale = if (defaultInsetPx > 0) {
        (insetPx.toFloat() / defaultInsetPx.toFloat()).coerceIn(0f, 1f)
    } else {
        1f
    }

    val availInnerW = (safeW - 2 * insetPx).coerceAtLeast(1)
    val availInnerH = (safeH - 2 * insetPx).coerceAtLeast(1)
    val idealW = minOf(availInnerW.toFloat(), availInnerH.toFloat() * clampedRatio)
    val idealH = idealW / clampedRatio
    val photoW = idealW.roundToInt().coerceIn(1, availInnerW)
    val photoH = idealH.roundToInt().coerceIn(1, availInnerH)
    val outerW = photoW + 2 * insetPx
    val outerH = photoH + 2 * insetPx

    val outerLeft = ((safeW - outerW) / 2).toFloat()
    val outerTop = ((safeH - outerH) / 2).toFloat()
    val outer = Rect(
        left = outerLeft,
        top = outerTop,
        right = outerLeft + outerW,
        bottom = outerTop + outerH
    )
    val photo = Rect(
        left = outerLeft + insetPx,
        top = outerTop + insetPx,
        right = outerLeft + insetPx + photoW,
        bottom = outerTop + insetPx + photoH
    )

    val maxOuterRadiusPx = minOf(outerW, outerH) * 0.5f
    val outerRadiusPx = (DEFAULT_PAPER_OUTER_RADIUS_DP * safeD * radiusScale)
        .coerceIn(insetPx.toFloat(), maxOuterRadiusPx)
    val innerRadiusPx = (outerRadiusPx - insetPx.toFloat()).coerceAtLeast(0f)

    return PaperGeometry(
        outer = outer,
        photo = photo,
        outerRadiusPx = outerRadiusPx,
        innerRadiusPx = innerRadiusPx,
        insetPx = insetPx
    )
}

/**
 * 居中 Crop 变换参数：原图 `(sourceWidth × sourceHeight)` 铺满内框 `(targetWidth × targetHeight)`。
 */
internal fun computeCenterCropMapping(
    sourceWidth: Float,
    sourceHeight: Float,
    targetWidth: Float,
    targetHeight: Float
): CropMapping {
    val sw = sourceWidth.takeIf { it.isFinite() && it > 0f } ?: 1f
    val sh = sourceHeight.takeIf { it.isFinite() && it > 0f } ?: 1f
    val tw = targetWidth.takeIf { it.isFinite() && it > 0f } ?: 1f
    val th = targetHeight.takeIf { it.isFinite() && it > 0f } ?: 1f
    val k = max(tw / sw, th / sh)
    return CropMapping(
        scale = k,
        offsetX = (tw - k * sw) * 0.5f,
        offsetY = (th - k * sh) * 0.5f
    )
}

/**
 * 将相对内照片区的点击坐标映射为原始照片归一化焦点；若双击落在相片纸留白上，
 * 先夹紧至最近有效内图边缘点，且始终传入原始 [sourceAspectRatio] 以避免被夹紧框比例扭曲。
 */
internal fun mapInnerPointToImageFocus(
    localX: Float,
    localY: Float,
    sourceAspectRatio: Float,
    innerWidth: Float,
    innerHeight: Float
): ImageFocus {
    val safeW = innerWidth.takeIf { it.isFinite() && it > 1f } ?: 1f
    val safeH = innerHeight.takeIf { it.isFinite() && it > 1f } ?: 1f
    val safeRatio = sourceAspectRatio.takeIf { it.isFinite() && it > 0f } ?: DEFAULT_PAPER_PHOTO_RATIO
    val clampedX = (if (localX.isFinite()) localX else safeW * 0.5f).coerceIn(0f, safeW)
    val clampedY = (if (localY.isFinite()) localY else safeH * 0.5f).coerceIn(0f, safeH)
    return PhotoTransform.imageFocusFromCrop(
        x = clampedX,
        y = clampedY,
        aspectRatio = safeRatio,
        width = safeW.roundToInt().coerceAtLeast(1),
        height = safeH.roundToInt().coerceAtLeast(1)
    )
}

/**
 * 大图查看器转场期间舞台原位纸框的透明度：进入前 25% 线性淡出，退出末 25% 反向恢复。
 */
internal fun stagePaperAlphaForViewerProgress(viewerProgress: Float): Float =
    (1f - (viewerProgress.coerceIn(0f, 1f) / 0.25f)).coerceIn(0f, 1f)
