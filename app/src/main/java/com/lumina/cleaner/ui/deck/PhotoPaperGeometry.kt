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
internal const val DEFAULT_PAPER_SIDE_INSET_DP = 10f
internal const val DEFAULT_PAPER_TOP_INSET_DP = DEFAULT_PAPER_SIDE_INSET_DP
internal const val DEFAULT_PAPER_BOTTOM_INSET_DP = 36f
internal const val DEFAULT_PAPER_INSET_DP = DEFAULT_PAPER_SIDE_INSET_DP
internal const val DEFAULT_PAPER_OUTER_RADIUS_DP = 0f
internal const val DEFAULT_PAPER_INNER_RADIUS_DP = 0f
internal const val MAX_PAPER_INSET_FRACTION = 0.045f
internal const val MAX_PAPER_BOTTOM_INSET_FRACTION = 0.16f

@Immutable
internal data class PhotoPaperColors(
    val surface: Color,
    val surfaceTop: Color,
    val surfaceBottom: Color,
    val outerBorder: Color,
    val edgeHighlight: Color,
    val edgeShadow: Color,
    val innerMatBorder: Color,
    val innerRecessShadow: Color,
    val trashHighlight: Color
)

private val LightPhotoPaperColors = PhotoPaperColors(
    surface = Color(0xFFFCFBF8),
    surfaceTop = Color(0xFFFFFFFF),
    surfaceBottom = Color(0xFFF5F3EC),
    outerBorder = Color(0x2B0F1720),
    edgeHighlight = Color(0xCCFFFFFF),
    edgeShadow = Color(0x1E0F1720),
    innerMatBorder = Color(0x2E0F1720),
    innerRecessShadow = Color(0x24000000),
    trashHighlight = Color(0xFFEA4335)
)

// 深色模式下采用低眩光暖白相纸色（类似暗房桌面上平放的实体白边照片），避免冷灰塑料框质感
private val DarkPhotoPaperColors = PhotoPaperColors(
    surface = Color(0xFFE6E4DC),
    surfaceTop = Color(0xFFEBE9E2),
    surfaceBottom = Color(0xFFDDDBD2),
    outerBorder = Color(0x45FFFFFF),
    edgeHighlight = Color(0x78FFFFFF),
    edgeShadow = Color(0x36000000),
    innerMatBorder = Color(0x420B0C0F),
    innerRecessShadow = Color(0x30000000),
    trashHighlight = Color(0xFFEA4335)
)

internal fun deckPhotoPaperColors(isDark: Boolean): PhotoPaperColors =
    if (isDark) DarkPhotoPaperColors else LightPhotoPaperColors

/**
 * 单张实体相片纸（拍立得/印相纸比例，四边直角 0dp）的完整像素几何（同一坐标系内的 px）：
 * - [outer]：包含上/左/右等宽窄白边与底部加宽下巴的直角外纸框矩形；
 * - [photo]：被夹紧至 `[9/16, 16/9]` 后置入窗口的直角内照片区矩形；
 * - [outerRadiusPx] / [innerRadiusPx]：恒为 `0f`（四边直角，无圆角）。
 */
@Immutable
internal data class PaperGeometry(
    val outer: Rect,
    val photo: Rect,
    val outerRadiusPx: Float,
    val innerRadiusPx: Float,
    val insetSidePx: Int,
    val insetTopPx: Int,
    val insetBottomPx: Int
) {
    val insetPx: Int get() = insetSidePx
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
data class DeckViewerSource(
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
 * 根据舞台实际可用约束一次性计算直角实体相片纸外框与内照片区几何。
 * 空间受限时按短边比例同步压缩上/左/右白边与底部下巴，再整体收窄照片，杜绝负尺寸与硬拉伸。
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
    val defaultSidePx = (DEFAULT_PAPER_SIDE_INSET_DP * safeD).roundToInt().coerceAtLeast(0)
    val maxSideByShort = floor(minSide * MAX_PAPER_INSET_FRACTION).toInt().coerceAtLeast(0)
    val maxSafeSide = ((safeW - 1) / 2).coerceAtLeast(0)
    val insetSidePx = minOf(defaultSidePx, maxSideByShort, maxSafeSide).coerceAtLeast(0)
    val insetTopPx = insetSidePx.coerceAtMost(((safeH - 1) / 2).coerceAtLeast(0))

    val insetScale = if (defaultSidePx > 0) {
        (insetSidePx.toFloat() / defaultSidePx.toFloat()).coerceIn(0f, 1f)
    } else {
        1f
    }
    val defaultBottomPx = (DEFAULT_PAPER_BOTTOM_INSET_DP * safeD * insetScale).roundToInt().coerceAtLeast(0)
    val maxBottomByShort = floor(minSide * MAX_PAPER_BOTTOM_INSET_FRACTION).toInt().coerceAtLeast(insetTopPx)
    val maxSafeBottom = (safeH - insetTopPx - 1).coerceAtLeast(0)
    val insetBottomPx = minOf(defaultBottomPx, maxBottomByShort, maxSafeBottom)
        .coerceAtLeast(insetTopPx.coerceAtMost(maxSafeBottom))

    val availInnerW = (safeW - insetSidePx * 2).coerceAtLeast(1)
    val availInnerH = (safeH - insetTopPx - insetBottomPx).coerceAtLeast(1)
    val idealW = minOf(availInnerW.toFloat(), availInnerH.toFloat() * clampedRatio)
    val idealH = idealW / clampedRatio
    val photoW = idealW.roundToInt().coerceIn(1, availInnerW)
    val photoH = idealH.roundToInt().coerceIn(1, availInnerH)
    val outerW = photoW + insetSidePx * 2
    val outerH = photoH + insetTopPx + insetBottomPx

    val outerLeft = ((safeW - outerW) / 2).toFloat()
    val outerTop = ((safeH - outerH) / 2).toFloat()
    val outer = Rect(
        left = outerLeft,
        top = outerTop,
        right = outerLeft + outerW,
        bottom = outerTop + outerH
    )
    val photo = Rect(
        left = outerLeft + insetSidePx,
        top = outerTop + insetTopPx,
        right = outerLeft + insetSidePx + photoW,
        bottom = outerTop + insetTopPx + photoH
    )

    return PaperGeometry(
        outer = outer,
        photo = photo,
        outerRadiusPx = 0f,
        innerRadiusPx = 0f,
        insetSidePx = insetSidePx,
        insetTopPx = insetTopPx,
        insetBottomPx = insetBottomPx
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
