package com.lumina.cleaner.ui.deck

import androidx.compose.ui.graphics.Color
import com.lumina.cleaner.ui.viewer.PhotoTransform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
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
    fun measurePaper_matchesSquareCornerPolaroidDimensions() {
        val density = 3.25f
        val ratios = listOf(9f / 32f, 9f / 17f, 9f / 16f, 3f / 4f, 1f, 4f / 3f, 16f / 9f, 17f / 9f, 32f / 9f)
        for (ratio in ratios) {
            val g = measurePaper(maxWidthPx = 1068, maxHeightPx = 2100, ratio = ratio, density = density)
            assertEquals(33, g.insetSidePx)
            assertEquals(33, g.insetTopPx)
            assertEquals(117, g.insetBottomPx)
            assertEquals(1068, g.outerWidthPx)
            assertEquals(1002, g.photoWidthPx)
            // 四边直角（0dp 圆角）
            assertEquals(0f, g.outerRadiusPx, 0.0001f)
            assertEquals(0f, g.innerRadiusPx, 0.0001f)
            assertTrue(g.outer.left >= 0f && g.outer.top >= 0f)
            assertTrue(g.outer.right <= 1068f && g.outer.bottom <= 2100f)
            // 水平居中，底部相纸下巴明显宽于顶部
            assertEquals(g.outer.center.x, g.photo.center.x, 0.01f)
            assertEquals(g.insetTopPx.toFloat(), g.photo.top - g.outer.top, 0.01f)
            assertEquals(g.insetBottomPx.toFloat(), g.outer.bottom - g.photo.bottom, 0.01f)
            assertTrue(g.insetBottomPx > g.insetTopPx * 3)
        }

        val tall = measurePaper(1068, 2100, 9f / 16f, density)
        assertEquals(1781f, tall.photoHeightPx.toFloat(), 1f)
        val wide = measurePaper(1068, 2100, 16f / 9f, density)
        assertEquals(564f, wide.photoHeightPx.toFloat(), 1f)
    }

    @Test
    fun measurePaper_shrinksInsetsSafelyInCompactAndConstrainedContainers() {
        val heightLimited = measurePaper(1068, 1200, 9f / 16f, 3.25f)
        assertTrue(heightLimited.outerHeightPx <= 1200)
        assertTrue(heightLimited.outerWidthPx < 1068)
        assertEquals(0f, heightLimited.outerRadiusPx, 0.0001f)
        assertEquals(0f, heightLimited.innerRadiusPx, 0.0001f)
        assertEquals(9f / 16f, heightLimited.photoWidthPx.toFloat() / heightLimited.photoHeightPx.toFloat(), 0.01f)

        // 紧凑练习卡：短边按 4.5% 压缩侧边、按 16% 压缩底部下巴并维持直角
        val compact = measurePaper(180, 236, 3f / 4f, 3f)
        assertTrue(compact.insetSidePx in 1..8)
        assertTrue(compact.insetBottomPx > compact.insetSidePx)
        assertEquals(0f, compact.outerRadiusPx, 0.0001f)
        assertEquals(0f, compact.innerRadiusPx, 0.0001f)

        for ((w, h) in listOf(20 to 20, 4 to 4, 1 to 1, 0 to -10)) {
            val tiny = measurePaper(w, h, 32f / 9f, 3f)
            assertTrue(tiny.photoWidthPx >= 1)
            assertTrue(tiny.photoHeightPx >= 1)
            assertTrue(tiny.outerWidthPx >= tiny.photoWidthPx)
            assertTrue(tiny.outerHeightPx >= tiny.photoHeightPx)
            assertEquals(0f, tiny.outerRadiusPx, 0.0001f)
            assertEquals(0f, tiny.innerRadiusPx, 0.0001f)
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

                val srcX = (localX - crop.offsetX) / crop.scale
                val srcY = (localY - crop.offsetY) / crop.scale
                assertEquals(srcX, focus.x * sw, 1f)
                assertEquals(srcY, focus.y * sh, 1f)

                val target = PhotoTransform.zoomedAtImageFocus(focus.x, focus.y, ratio, vw, vh)
                val pixelX = (vw - fitW) * 0.5f + focus.x * fitW
                val pixelY = (vh - fitH) * 0.5f + focus.y * fitH
                assertTrue(abs(((pixelX - vw * 0.5f) * target.scale + target.x + vw * 0.5f) - pixelX) <= 1f)
                assertTrue(abs(((pixelY - vh * 0.5f) * target.scale + target.y + vh * 0.5f) - pixelY) <= 1f)
            }

            // 双击外纸边（含加宽底部拍立得下巴）必须夹紧至内图边缘点
            val clampedNeg = mapInnerPointToImageFocus(-20f, -15f, ratio, geom.photo.width, geom.photo.height)
            val edgeTL = mapInnerPointToImageFocus(0f, 0f, ratio, geom.photo.width, geom.photo.height)
            assertEquals(edgeTL.x, clampedNeg.x, 1e-5f)
            assertEquals(edgeTL.y, clampedNeg.y, 1e-5f)
            val clampedPos = mapInnerPointToImageFocus(
                geom.photo.width + 20f,
                geom.photo.height + 100f,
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
    fun colorsAndViewerPaperFade_reflectPhysicalPhotoPaperTokens() {
        val light = deckPhotoPaperColors(isDark = false)
        assertEquals(Color(0xFFFCFBF8), light.surface)
        assertEquals(Color(0xFFEA4335), light.trashHighlight)

        val dark = deckPhotoPaperColors(isDark = true)
        assertEquals(Color(0xFFE6E4DC), dark.surface)
        assertEquals(Color(0xFFEA4335), dark.trashHighlight)

        assertEquals(1f, stagePaperAlphaForViewerProgress(0f), 1e-5f)
        assertEquals(0.5f, stagePaperAlphaForViewerProgress(0.125f), 1e-5f)
        assertEquals(0f, stagePaperAlphaForViewerProgress(0.25f), 1e-5f)
        assertEquals(0f, stagePaperAlphaForViewerProgress(1f), 1e-5f)
    }

    @Test
    fun scatterPose_alternatesSidesAndHandsOffWithZeroJump() {
        val p1 = DeckDepthModel.scatterPoseFor(photoId = 1001L, batchRank = 1)
        val p2 = DeckDepthModel.scatterPoseFor(photoId = 1002L, batchRank = 2)
        val p3 = DeckDepthModel.scatterPoseFor(photoId = 1003L, batchRank = 3)

        // 奇数位向右偏转、偶数位向左偏转，确保后排两张卡左右错开探头
        assertTrue(p1.rotationZ > 0f && p1.offsetXDp > 0f)
        assertTrue(p2.rotationZ < 0f && p2.offsetXDp < 0f)
        assertTrue(p3.rotationZ > 0f && p3.offsetXDp > 0f)
        assertNotEquals(p1.rotationZ, p3.rotationZ)

        // 层级权重交接严格零跳变
        assertEquals(0f, DeckDepthModel.secondLayerScatterWeight(1f), 1e-5f)
        assertEquals(
            DeckDepthModel.secondLayerScatterWeight(0f),
            DeckDepthModel.thirdLayerScatterWeight(1f),
            1e-5f
        )
        assertEquals(
            DeckDepthModel.thirdLayerScatterWeight(0f),
            DeckDepthModel.fourthLayerScatterWeight(1f),
            1e-5f
        )

        // 右滑回看落点与第二层散排姿态严格重合
        val start = DeckReturnModel.capture(120f, 10f, 0f, 300f, 0f, 150f)
        val landed = DeckReturnModel.currentCard(1f, start, density = 3f, targetScatter = p1)
        val secondRest = DeckDepthModel.interpolateSecondLayer(0f)
        assertEquals(p1.offsetXDp * 3f, landed.x, 1e-3f)
        assertEquals((secondRest.offsetYDp + p1.offsetYDp) * 3f, landed.y, 1e-3f)
        assertEquals(p1.rotationZ, landed.rotation, 1e-4f)
        assertEquals(
            DeckDepthModel.THIRD_LAYER_SCATTER_WEIGHT,
            DeckReturnModel.nextLayerScatterWeight(1f, 0.3f),
            1e-5f
        )
    }
}
