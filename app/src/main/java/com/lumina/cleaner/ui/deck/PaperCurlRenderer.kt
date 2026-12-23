package com.lumina.cleaner.ui.deck

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb

/**
 * 卡片当前可用位图引用槽（仅保存非 Compose State 引用，避免 onSuccess 触发整卡重组）。
 * 位图生命周期完全归 Coil 所有，此处绝不调用 recycle() 或 copy()。
 */
internal class DeckCardBitmapSlot {
    var bitmap: Bitmap? = null
    var cacheKey: String = ""
    var isAnimated: Boolean = false

    fun update(bitmap: Bitmap?, cacheKey: String, isAnimated: Boolean) {
        this.bitmap = bitmap
        this.cacheKey = cacheKey
        this.isAnimated = isAnimated
    }

    fun clear() {
        bitmap = null
        cacheKey = ""
        isAnimated = false
    }
}

/**
 * A1 路径可复用相纸折角网格绘制器 (PaperCurlRenderer)：
 * - 复用顶点/色彩/Path 缓冲（每帧零 Bitmap/Path/List 堆分配）；
 * - 按「同源变形柔和投影 → 纸底 → 裁剪内图的 drawBitmapMesh → ~1px 纸环盖缝 → 根部自阴影与窄高光 → 内压边 → 外细线」顺序绘制；
 * - 无风线、无粒子、无额外全屏离屏缓冲。
 */
internal class PaperCurlRenderer {

    private val maxVertices = (PaperCurlModel.MAX_MESH_DIVISIONS + 1) * (PaperCurlModel.MAX_MESH_DIVISIONS + 1)
    private val vertices = FloatArray(maxVertices * 2)
    private val colors = IntArray(maxVertices)

    // 4 edges (10 segs) + 4 corners (8 segs) + start = 73 pts (< 128)
    private val outerPoints = FloatArray(256)
    private val innerPoints = FloatArray(256)
    private val coverInnerPoints = FloatArray(256)
    private val borderPoints = FloatArray(256)

    private val outerPath = Path()
    private val innerPath = Path()
    private val ringPath = Path().apply { fillType = Path.FillType.EVEN_ODD }
    private val borderPath = Path()
    private val shadowPath = Path()

    private val meshPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rootShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    private var cachedGradientWidth = -1f
    private var cachedGradientHeight = -1f
    private var cachedRootShadowShader: LinearGradient? = null
    private var cachedHighlightShader: LinearGradient? = null

    private fun buildPathFromPoints(path: Path, points: FloatArray, count: Int) {
        path.rewind()
        if (count <= 0) return
        path.moveTo(points[0], points[1])
        for (i in 1 until count) {
            path.lineTo(points[i * 2], points[i * 2 + 1])
        }
        path.close()
    }

    private fun ensureShaders(w: Float, h: Float) {
        if (w == cachedGradientWidth && h == cachedGradientHeight &&
            cachedRootShadowShader != null && cachedHighlightShader != null
        ) {
            return
        }
        cachedGradientWidth = w
        cachedGradientHeight = h
        val rootStart = w * PaperCurlModel.HORIZONTAL_START_U
        val rootMid = rootStart + w * PaperCurlModel.SELF_SHADOW_WIDTH_FRACTION * 0.5f
        val rootEnd = (rootStart + w * PaperCurlModel.SELF_SHADOW_WIDTH_FRACTION * 2.2f).coerceAtMost(w)
        cachedRootShadowShader = LinearGradient(
            rootStart, 0f, rootEnd, 0f,
            intArrayOf(0x00000000, 0xFF000000.toInt(), 0x00000000),
            floatArrayOf(0f, ((rootMid - rootStart) / (rootEnd - rootStart).coerceAtLeast(1f)).coerceIn(0.1f, 0.9f), 1f),
            Shader.TileMode.CLAMP
        )
        cachedHighlightShader = LinearGradient(
            w * 0.72f, 0f, w, 0f,
            intArrayOf(0x00FFFFFF, 0xFFFFFFFF.toInt()),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    fun draw(
        canvas: Canvas,
        bitmap: Bitmap,
        geometry: PaperGeometry,
        paperColors: PhotoPaperColors,
        amount: Float,
        density: Float,
        frameAlpha: Float,
        hideRimStroke: Boolean
    ) {
        if (bitmap.isRecycled) return
        val a = amount.coerceIn(0f, 1f)
        val fa = frameAlpha.coerceIn(0f, 1f)
        if (fa <= 0.01f) return

        val outerW = geometry.outer.width.coerceAtLeast(1f)
        val outerH = geometry.outer.height.coerceAtLeast(1f)
        val inset = geometry.insetPx.toFloat().coerceIn(0f, minOf(outerW, outerH) * 0.45f)
        val outerR = geometry.outerRadiusPx.coerceIn(0f, minOf(outerW, outerH) * 0.5f)
        val innerR = geometry.innerRadiusPx.coerceIn(0f, (minOf(outerW, outerH) - inset * 2f).coerceAtLeast(1f) * 0.5f)

        val outerCount = PaperCurlModel.fillDeformedRoundRectPoints(
            left = 0f, top = 0f, right = outerW, bottom = outerH,
            radius = outerR, outerW = outerW, outerH = outerH,
            amount = a, density = density, outPoints = outerPoints
        )
        buildPathFromPoints(outerPath, outerPoints, outerCount)

        val innerCount = PaperCurlModel.fillDeformedRoundRectPoints(
            left = inset, top = inset, right = outerW - inset, bottom = outerH - inset,
            radius = innerR, outerW = outerW, outerH = outerH,
            amount = a, density = density, outPoints = innerPoints
        )
        buildPathFromPoints(innerPath, innerPoints, innerCount)

        // ~1px inward overlap ring so anti-aliased paper edge masks bitmap mesh edge stair-stepping
        val coverInset = (inset + 0.75f).coerceAtMost(minOf(outerW, outerH) * 0.48f)
        val coverR = (innerR - 0.75f).coerceAtLeast(0f)
        val coverCount = PaperCurlModel.fillDeformedRoundRectPoints(
            left = coverInset, top = coverInset, right = outerW - coverInset, bottom = outerH - coverInset,
            radius = coverR, outerW = outerW, outerH = outerH,
            amount = a, density = density, outPoints = coverInnerPoints
        )
        ringPath.rewind()
        if (outerCount > 0) {
            ringPath.moveTo(outerPoints[0], outerPoints[1])
            for (i in 1 until outerCount) ringPath.lineTo(outerPoints[i * 2], outerPoints[i * 2 + 1])
            ringPath.close()
        }
        if (coverCount > 0) {
            ringPath.moveTo(coverInnerPoints[0], coverInnerPoints[1])
            for (i in 1 until coverCount) ringPath.lineTo(coverInnerPoints[i * 2], coverInnerPoints[i * 2 + 1])
            ringPath.close()
        }

        // 1. 同源变形柔和投影（3 层渐扩软影，零方形硬影，全 API 硬件加速）
        if (!hideRimStroke) {
            shadowPaint.style = Paint.Style.FILL
            val shiftY = 4f * density
            for (pass in 0..2) {
                val expand = (pass + 1) * 4f * density
                val passAlpha = when (pass) {
                    0 -> 0.055f
                    1 -> 0.032f
                    else -> 0.018f
                } * fa
                shadowPaint.color = ((passAlpha * 255f).toInt().coerceIn(0, 255) shl 24)
                canvas.save()
                canvas.translate(0f, shiftY + pass * 2f * density)
                val sx = (outerW + expand * 2f) / outerW
                val sy = (outerH + expand * 2f) / outerH
                canvas.scale(sx, sy, outerW * 0.5f, outerH * 0.5f)
                canvas.drawPath(outerPath, shadowPaint)
                canvas.restore()
            }
        }

        // 2. 相片纸底面
        fillPaint.color = paperColors.surface.copy(alpha = fa).toArgb()
        canvas.drawPath(outerPath, fillPaint)

        // 3. 裁剪内图区域并绘制同源变形网格
        val meshSpec = PaperCurlModel.computeMeshSpec(
            photoWidth = (outerW - inset * 2f).coerceAtLeast(1f),
            photoHeight = (outerH - inset * 2f).coerceAtLeast(1f),
            sourceWidth = bitmap.width,
            sourceHeight = bitmap.height
        )
        PaperCurlModel.fillPaperMesh(
            geometry = geometry,
            sourceWidth = bitmap.width,
            sourceHeight = bitmap.height,
            amount = a,
            vertices = vertices,
            colors = colors,
            density = density,
            meshSpec = meshSpec
        )
        meshPaint.alpha = (fa * 255f).toInt().coerceIn(0, 255)
        canvas.save()
        canvas.clipPath(innerPath)
        canvas.drawBitmapMesh(
            bitmap,
            meshSpec.meshW,
            meshSpec.meshH,
            vertices,
            0,
            colors,
            0,
            meshPaint
        )
        canvas.restore()

        // 4. 抗锯齿纸环盖缝（~0.75px）
        canvas.drawPath(ringPath, fillPaint)

        // 5. 弯折根部柔和自阴影与外缘窄高光（严格裁剪在变形相纸轮廓内）
        if (a > PaperCurlModel.ACTIVE_EPSILON) {
            ensureShaders(outerW, outerH)
            canvas.save()
            canvas.clipPath(outerPath)
            rootShadowPaint.shader = cachedRootShadowShader
            rootShadowPaint.alpha = (PaperCurlModel.SELF_SHADOW_MAX_ALPHA * a * fa * 255f).toInt().coerceIn(0, 255)
            canvas.drawRect(0f, 0f, outerW, outerH, rootShadowPaint)

            highlightPaint.shader = cachedHighlightShader
            highlightPaint.strokeWidth = 2.2f * density
            highlightPaint.alpha = (PaperCurlModel.EDGE_HIGHLIGHT_MAX_ALPHA * a * fa * 255f).toInt().coerceIn(0, 255)
            canvas.drawPath(outerPath, highlightPaint)
            canvas.restore()
        }

        // 6. 内侧压边
        strokePaint.color = paperColors.innerMatBorder.copy(alpha = paperColors.innerMatBorder.alpha * fa).toArgb()
        strokePaint.strokeWidth = maxOf(0.5f * density, 1f)
        canvas.drawPath(innerPath, strokePaint)

        // 7. 外沿细线
        if (!hideRimStroke) {
            val borderW = 0.75f * density
            val bInset = borderW * 0.5f
            val borderCount = PaperCurlModel.fillDeformedRoundRectPoints(
                left = bInset, top = bInset, right = outerW - bInset, bottom = outerH - bInset,
                radius = (outerR - bInset).coerceAtLeast(0f), outerW = outerW, outerH = outerH,
                amount = a, density = density, outPoints = borderPoints
            )
            buildPathFromPoints(borderPath, borderPoints, borderCount)
            strokePaint.color = paperColors.outerBorder.copy(alpha = paperColors.outerBorder.alpha * fa).toArgb()
            strokePaint.strokeWidth = borderW
            canvas.drawPath(borderPath, strokePaint)
        }
    }

    fun release() {
        cachedRootShadowShader = null
        cachedHighlightShader = null
        cachedGradientWidth = -1f
        cachedGradientHeight = -1f
    }
}
