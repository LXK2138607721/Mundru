package com.lumina.cleaner.ui.deck

import android.net.Uri
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import com.lumina.cleaner.core.model.PhotoItem
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.mockito.Mockito.mock

class DeckStageMotionControllerTest {

    private val uri = mock(Uri::class.java)

    private class TestFrameClock : MonotonicFrameClock {
        private var nanos = 1_000_000L
        override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R {
            nanos += 16_000_000L
            yield()
            return onFrame(nanos)
        }
    }

    private fun photo(id: Long) = PhotoItem(
        id = id,
        uri = uri,
        displayName = "IMG_$id.jpg",
        dateModified = id * 1000L,
        dateTaken = id * 1000L,
        size = 2048L,
        width = 1200,
        height = 1600,
        bucketName = "Camera"
    )

    @Test
    fun `motionFor reuses existing state while acquireFreshMotion replaces slot`() = runBlocking {
        val horizontalPause = mutableStateOf(false)
        val controller = DeckStageMotionController(this, horizontalPause)

        val first = controller.motionFor(10L)
        first.hasTriggeredThresholdHaptic = true
        assertSame(first, controller.motionFor(10L))

        val fresh = controller.acquireFreshMotion(10L)
        assertNotSame(first, fresh)
        assertFalse(fresh.hasTriggeredThresholdHaptic)
        assertSame(fresh, controller.motionFor(10L))
        controller.dispose()
    }

    @Test
    fun `syncWithDeck clears caught-up promotion and prunes stale pool entries`() = runBlocking {
        val controller = DeckStageMotionController(this, null)
        val coordinator = DeckGestureCoordinator(this)
        val p1 = photo(1L)
        val p2 = photo(2L)
        val p99 = photo(99L)

        controller.motionFor(p1.id)
        val p2Motion = controller.motionFor(p2.id)
        controller.motionFor(p99.id)
        controller.promotedPhotoId = p2.id
        controller.flushedPhotoId = p1.id
        coordinator.bindPhoto(p2.id)

        controller.syncWithDeck(
            currentPhotoId = p2.id,
            photos = listOf(p1, p2),
            coordinator = coordinator,
            motion = p2Motion,
            trashPullState = null,
            trashThresholdState = null
        )

        assertNull(controller.promotedPhotoId)
        assertNull(controller.flushedPhotoId)
        assertEquals(setOf(p2.id), controller.motionPool.keys)
        controller.dispose()
    }

    @Test
    fun `syncWithDeck resets haptic threshold and trash pull on clean top card bind`() = runBlocking {
        val controller = DeckStageMotionController(this, mutableStateOf(true))
        val coordinator = DeckGestureCoordinator(this)
        val p1 = photo(1L)
        val p2 = photo(2L)
        coordinator.bindPhoto(p1.id)

        val p2Motion = controller.motionFor(p2.id).apply {
            hasTriggeredThresholdHaptic = true
        }
        val trashPull = mutableFloatStateOf(0.8f)
        val trashThreshold = mutableStateOf(true)

        controller.syncWithDeck(
            currentPhotoId = p2.id,
            photos = listOf(p1, p2),
            coordinator = coordinator,
            motion = p2Motion,
            trashPullState = trashPull,
            trashThresholdState = trashThreshold
        )

        assertFalse(p2Motion.hasTriggeredThresholdHaptic)
        assertEquals(0f, trashPull.floatValue, 0.0001f)
        assertFalse(trashThreshold.value)
        controller.dispose()
    }

    @Test
    fun `onVortexActivated cancels in-flight exit animation and clears promotion and handoff`() = runBlocking(TestFrameClock()) {
        val controller = DeckStageMotionController(this, null)
        val coordinator = DeckGestureCoordinator(this)
        coordinator.bindPhoto(1L)

        coordinator.commitSwipe(
            commitSpring = tween(durationMillis = 16, easing = LinearEasing),
            animDepthProgress = controller.motionFor(1L).depthProgress,
            animOffset = controller.motionFor(1L).offsetX,
            targetOffset = -900f,
            targetDepthP = 1f,
            direction = ReleaseAction.COMMIT_LEFT,
            targetPhotoId = 2L,
            targetHasPrev = true,
            onCommitSuccess = {}
        )
        coordinator.activeSwipeJob?.join()

        controller.promotedPhotoId = 2L
        controller.flushedPhotoId = 1L
        controller.startExitingLeftGlide(1L, fromOffsetX = -120f, hiddenBaseOffset = -900f)

        controller.onVortexActivated(coordinator)

        assertNull(controller.promotedPhotoId)
        assertNull(controller.flushedPhotoId)
        assertNull(controller.exitingLeftPhotoId)
        assertNull(coordinator.pendingHandoffPhotoId)
        controller.dispose()
    }

    @Test
    fun `layer modifier depth and blur helpers preserve boundary values`() = runBlocking {
        val controller = DeckStageMotionController(this, null)
        val motion = controller.motionFor(1L)

        val settled = nextLayerMetricsFor(motion, keepSettled = true)
        assertEquals(DeckDepthModel.interpolateSecondLayer(1f), settled)

        assertEquals(
            0f,
            computeDeckRoleDepthBlurDp(
                visualSlot = 4,
                photoId = 5L,
                currentPhotoId = 1L,
                promotedRoleOffset = 0,
                isVortexActive = false,
                activeFrontMotion = motion,
                controller = controller,
                vortexBloomProgress = { 1f }
            ),
            0.0001f
        )
        assertEquals(
            0f,
            computeDeckRoleDepthScrimAlpha(
                visualSlot = 4,
                photoId = 5L,
                currentPhotoId = 1L,
                promotedRoleOffset = 0,
                activeFrontMotion = motion,
                controller = controller
            ),
            0.0001f
        )
        assertEquals(
            0f,
            computeDeckRoleTrashGlowAlpha(
                isVisualFront = false,
                activeFrontMotion = motion,
                densityPx = 3f,
                verticalThreshold = 150f
            ),
            0.0001f
        )
        controller.dispose()
    }

    @Test
    fun `onBatchChanged resets promotion flush animations and pool even when head photo id matches`() = runBlocking(TestFrameClock()) {
        val controller = DeckStageMotionController(this, null)
        val coordinator = DeckGestureCoordinator(this)
        val sameHeadId = 10L
        coordinator.bindPhoto(sameHeadId)

        controller.motionFor(sameHeadId)
        controller.motionFor(20L)
        controller.motionFor(30L)
        controller.promotedPhotoId = 20L
        controller.flushedPhotoId = sameHeadId
        controller.startExitingLeftGlide(sameHeadId, fromOffsetX = -150f, hiddenBaseOffset = -900f)
        controller.startSettlingReturn(
            20L,
            DeckReturnCardMetrics(x = 80f, y = 10f, scale = 0.96f, rotation = 3f, blurDp = 4f, scrimAlpha = 0.1f),
            returnProgress = 0.5f
        )
        controller.startIncomingReturnSettle(sameHeadId, fromOffsetX = 120f, returnProgress = 0.5f)
        coordinator.commitSwipe(
            commitSpring = tween(durationMillis = 16, easing = LinearEasing),
            animDepthProgress = controller.motionFor(sameHeadId).depthProgress,
            animOffset = controller.motionFor(sameHeadId).offsetX,
            targetOffset = -900f,
            targetDepthP = 1f,
            direction = ReleaseAction.COMMIT_LEFT,
            targetPhotoId = 20L,
            targetHasPrev = true,
            onCommitSuccess = {}
        )
        coordinator.activeSwipeJob?.join()

        controller.onBatchChanged(coordinator, currentPhotoId = sameHeadId)

        assertNull(controller.promotedPhotoId)
        assertNull(controller.flushedPhotoId)
        assertNull(controller.exitingLeftPhotoId)
        assertNull(controller.settlingReturnPhotoId)
        assertNull(controller.incomingReturnPhotoId)
        assertNull(coordinator.pendingHandoffPhotoId)
        assertEquals(setOf(sameHeadId), controller.motionPool.keys)
        controller.dispose()
    }

    @Test
    fun `startExitingLeftGlide preserves Y, Z and curl release state seamlessly until completion or cancel`() = runBlocking(TestFrameClock()) {
        val controller = DeckStageMotionController(this, null)
        val rel = PaperCurlReleaseState(
            startAmount = 0.45f,
            startX = -220f,
            startY = 18f,
            startRotationZ = -7.7f,
            targetX = -1120f,
            vx = -1200f,
            vy = 0f,
            density = 3.25f
        )
        controller.startExitingLeftGlide(
            photoId = 55L,
            fromOffsetX = -420f,
            hiddenBaseOffset = -1096f,
            fromOffsetY = 14f,
            fromRotZ = -11f,
            curlRelease = rel
        )
        assertEquals(55L, controller.exitingLeftPhotoId)
        assertEquals(14f, controller.exitingLeftStartY, 0.001f)
        assertEquals(-11f, controller.exitingLeftStartRotZ, 0.001f)
        assertSame(rel, controller.exitingLeftRelease)

        controller.cancelExitingLeftGlide()
        assertNull(controller.exitingLeftPhotoId)
        assertNull(controller.exitingLeftRelease)
        assertEquals(0f, controller.exitingLeftStartY, 0.001f)
        assertEquals(0f, controller.exitingLeftStartRotZ, 0.001f)
        controller.dispose()
    }
}
