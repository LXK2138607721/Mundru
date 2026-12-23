package com.lumina.cleaner.ui.deck

import androidx.compose.runtime.Immutable
import com.lumina.cleaner.core.model.PhotoItem
import com.lumina.cleaner.ui.glass.DeckRenderPolicy
import com.lumina.cleaner.ui.glass.MotionStyle
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

internal enum class CurlFallbackReason {
    NONE,
    LOW_POWER_POLICY,
    SPECIAL_MEDIA,
    NO_BITMAP,
    KEY_MISMATCH,
    HDR_GAINMAP,
    INVALID_STATE,
    SOFTWARE_CANVAS_UNSUPPORTED
}

@Immutable
internal data class CurlInput(
    val hasBitmap: Boolean,
    val bitmapWidth: Int,
    val bitmapHeight: Int,
    val isBitmapRecycled: Boolean = false,
    val isAnimatedDrawable: Boolean = false,
    val isCanvasHardwareAccelerated: Boolean = true,
    val isHardwareBitmap: Boolean = false,
    val isHardwareMeshAllowed: Boolean = true,
    val bitmapMatchesCacheKey: Boolean = true,
    val isHdrBitmap: Boolean = false,
    val isViewing: Boolean = false,
    val isVortexActive: Boolean = false,
    val isTrashArcActive: Boolean = false,
    val isReturning: Boolean = false,
    val isUpOrDownActive: Boolean = false
)

@Immutable
internal data class PaperCurlReleaseState(
    val startAmount: Float,
    val startX: Float,
    val startY: Float,
    val startRotationZ: Float,
    val targetX: Float,
    val vx: Float,
    val vy: Float,
    val density: Float
)

@Immutable
internal data class CurlMeshSpec(
    val meshW: Int,
    val meshH: Int
) {
    val vertexCount: Int get() = (meshW + 1) * (meshH + 1)
}

/**
 * 左滑右侧双角弯折纯数学模型 (PaperCurlModel)
 *
 * 物理语义：
 * - 仅响应左滑，主体向左运动时，右缘右上、右下两角滞后向右并略向内收，左缘与右缘中点保持绝对稳定；
 * - 同一变形函数同时驱动位图网格顶点、外纸轮廓、内照片裁剪、压边、柔和投影、根部自阴影与窄高光，
 *   从数学上根除“图弯框直”或接缝撕裂；
 * - 无风线、无粒子、无布料波动；a = 0 时严格恒等回到平面相片纸。
 */
internal object PaperCurlModel {

    const val BASE_MESH_DIVISIONS = 10
    const val MAX_MESH_DIVISIONS = 32
    const val DRAG_MAX_CURL = 0.72f
    const val EXIT_BASE_PEAK = 0.76f
    const val EXIT_SPEED_BONUS = 0.24f
    const val EXIT_SPEED_REF_DP = 1800f
    const val CURL_MAX_DX_FRACTION = 0.042f
    const val CURL_MAX_DX_DP = 16f
    const val CURL_MAX_DY_FRACTION = 0.055f
    const val CURL_MAX_DY_DP = 18f
    const val HORIZONTAL_START_U = 0.62f
    const val VERTICAL_START_K = 0.40f
    const val SELF_SHADOW_WIDTH_FRACTION = 0.08f
    const val SELF_SHADOW_MAX_ALPHA = 0.07f
    const val EDGE_HIGHLIGHT_MAX_ALPHA = 0.05f
    const val ACTIVE_EPSILON = 0.002f

    private fun safeFinite(v: Float, fallback: Float = 0f): Float =
        if (v.isFinite()) v else fallback

    private fun safeDensity(density: Float): Float =
        if (density.isFinite() && density > 0f) density else 1f

    fun curlFallbackReason(
        photo: PhotoItem,
        drawing: CurlInput,
        policy: DeckRenderPolicy
    ): CurlFallbackReason {
        if (!policy.allowCurl || policy.style != MotionStyle.NORMAL) {
            return CurlFallbackReason.LOW_POWER_POLICY
        }
        if (drawing.isViewing || drawing.isVortexActive || drawing.isTrashArcActive ||
            drawing.isReturning || drawing.isUpOrDownActive
        ) {
            return CurlFallbackReason.INVALID_STATE
        }
        val isGif = photo.displayName.endsWith(".gif", ignoreCase = true)
        if (photo.isLivePhoto || photo.isHdr || isGif || drawing.isAnimatedDrawable || !photo.canReuseDeckBitmap()) {
            return CurlFallbackReason.SPECIAL_MEDIA
        }
        if (drawing.isHdrBitmap) {
            return CurlFallbackReason.HDR_GAINMAP
        }
        if (!drawing.hasBitmap || drawing.isBitmapRecycled || drawing.bitmapWidth <= 0 || drawing.bitmapHeight <= 0) {
            return CurlFallbackReason.NO_BITMAP
        }
        if (!drawing.bitmapMatchesCacheKey) {
            return CurlFallbackReason.KEY_MISMATCH
        }
        if (drawing.isHardwareBitmap && (!drawing.isCanvasHardwareAccelerated || !drawing.isHardwareMeshAllowed)) {
            return CurlFallbackReason.SOFTWARE_CANVAS_UNSUPPORTED
        }
        return CurlFallbackReason.NONE
    }

    fun canCurl(
        photo: PhotoItem,
        drawing: CurlInput,
        policy: DeckRenderPolicy
    ): Boolean = curlFallbackReason(photo, drawing, policy) == CurlFallbackReason.NONE

    /** 左滑方向权重：仅 dx < 0 时生效，上滑拉力或下拉接管时平滑收回至 0 */
    fun dragDirectionWeight(dx: Float, dy: Float, verticalTrashPull: Float = 0f): Float {
        if (!dx.isFinite() || !dy.isFinite() || dx >= 0f) return 0f
        val ratio = abs(dx) / maxOf(abs(dy), 1f)
        val baseWeight = DeckTrashArcModel.smoothRange(0.60f, 1.10f, ratio)
        val trashVeto = 1f - DeckTrashArcModel.smoothRange(0f, 0.25f, safeFinite(verticalTrashPull))
        return (baseWeight * trashVeto).coerceIn(0f, 1f)
    }

    /** 拖拽阶段折角强度 a ∈ [0, 0.72] */
    fun dragCurl(leftDisplacementPx: Float, cardWidthPx: Float, directionWeight: Float): Float {
        if (!leftDisplacementPx.isFinite() || !cardWidthPx.isFinite() || cardWidthPx <= 0f || leftDisplacementPx <= 0f) {
            return 0f
        }
        val dw = if (directionWeight.isFinite()) directionWeight.coerceIn(0f, 1f) else 0f
        if (dw <= 0f) return 0f
        val p = (leftDisplacementPx / cardWidthPx).coerceIn(0f, 1f)
        return (DRAG_MAX_CURL * DeckTrashArcModel.smoothRange(0.02f, 0.42f, p) * dw).coerceIn(0f, DRAG_MAX_CURL)
    }

    /**
     * 左滑提交及续飞阶段折角强度：
     * u=0 时精确等于 a0；前 40% 抬升至 peak = max(a0, 0.76 + 0.24*sat(-vxD/1800))，后 30% 柔和回落 25%。
     */
    fun exitCurl(start: Float, releaseSpeedDp: Float, progress: Float): Float {
        val a0 = safeFinite(start).coerceIn(0f, 1f)
        val u = safeFinite(progress).coerceIn(0f, 1f)
        val speedDp = safeFinite(releaseSpeedDp).coerceAtLeast(0f)
        val peak = maxOf(a0, EXIT_BASE_PEAK + EXIT_SPEED_BONUS * (speedDp / EXIT_SPEED_REF_DP).coerceIn(0f, 1f))
        val rise = DeckTrashArcModel.smoothRange(0f, 0.40f, u)
        val taper = 1f - 0.25f * DeckTrashArcModel.smoothRange(0.70f, 1f, u)
        val base = a0 + (peak - a0) * rise
        return (base * taper).coerceIn(0f, 1f)
    }

    /** 释放后的归一化离场进度 u ∈ [0, 1]（绝不在续飞接力时重置为 0） */
    fun exitProgress(currentX: Float, release: PaperCurlReleaseState): Float {
        val span = release.startX - release.targetX
        if (!span.isFinite() || span <= 1f) return 1f
        return ((release.startX - safeFinite(currentX, release.startX)) / span).coerceIn(0f, 1f)
    }

    /** 根据当前左滑 X 连续计算释放态的折角强度 */
    fun exitCurlAtX(currentX: Float, release: PaperCurlReleaseState): Float {
        val d = safeDensity(release.density)
        val speedDp = (-safeFinite(release.vx)).coerceAtLeast(0f) / d
        val u = exitProgress(currentX, release)
        return exitCurl(release.startAmount, speedDp, u)
    }

    /** 单点同源相纸变形：仅弯曲右侧上下两角，左缘与右缘中点严格不动 */
    fun deformPaperLocal(
        x: Float,
        y: Float,
        width: Float,
        height: Float,
        amount: Float,
        density: Float,
        out: FloatArray,
        outIndex: Int
    ) {
        val a = safeFinite(amount).coerceIn(0f, 1f)
        if (a <= 0f || !width.isFinite() || !height.isFinite() || width <= 0f || height <= 0f) {
            out[outIndex] = x
            out[outIndex + 1] = y
            return
        }
        val u = (x / width).coerceIn(0f, 1f)
        val v = (y / height).coerceIn(0f, 1f)
        val h = DeckTrashArcModel.smoothRange(HORIZONTAL_START_U, 1f, u)
        val k = DeckTrashArcModel.smoothRange(VERTICAL_START_K, 1f, abs(2f * v - 1f))
        val f = a * h * k
        if (f <= 0f) {
            out[outIndex] = x
            out[outIndex + 1] = y
            return
        }
        val d = safeDensity(density)
        val maxDx = minOf(CURL_MAX_DX_FRACTION * width, CURL_MAX_DX_DP * d)
        val maxDy = minOf(CURL_MAX_DY_FRACTION * height, CURL_MAX_DY_DP * d)
        out[outIndex] = x + maxDx * f
        out[outIndex + 1] = y - (2f * v - 1f) * maxDy * f
    }

    /** 极端长/宽图裁切后若可见比例偏小，按轴加密网格（基准 10，上限 32） */
    fun computeMeshSpec(
        photoWidth: Float,
        photoHeight: Float,
        sourceWidth: Int,
        sourceHeight: Int
    ): CurlMeshSpec {
        if (sourceWidth <= 0 || sourceHeight <= 0 || photoWidth <= 0f || photoHeight <= 0f) {
            return CurlMeshSpec(BASE_MESH_DIVISIONS, BASE_MESH_DIVISIONS)
        }
        val crop = computeCenterCropMapping(
            sourceWidth = sourceWidth.toFloat(),
            sourceHeight = sourceHeight.toFloat(),
            targetWidth = photoWidth,
            targetHeight = photoHeight
        )
        val visFracX = (photoWidth / (crop.scale * sourceWidth)).coerceIn(0.05f, 1f)
        val visFracY = (photoHeight / (crop.scale * sourceHeight)).coerceIn(0.05f, 1f)
        val meshW = ceil(BASE_MESH_DIVISIONS / visFracX).toInt().coerceIn(BASE_MESH_DIVISIONS, MAX_MESH_DIVISIONS)
        val meshH = ceil(BASE_MESH_DIVISIONS / visFracY).toInt().coerceIn(BASE_MESH_DIVISIONS, MAX_MESH_DIVISIONS)
        return CurlMeshSpec(meshW = meshW, meshH = meshH)
    }

    /**
     * 填充 drawBitmapMesh 所需的顶点数组与顶点自阴影色彩数组。
     * 注意：不对源图越界坐标做提前夹紧，仅在变形权重内部夹紧 u/v，避免边缘三角形坍缩撕裂。
     */
    fun fillPaperMesh(
        geometry: PaperGeometry,
        sourceWidth: Int,
        sourceHeight: Int,
        amount: Float,
        vertices: FloatArray,
        colors: IntArray,
        density: Float = 1f,
        meshSpec: CurlMeshSpec = CurlMeshSpec(BASE_MESH_DIVISIONS, BASE_MESH_DIVISIONS)
    ) {
        val outerW = geometry.outer.width.coerceAtLeast(1f)
        val outerH = geometry.outer.height.coerceAtLeast(1f)
        val photoLocal = geometry.photoLocalRect
        val crop = computeCenterCropMapping(
            sourceWidth = sourceWidth.coerceAtLeast(1).toFloat(),
            sourceHeight = sourceHeight.coerceAtLeast(1).toFloat(),
            targetWidth = photoLocal.width.coerceAtLeast(1f),
            targetHeight = photoLocal.height.coerceAtLeast(1f)
        )
        val meshW = meshSpec.meshW.coerceIn(1, MAX_MESH_DIVISIONS)
        val meshH = meshSpec.meshH.coerceIn(1, MAX_MESH_DIVISIONS)
        val a = safeFinite(amount).coerceIn(0f, 1f)
        val curlSpan = (1f - HORIZONTAL_START_U).coerceAtLeast(0.01f)

        var idx = 0
        for (iy in 0..meshH) {
            val sy = (iy.toFloat() / meshH) * sourceHeight
            val oy = photoLocal.top + crop.offsetY + sy * crop.scale
            val vClamped = (oy / outerH).coerceIn(0f, 1f)
            val k = DeckTrashArcModel.smoothRange(VERTICAL_START_K, 1f, abs(2f * vClamped - 1f))
            for (ix in 0..meshW) {
                val sx = (ix.toFloat() / meshW) * sourceWidth
                val ox = photoLocal.left + crop.offsetX + sx * crop.scale
                deformPaperLocal(ox, oy, outerW, outerH, a, density, vertices, idx * 2)

                val shadeColor = if (a <= ACTIVE_EPSILON) {
                    0xFFFFFFFF.toInt()
                } else {
                    val uClamped = (ox / outerW).coerceIn(0f, 1f)
                    val rootT = ((uClamped - HORIZONTAL_START_U) / curlSpan).coerceIn(0f, 1f)
                    val rootBand = 4f * rootT * (1f - rootT)
                    val darken = (SELF_SHADOW_MAX_ALPHA * a * k * rootBand).coerceIn(0f, 0.12f)
                    val ch = ((1f - darken) * 255f).roundToInt().coerceIn(0, 255)
                    (0xFF shl 24) or (ch shl 16) or (ch shl 8) or ch
                }
                colors[idx] = shadeColor
                idx++
            }
        }
    }

    /**
     * 预计算圆角矩形经同一 deformPaperLocal 变形后的闭合折线顶点，
     * 供外纸轮廓、内图裁剪、压边、外框细线、投影与高光复用（零每帧 Path/List 分配）。
     * @return 写入的顶点数量（坐标占 count * 2 个 Float）
     */
    fun fillDeformedRoundRectPoints(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        radius: Float,
        outerW: Float,
        outerH: Float,
        amount: Float,
        density: Float,
        outPoints: FloatArray,
        cornerSegments: Int = 8,
        edgeSegments: Int = 10
    ): Int {
        val r = radius.coerceIn(0f, minOf(right - left, bottom - top) * 0.5f)
        val cSeg = cornerSegments.coerceIn(2, 16)
        val eSeg = edgeSegments.coerceIn(2, 24)
        var pt = 0

        fun emit(x: Float, y: Float) {
            if ((pt + 1) * 2 > outPoints.size) return
            deformPaperLocal(x, y, outerW, outerH, amount, density, outPoints, pt * 2)
            pt++
        }

        fun emitLine(x0: Float, y0: Float, x1: Float, y1: Float) {
            for (i in 1..eSeg) {
                val t = i.toFloat() / eSeg
                emit(x0 + (x1 - x0) * t, y0 + (y1 - y0) * t)
            }
        }

        fun emitArc(cx: Float, cy: Float, startDeg: Double, sweepDeg: Double) {
            for (i in 1..cSeg) {
                val rad = (startDeg + sweepDeg * i / cSeg) * (PI / 180.0)
                emit(cx + (cos(rad) * r).toFloat(), cy + (sin(rad) * r).toFloat())
            }
        }

        // Start at top edge left end, sweep clockwise
        emit(left + r, top)
        emitLine(left + r, top, right - r, top)
        emitArc(right - r, top + r, -90.0, 90.0)
        emitLine(right, top + r, right, bottom - r)
        emitArc(right - r, bottom - r, 0.0, 90.0)
        emitLine(right - r, bottom, left + r, bottom)
        emitArc(left + r, bottom - r, 90.0, 90.0)
        emitLine(left, bottom - r, left, top + r)
        emitArc(left + r, top + r, 180.0, 90.0)
        return pt
    }

    /** 校验给定网格所有三角形是否保持同向有向面积（零折叠、零翻转） */
    fun hasConsistentTriangleWinding(
        vertices: FloatArray,
        meshW: Int,
        meshH: Int
    ): Boolean {
        val cols = meshW + 1
        var sign = 0
        fun cross(i0: Int, i1: Int, i2: Int): Float {
            val x0 = vertices[i0 * 2]
            val y0 = vertices[i0 * 2 + 1]
            val x1 = vertices[i1 * 2]
            val y1 = vertices[i1 * 2 + 1]
            val x2 = vertices[i2 * 2]
            val y2 = vertices[i2 * 2 + 1]
            return (x1 - x0) * (y2 - y0) - (y1 - y0) * (x2 - x0)
        }
        for (iy in 0 until meshH) {
            for (ix in 0 until meshW) {
                val tl = iy * cols + ix
                val tr = tl + 1
                val bl = tl + cols
                val br = bl + 1
                for (area in floatArrayOf(cross(tl, tr, br), cross(tl, br, bl))) {
                    if (!area.isFinite() || abs(area) <= 1e-4f) return false
                    val s = if (area > 0f) 1 else -1
                    if (sign == 0) sign = s else if (sign != s) return false
                }
            }
        }
        return sign != 0
    }
}
