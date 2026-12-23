package com.lumina.cleaner.ui.viewer

import com.lumina.cleaner.core.model.resolveDisplayDimensions
import com.lumina.cleaner.ui.deck.deckCardAspectRatio
import com.lumina.cleaner.ui.deck.measurePaper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LandscapeCardAndViewerGeometryTest {

    @Test
    fun resolveDisplayDimensions_swapsWidthAndHeightFor90And270ExifRotations() {
        // 典型 EXIF 旋转后为横图的 JPEG：像素缓冲 1080x2280 + 旋转 90° / 270° -> 实际横向显示 2280x1080
        assertEquals(2280 to 1080, resolveDisplayDimensions(1080, 2280, 90))
        assertEquals(2280 to 1080, resolveDisplayDimensions(1080, 2280, 270))
        assertEquals(2280 to 1080, resolveDisplayDimensions(1080, 2280, -90))
        assertEquals(2280 to 1080, resolveDisplayDimensions(1080, 2280, 450))

        // 0° / 180° 保持原始方向
        assertEquals(2280 to 1080, resolveDisplayDimensions(2280, 1080, 0))
        assertEquals(2280 to 1080, resolveDisplayDimensions(2280, 1080, 180))
        assertEquals(1080 to 1920, resolveDisplayDimensions(1080, 1920, 0))

        // 非法或未记录尺寸安全透传
        assertEquals(0 to 0, resolveDisplayDimensions(0, 0, 90))
        assertEquals(-1 to 100, resolveDisplayDimensions(-1, 100, 90))
    }

    @Test
    fun deckCardAspectRatio_clampsInnerPhotoTo9By16And16By9WhilePreservingNormalRatios() {
        // 超过 16:9 的宽图统一约束至 16:9，居中裁切以适配统一相片纸外框
        assertEquals(16f / 9f, deckCardAspectRatio(2280f / 1080f), 0.0001f)
        assertEquals(16f / 9f, deckCardAspectRatio(17f / 9f), 0.0001f)
        assertEquals(16f / 9f, deckCardAspectRatio(2.1f), 0.0001f)
        assertEquals(16f / 9f, deckCardAspectRatio(20f / 9f), 0.0001f)
        assertEquals(16f / 9f, deckCardAspectRatio(21f / 9f), 0.0001f)
        assertEquals(16f / 9f, deckCardAspectRatio(32f / 9f), 0.0001f)
        assertEquals(16f / 9f, deckCardAspectRatio(5.0f), 0.0001f)

        // 常规横/方/纵图保持精确比例
        assertEquals(16f / 9f, deckCardAspectRatio(16f / 9f), 0.0001f)
        assertEquals(4f / 3f, deckCardAspectRatio(4f / 3f), 0.0001f)
        assertEquals(1f, deckCardAspectRatio(1f), 0.0001f)
        assertEquals(3f / 4f, deckCardAspectRatio(3f / 4f), 0.0001f)
        assertEquals(9f / 16f, deckCardAspectRatio(9f / 16f), 0.0001f)

        // 极端超长竖图约束至 9:16
        assertEquals(9f / 16f, deckCardAspectRatio(9f / 17f), 0.0001f)
        assertEquals(9f / 16f, deckCardAspectRatio(9f / 20f), 0.0001f)
        assertEquals(9f / 16f, deckCardAspectRatio(9f / 32f), 0.0001f)

        // 异常比例回退至 3:4
        assertEquals(3f / 4f, deckCardAspectRatio(0f), 0.0001f)
        assertEquals(3f / 4f, deckCardAspectRatio(-2f), 0.0001f)
        assertEquals(3f / 4f, deckCardAspectRatio(Float.NaN), 0.0001f)
        assertEquals(3f / 4f, deckCardAspectRatio(Float.POSITIVE_INFINITY), 0.0001f)
    }

    @Test
    fun viewerTransitionGeometry_extremeRatiosShrinkContinuouslyIntoInnerPaperRectAndFitEnd() {
        val vw = 1224f
        val vh = 2664f
        val density = 3.25f

        for (ratio in listOf(9f / 32f, 9f / 17f, 17f / 9f, 32f / 9f)) {
            val paper = measurePaper(maxWidthPx = 1068, maxHeightPx = 2100, ratio = ratio, density = density)
            val innerW = paper.photo.width
            val innerH = paper.photo.height
            val innerLeft = (vw - innerW) * 0.5f
            val innerTop = 800f

            val geom = PhotoViewerTransitionGeometry.compute(
                viewportWidth = vw,
                viewportHeight = vh,
                imageAspectRatio = ratio,
                sourceLeft = innerLeft,
                sourceTop = innerTop,
                sourceWidth = innerW,
                sourceHeight = innerH,
                hasSourceBounds = true
            )

            assertTrue(geom.hasSourceBounds)
            // 退场终点 p=0：视觉裁切框精确重合内图矩形且视觉圆角还原 16dp（52px @ 3.25x）
            val (clipW0, clipH0, corner0) = PhotoViewerTransitionGeometry.localClipFrame(
                geometry = geom,
                clampedProgress = 0f,
                cornerProgress = 1f,
                currentScale = geom.startScale,
                cardCornerRadiusPx = paper.innerRadiusPx
            )
            assertEquals(innerW, clipW0 * geom.startScale, 1.0f)
            assertEquals(innerH, clipH0 * geom.startScale, 1.0f)
            assertEquals(paper.innerRadiusPx, corner0 * geom.startScale, 0.5f)

            // 展开终点 p=1：完整无裁切 Fit 原图且零圆角
            val (clipW1, clipH1, corner1) = PhotoViewerTransitionGeometry.localClipFrame(
                geometry = geom,
                clampedProgress = 1f,
                cornerProgress = 0f,
                currentScale = 1f,
                cardCornerRadiusPx = paper.innerRadiusPx
            )
            assertEquals(geom.fitWidth, clipW1, 0.01f)
            assertEquals(geom.fitHeight, clipH1, 0.01f)
            assertEquals(0f, corner1, 0.01f)
        }
    }

    @Test
    fun viewerTransitionGeometry_wideLandscapeShrinksContinuouslyIntoExactCardBounds() {
        val vw = 1224f
        val vh = 2664f
        val wideRatio = 16f / 9f
        val cardW = 1016f
        val cardH = cardW / deckCardAspectRatio(wideRatio)
        val cardLeft = (vw - cardW) * 0.5f
        val cardTop = 1220f
        val cardCornerPx = 52f // 16dp @ 3.25x

        val geom = PhotoViewerTransitionGeometry.compute(
            viewportWidth = vw,
            viewportHeight = vh,
            imageAspectRatio = wideRatio,
            sourceLeft = cardLeft,
            sourceTop = cardTop,
            sourceWidth = cardW,
            sourceHeight = cardH,
            hasSourceBounds = true
        )

        assertTrue(geom.hasSourceBounds)
        assertEquals(vw, geom.fitWidth, 0.01f)
        assertEquals(vw / wideRatio, geom.fitHeight, 0.01f)
        assertEquals(cardW / vw, geom.startScale, 0.001f)
        assertEquals(0f, geom.startX, 0.01f)
        assertEquals((cardTop + cardH * 0.5f) - vh * 0.5f, geom.startY, 0.01f)

        // 退场终点 p=0：视觉缩放后裁切矩形与源内图宽高像素级重合，视觉圆角精确还原 16dp
        val (clipW0, clipH0, corner0) = PhotoViewerTransitionGeometry.localClipFrame(
            geometry = geom,
            clampedProgress = 0f,
            cornerProgress = 1f,
            currentScale = geom.startScale,
            cardCornerRadiusPx = cardCornerPx
        )
        assertEquals(cardW, clipW0 * geom.startScale, 0.5f)
        assertEquals(cardH, clipH0 * geom.startScale, 0.5f)
        assertEquals(cardCornerPx, corner0 * geom.startScale, 0.5f)

        // 退场中段 p=0.5：连续过渡，缩放与圆角位于卡片态与全屏态之间
        val midScale = geom.startScale + (1f - geom.startScale) * 0.5f
        val (clipWMid, clipHMid, cornerMid) = PhotoViewerTransitionGeometry.localClipFrame(
            geometry = geom,
            clampedProgress = 0.5f,
            cornerProgress = 0.5f,
            currentScale = midScale,
            cardCornerRadiusPx = cardCornerPx
        )
        assertTrue(clipWMid * midScale > cardW && clipWMid * midScale < geom.fitWidth)
        assertTrue(clipHMid * midScale > cardH && clipHMid * midScale < geom.fitHeight)
        assertEquals(cardCornerPx * 0.5f, cornerMid * midScale, 0.5f)

        // 全屏态 p=1：恢复无圆角全宽适配框
        val (clipW1, clipH1, corner1) = PhotoViewerTransitionGeometry.localClipFrame(
            geometry = geom,
            clampedProgress = 1f,
            cornerProgress = 0f,
            currentScale = 1f,
            cardCornerRadiusPx = cardCornerPx
        )
        assertEquals(geom.fitWidth, clipW1, 0.01f)
        assertEquals(geom.fitHeight, clipH1, 0.01f)
        assertEquals(0f, corner1, 0.01f)
    }

    @Test
    fun viewerTransitionGeometry_exifRotatedLandscapeAndPortraitMatchCardBounds() {
        val vw = 1224f
        val vh = 2664f

        // 1. EXIF 旋转后为超宽横图的 JPEG（原始 1080x2280, orientation=90° -> 2.11:1，内图夹至 16:9）
        val (rotW, rotH) = resolveDisplayDimensions(1080, 2280, 90)
        val rotRatio = rotW.toFloat() / rotH.toFloat()
        val rotCardRatio = deckCardAspectRatio(rotRatio)
        assertEquals(16f / 9f, rotCardRatio, 0.0001f)
        val rotGeom = PhotoViewerTransitionGeometry.compute(
            viewportWidth = vw,
            viewportHeight = vh,
            imageAspectRatio = rotRatio,
            sourceLeft = 104f,
            sourceTop = 1200f,
            sourceWidth = 1016f,
            sourceHeight = 1016f / rotCardRatio,
            hasSourceBounds = true
        )
        assertEquals(1016f, rotGeom.startLocalClipWidth * rotGeom.startScale, 0.5f)
        assertEquals(1016f / rotCardRatio, rotGeom.startLocalClipHeight * rotGeom.startScale, 0.5f)

        // 2. 普通 3:4 纵图：保留原有无裁切缩回行为
        val portraitRatio = 3f / 4f
        val portraitGeom = PhotoViewerTransitionGeometry.compute(
            viewportWidth = vw,
            viewportHeight = vh,
            imageAspectRatio = portraitRatio,
            sourceLeft = 72f,
            sourceTop = 640f,
            sourceWidth = 1080f,
            sourceHeight = 1440f,
            hasSourceBounds = true
        )
        assertEquals(1080f, portraitGeom.startLocalClipWidth * portraitGeom.startScale, 0.5f)
        assertEquals(1440f, portraitGeom.startLocalClipHeight * portraitGeom.startScale, 0.5f)

        // 3. 超长 9:20 纵图（卡片压限在 9:16）：p=0 裁切框严格收敛回 9:16 卡片尺寸
        val tallRatio = 9f / 20f
        val tallGeom = PhotoViewerTransitionGeometry.compute(
            viewportWidth = vw,
            viewportHeight = vh,
            imageAspectRatio = tallRatio,
            sourceLeft = 72f,
            sourceTop = 400f,
            sourceWidth = 1080f,
            sourceHeight = 1920f,
            hasSourceBounds = true
        )
        assertEquals(1080f, tallGeom.startLocalClipWidth * tallGeom.startScale, 0.5f)
        assertEquals(1920f, tallGeom.startLocalClipHeight * tallGeom.startScale, 0.5f)

        // 4. 无源卡坐标兜底（如回收站网格点开）
        val fallback = PhotoViewerTransitionGeometry.compute(vw, vh, rotRatio, 0f, 0f, 0f, 0f, false)
        assertFalse(fallback.hasSourceBounds)
        assertEquals(0.72f, fallback.startScale, 0.001f)
    }
}
