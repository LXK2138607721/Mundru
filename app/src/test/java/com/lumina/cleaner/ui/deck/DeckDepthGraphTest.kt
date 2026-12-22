package com.lumina.cleaner.ui.deck

import android.net.Uri
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.unit.Density
import com.lumina.cleaner.core.model.PhotoItem
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock

class DeckDepthGraphTest {
    private val photo = PhotoItem(1L, mock(Uri::class.java), "a.jpg", 1L, 1L, 1024L, 1200, 1600, null)

    @Test
    fun specialCardsAndTransitionsKeepOriginalPath() {
        val ordinary = listOf(photo, photo.copy(id = 2L), photo.copy(id = 3L))
        assertTrue(canGroupDepthCards(0, false, ordinary))
        assertTrue(canGroupDepthCards(0, false, ordinary.take(1)))
        assertFalse(canGroupDepthCards(0, false, emptyList()))
        assertFalse(canGroupDepthCards(0, true, ordinary))
        for (offset in listOf(-1, 1, 2, 3)) assertFalse(canGroupDepthCards(offset, false, ordinary))
        for (special in listOf(photo.copy(isHdr = true), photo.copy(isLivePhoto = true),
            photo.copy(displayName = "a.gif"), photo.copy(width = 0))) {
            assertFalse(canGroupDepthCards(0, false, ordinary.dropLast(1) + special))
        }
    }

    @Test
    fun scaleTranslationAndRevealFollowOriginalCurves() = runBlocking {
        val controller = DeckStageMotionController(this, null)
        val motion = controller.motionFor(1L)
        val density = Density(3.25f)
        for (step in 0..100) {
            val p = step / 100f
            motion.depthProgress.snapTo(p)
            val second = DeckDepthModel.interpolateSecondLayer(p)
            val third = DeckDepthModel.interpolateThirdLayer(p)
            val fourth = DeckDepthModel.interpolateFourthLayer(p)
            for (slot in 1..3) {
                val pose = GraphicsLayerScope()
                pose.applyRearDepthTransform(slot, slot + 1L, 0, 1L, motion, controller, density, 1f)
                val scale = listOf(second.scale, third.scale, fourth.scale)[slot - 1]
                val offset = listOf(second.offsetYDp, third.offsetYDp, fourth.offsetYDp)[slot - 1]
                assertEquals(scale, pose.scaleX, 0f)
                assertEquals(scale, pose.scaleY, 0f)
                assertEquals(offset * density.density, pose.translationY, 0.0001f)
                assertEquals(if (slot == 3) fourth.alpha else 1f, pose.alpha, 0f)
            }
        }
        controller.dispose()
    }

    @Test
    fun returnUsesSecondCardRecessionAndHidesFourth() = runBlocking {
        val controller = DeckStageMotionController(this, null)
        val motion = controller.motionFor(1L)
        motion.returnStart = DeckReturnStart(260f, 7f, 0.35f)
        for (step in 0..100) {
            val p = step / 100f
            motion.returnProgress.snapTo(p)
            val expected = DeckReturnModel.nextLayer(p, 0.35f)
            val pose = GraphicsLayerScope()
            for (slot in 1..3) {
                pose.applyRearDepthTransform(slot, slot + 1L, 0, 1L, motion, controller, Density(3f), 1f)
                when (slot) {
                    1 -> assertEquals(expected.scale, pose.scaleX, 0f)
                    2 -> assertEquals(DeckReturnModel.thirdAlpha(p), pose.alpha, 0f)
                    3 -> assertEquals(0f, pose.alpha, 0f)
                }
            }
        }
        controller.dispose()
    }
}
