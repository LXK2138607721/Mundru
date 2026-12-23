package com.lumina.cleaner.ui.deck

import androidx.compose.ui.graphics.Color
import com.lumina.cleaner.ui.viewer.PhotoTransform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PhotoPaperGeometryTest {

    @Test
    fun clampedPaperPhotoRatio_clampsExtremeAndSanitizesInvalidValues() {
        assertEquals(9f / 16f, clampedPaperPhotoRatio(9f / 32f), 1e-5f)
        assertEquals(9f / 16f, clampedPaperPhotoRatio(9f / 17f), 1e-5f)
        assertEquals(9f / 16f, clampedPaperPhotoRatio(9f / 16f), 1e-5f)
        assertEquals(3f / 4f, clampedPaperPhotoRatio(3f / 4f), 1e-5f)
        assertEquals(1f, clampedPaperPhotoRatio(1f), 1e-5f)
        assertEquals(4f / 3f, clampedPaperPhotoRatio(4f / 3f), 1e-5f)
        assertEquals(16f / 9f, clampedPaperPhotoRatio(16f / 9f), 1e-5f)
        assertEquals(16f / 9f, clampedPaperPhotoRatio(17f / 9f), 1e-5f)
        assertEquals(16f / 9f, clampedPaperPhotoRatio(32f / 9f), 1e-5f)

        assertEquals(3f / 4f, clampedPaperPhotoRatio(0f), 1e-5f)
        assertEquals(3f / 4f, clampedPaperPhotoRatio(-1.5f), 1e-5f)
        assertEquals(3f / 4f, clampedPaperPhotoRatio(Float.NaN), 1e-5f)
        assertEquals(3f / 4f, clampedPaperPhotoRatio(Float.POSITIVE_INFINITY), 1e-5f)
    }

    @Test
    fun measurePaper_matchesReferenceDeviceDimensionsAndRadii() {
        val density = 3.25f
        val ratios = listOf(9f / 32f, 9f / 17f, 9f / 16f, 3f / 4f, 1f, 4f / 3f, 16f / 9f, 17f / 9f, 32f / 9f)
        for (ratio in ratios) {
            val g = measurePaper(maxWidthPx = 1068, maxHeightPx = 2100, ratio = ratio, density = density)
            assertEquals(26, g.insetPx)
            assertEquals(1068, g.outerWidthPx)
            assertEquals(1016, g.photoWidthPx)
            assertEquals(78f, g.outerRadiusPx, 0.01f)
            assertEquals(52f, g.innerRadiusPx, 0.01f)
            assertEquals(g.insetPx.toFloat(), g.outerRadiusPx - g.innerRadiusPx, 0.01f)
            assertTrue(g.outer.left >= 0f && g.outer.top >= 0f)
            assertTrue(g.outer.right <= 1068f && g.outer.bottom <= 2100f)
            assertEquals(g.outer.center.x, g.photo.center.x, 0.01f)
            assertEquals(g.outer.center.y, g.photo.center.y, 0.01f)
        }

        val tall = measurePaper(1068, 2100, 9f / 16f, density)
        assertEquals(1806f, tall.photoHeightPx.toFloat(), 1f)
        val wide = measurePaper(1068, 2100, 16f / 9f, density)
        assertEquals(572f, wide.photoHeightPx.toFloat(), 1f)
    }

    @Test
    fun measurePaper_shrinksInsetAndRadiiSafelyInCompactAndConstrainedContainers() {
        // 高度受限的竖图：自动收窄整体尺寸保持比例，仍居中且不越界
        val heightLimited = measurePaper(1068, 1200, 9f / 16f, 3.25f)
        assertTrue(heightLimited.outerHeightPx <= 1200)
        assertTrue(heightLimited.outerWidthPx < 1068)
        assertEquals(heightLimited.insetPx.toFloat(), heightLimited.outerRadiusPx - heightLimited.innerRadiusPx, 0.01f)
        assertEquals(9f / 16f, heightLimited.photoWidthPx.toFloat() / heightLimited.photoHeightPx.toFloat(), 0.01f)

        // 紧凑练习卡：默认 8dp = 24px > 180*0.04=7.2px，应压缩至 <= 7px 并等比缩放圆角
        val compact = measurePaper(180, 236, 3f / 4f, 3f)
        assertTrue(compact.insetPx in 1..7)
        assertEquals(compact.insetPx.toFloat(), compact.outerRadiusPx - compact.innerRadiusPx, 0.01f)
        assertTrue(compact.outerRadiusPx < 72f)

        // 极小窗口无负尺寸、无崩溃
        for ((w, h) in listOf(20 to 20, 4 to 4, 1 to 1, 0 to -10)) {
            val tiny = measurePaper(w, h, 32f / 9f, 3f)
            assertTrue(tiny.photoWidthPx >= 1)
            assertTrue(tiny.photoHeightPx >= 1)
            assertTrue(tiny.outerWidthPx >= tiny.photoWidthPx)
            assertTrue(tiny.outerHeightPx >= tiny.photoHeightPx)
            assertEquals(tiny.insetPx.toFloat(), tiny.outerRadiusPx - tiny.innerRadiusPx, 0.01f)
        }
    }

    @Test
    fun centerCropAndInnerPointFocus_roundTripWithinOnePixel() {
        val vw = 1224
        val vh = 2664
        val ratios = listOf(9f / 32f, 9f / 17f, 9f / 16f, 3f / 4f, 1f, 4f / 3f, 16f / 9f, 17f / 9f, 32f / 9f)
        val fivePoints = listOf(
            0f to 0f,
            1f to 0f,
            0f to 1f,
            1f to 1f,
            0.5f to 0.5f
        )

        for (ratio in ratios) {
            val geom = measurePaper(1068, 2100, ratio, 3.25f)
            val sw = 1000f
            val sh = sw / ratio
            val crop = computeCenterCropMapping(sw, sh, geom.photo.width, geom.photo.height)
            assertTrue(crop.scale > 0f && crop.scale.isFinite())

            val fitW = minOf(vw.toFloat(), vh * ratio)
            val fitH = fitW / ratio
            for ((fx, fy) in fivePoints) {
                val localX = fx * geom.photo.width
                val localY = fy * geom.photo.height
                val focus = mapInnerPointToImageFocus(localX, localY, ratio, geom.photo.width, geom.photo.height)

                // 与居中 Crop 数学公式对齐检查（误差 <= 1px）
                val srcX = (localX - crop.offsetX) / crop.scale
                val srcY = (localY - crop.offsetY) / crop.scale
                assertEquals(srcX, focus.x * sw, 1f)
                assertEquals(srcY, focus.y * sh, 1f)

                // 在全屏 Fit 查看器放大 2.5x 时对应像素保持不动
                val target = PhotoTransform.zoomedAtImageFocus(focus.x, focus.y, ratio, vw, vh)
                val pixelX = (vw - fitW) * 0.5f + focus.x * fitW
                val pixelY = (vh - fitH) * 0.5f + focus.y * fitH
                assertTrue(abs(((pixelX - vw * 0.5f) * target.scale + target.x + vw * 0.5f) - pixelX) <= 1f)
                assertTrue(abs(((pixelY - vh * 0.5f) * target.scale + target.y + vh * 0.5f) - pixelY) <= 1f)
            }

            // 双击外纸边（负值或超过内框）必须夹紧至内图边缘点
            val clampedNeg = mapInnerPointToImageFocus(-20f, -15f, ratio, geom.photo.width, geom.photo.height)
            val edgeTL = mapInnerPointToImageFocus(0f, 0f, ratio, geom.photo.width, geom.photo.height)
            assertEquals(edgeTL.x, clampedNeg.x, 1e-5f)
            assertEquals(edgeTL.y, clampedNeg.y, 1e-5f)
            val clampedPos = mapInnerPointToImageFocus(
                geom.photo.width + 20f,
                geom.photo.height + 15f,
                ratio,
                geom.photo.width,
                geom.photo.height
            )
            val edgeBR = mapInnerPointToImageFocus(
                geom.photo.width,
                geom.photo.height,
                ratio,
                geom.photo.width,
                geom.photo.height
            )
            assertEquals(edgeBR.x, clampedPos.x, 1e-5f)
            assertEquals(edgeBR.y, clampedPos.y, 1e-5f)
        }
    }

    @Test
    fun colorsAndViewerPaperFade_matchPlanTokens() {
        val light = deckPhotoPaperColors(isDark = false)
        assertEquals(Color(0xFFFCFBF8), light.surface)
        assertEquals(Color(0x240F1720), light.outerBorder)
        assertEquals(Color(0x290F1720), light.innerMatBorder)
        assertEquals(Color(0xFFEA4335), light.trashHighlight)

        val dark = deckPhotoPaperColors(isDark = true)
        assertEquals(Color(0xFF303236), dark.surface)
        assertEquals(Color(0x36FFFFFF), dark.outerBorder)
        assertEquals(Color(0x4D0B0C0F), dark.innerMatBorder)
        assertEquals(Color(0xFFEA4335), dark.trashHighlight)

        assertEquals(1f, stagePaperAlphaForViewerProgress(0f), 1e-5f)
        assertEquals(0.5f, stagePaperAlphaForViewerProgress(0.125f), 1e-5f)
        assertEquals(0f, stagePaperAlphaForViewerProgress(0.25f), 1e-5f)
        assertEquals(0f, stagePaperAlphaForViewerProgress(1f), 1e-5f)
    }
}
