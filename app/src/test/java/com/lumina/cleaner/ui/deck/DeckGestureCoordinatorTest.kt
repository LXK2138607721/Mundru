package com.lumina.cleaner.ui.deck

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.MonotonicFrameClock
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeckGestureCoordinatorTest {

    private class TestFrameClock : MonotonicFrameClock {
        private var nanos = 1_000_000L
        override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R {
            nanos += 16_000_000L
            yield()
            return onFrame(nanos)
        }
    }

    @Test
    fun `natural commit sets pending handoff target until composition catches up`() = runBlocking(TestFrameClock()) {
        val coordinator = DeckGestureCoordinator(this)
        coordinator.bindPhoto(1L)

        val offsetX = Animatable(0f)
        val depth = Animatable(0f)
        var committed = 0

        coordinator.commitSwipe(
            commitSpring = tween(durationMillis = 32, easing = LinearEasing),
            animDepthProgress = depth,
            animOffset = offsetX,
            targetOffset = -1000f,
            targetDepthP = 1f,
            direction = ReleaseAction.COMMIT_LEFT,
            targetPhotoId = 2L,
            targetHasPrev = true,
            onCommitSuccess = { committed++ }
        )

        // 推动虚拟帧直到自然完成
        coordinator.activeSwipeJob?.join()

        assertEquals(1, committed)
        assertFalse(coordinator.isCommittingSwipe)
        assertEquals(1L, coordinator.pendingHandoffFromPhotoId)
        assertEquals(2L, coordinator.pendingHandoffPhotoId)
        assertTrue(coordinator.pendingHandoffHasPrev)
        assertEquals(ReleaseAction.COMMIT_LEFT, coordinator.pendingHandoffDirection)

        // 用户在 Compose 重组完成前提前落指绑定 P2：必须保留交接目标直到重组追平
        coordinator.bindPhoto(2L)
        assertEquals(2L, coordinator.currentPhotoId)
        assertEquals(2L, coordinator.pendingHandoffPhotoId)

        // Compose 完成重组进入 P2：清空交接标记，不重复重置已绑定的 P2 状态
        val resetNeeded = coordinator.onCompositionSynced(2L) { id -> id in listOf(1L, 2L, 3L) }
        assertFalse(resetNeeded)
        assertNull(coordinator.pendingHandoffPhotoId)
        assertEquals(2L, coordinator.currentPhotoId)
    }

    @Test
    fun `flushCommitWithTarget returns target info invokes callback once and preserves handoff`() = runBlocking(TestFrameClock()) {
        val coordinator = DeckGestureCoordinator(this)
        coordinator.bindPhoto(10L)

        val offsetX = Animatable(-120f)
        val depth = Animatable(0.3f)
        var committed = 0

        coordinator.commitSwipe(
            commitSpring = tween(durationMillis = 160, easing = LinearEasing),
            animDepthProgress = depth,
            animOffset = offsetX,
            targetOffset = -1080f,
            targetDepthP = 1f,
            startOffset = -120f,
            direction = ReleaseAction.COMMIT_LEFT,
            targetPhotoId = 20L,
            targetHasPrev = true,
            onCommitSuccess = { committed++ }
        )
        yield()
        assertTrue(coordinator.isCommittingSwipe)

        val result = coordinator.flushCommitWithTarget()
        assertNotNull(result)
        assertEquals(ReleaseAction.COMMIT_LEFT, result!!.direction)
        assertEquals(10L, result.fromPhotoId)
        assertEquals(20L, result.targetPhotoId)
        assertTrue(result.targetHasPrev)
        assertEquals(1, committed)
        assertFalse(coordinator.isCommittingSwipe)
        assertEquals(20L, coordinator.pendingHandoffPhotoId)

        // 二次调用不再触发，保持幂等
        assertNull(coordinator.flushCommitWithTarget())
        assertEquals(1, committed)
    }

    @Test
    fun `double rapid flush before recomposition tracks P3 and resists stale P2 sync`() = runBlocking(TestFrameClock()) {
        val coordinator = DeckGestureCoordinator(this)
        coordinator.bindPhoto(1L)

        val offset1 = Animatable(0f)
        val depth1 = Animatable(0f)
        var commit1 = 0
        coordinator.commitSwipe(
            commitSpring = tween(durationMillis = 160, easing = LinearEasing),
            animDepthProgress = depth1,
            animOffset = offset1,
            targetOffset = -1000f,
            targetDepthP = 1f,
            direction = ReleaseAction.COMMIT_LEFT,
            targetPhotoId = 2L,
            targetHasPrev = true,
            onCommitSuccess = { commit1++ }
        )
        yield()

        // 第 1 次抢滑打断：P1 -> P2
        val flush1 = coordinator.flushCommitWithTarget()
        assertEquals(2L, flush1?.targetPhotoId)
        assertEquals(1, commit1)
        coordinator.bindPhoto(2L)

        // 在 Compose 仍停留在 P1（尚未重组到 P2）时，用户紧接着对 P2 发起第 2 次快滑并抢先打断
        val offset2 = Animatable(0f)
        val depth2 = Animatable(0f)
        var commit2 = 0
        coordinator.commitSwipe(
            commitSpring = tween(durationMillis = 160, easing = LinearEasing),
            animDepthProgress = depth2,
            animOffset = offset2,
            targetOffset = -1000f,
            targetDepthP = 1f,
            direction = ReleaseAction.COMMIT_LEFT,
            targetPhotoId = 3L,
            targetHasPrev = true,
            onCommitSuccess = { commit2++ }
        )
        yield()

        val flush2 = coordinator.flushCommitWithTarget()
        assertEquals(2L, flush2?.fromPhotoId)
        assertEquals(3L, flush2?.targetPhotoId)
        assertEquals(1, commit2)
        coordinator.bindPhoto(3L)

        // 此时 Compose 滞后地先落了一帧 P2 重组：绝不能冲掉当前正在操控的 P3！
        val resetOnStaleP2 = coordinator.onCompositionSynced(2L) { id -> id in 1L..5L }
        assertFalse(resetOnStaleP2)
        assertEquals(3L, coordinator.currentPhotoId)
        assertEquals(3L, coordinator.pendingHandoffPhotoId)

        // 随后 Compose 追平到 P3：清理交接状态并维持 P3
        val resetOnP3 = coordinator.onCompositionSynced(3L) { id -> id in 1L..5L }
        assertFalse(resetOnP3)
        assertEquals(3L, coordinator.currentPhotoId)
        assertNull(coordinator.pendingHandoffPhotoId)
    }

    @Test
    fun `flushing commit on last photo with null target clears pending handoff safely`() = runBlocking(TestFrameClock()) {
        val coordinator = DeckGestureCoordinator(this)
        coordinator.bindPhoto(99L)

        val offsetX = Animatable(0f)
        val depth = Animatable(0f)
        var committed = 0

        coordinator.commitSwipe(
            commitSpring = tween(durationMillis = 160, easing = LinearEasing),
            animDepthProgress = depth,
            animOffset = offsetX,
            targetOffset = -1000f,
            targetDepthP = 1f,
            direction = ReleaseAction.COMMIT_LEFT,
            targetPhotoId = null,
            targetHasPrev = false,
            onCommitSuccess = { committed++ }
        )
        yield()

        val result = coordinator.flushCommitWithTarget()
        assertNotNull(result)
        assertNull(result!!.targetPhotoId)
        assertEquals(1, committed)
        assertNull(coordinator.pendingHandoffPhotoId)
        assertFalse(coordinator.isCommittingSwipe)
    }

    @Test
    fun `commitReturn resets stale progress and tracks COMMIT_RIGHT pending handoff`() = runBlocking(TestFrameClock()) {
        val coordinator = DeckGestureCoordinator(this)
        coordinator.bindPhoto(20L)

        val returnProgress = Animatable(0.85f)
        var committed = 0

        coordinator.commitReturn(
            progress = returnProgress,
            targetPhotoId = 10L,
            targetHasPrev = false,
            onCommitSuccess = { committed++ }
        )

        coordinator.activeSwipeJob?.join()

        assertEquals(1, committed)
        assertEquals(1f, returnProgress.value, 0.0001f)
        assertFalse(coordinator.isCommittingSwipe)
        assertEquals(ReleaseAction.COMMIT_RIGHT, coordinator.pendingHandoffDirection)
        assertEquals(20L, coordinator.pendingHandoffFromPhotoId)
        assertEquals(10L, coordinator.pendingHandoffPhotoId)
        assertFalse(coordinator.pendingHandoffHasPrev)

        val resetNeeded = coordinator.onCompositionSynced(10L) { id -> id in listOf(10L, 20L, 30L) }
        assertTrue(resetNeeded)
        assertNull(coordinator.pendingHandoffPhotoId)
        assertEquals(10L, coordinator.currentPhotoId)
    }

    @Test
    fun `flushing commitReturn mid-flight returns COMMIT_RIGHT handoff once`() = runBlocking(TestFrameClock()) {
        val coordinator = DeckGestureCoordinator(this)
        coordinator.bindPhoto(20L)

        val returnProgress = Animatable(0f)
        var committed = 0

        coordinator.commitReturn(
            progress = returnProgress,
            targetPhotoId = 10L,
            targetHasPrev = true,
            onCommitSuccess = { committed++ }
        )
        yield()
        assertTrue(coordinator.isCommittingSwipe)

        val flushed = coordinator.flushCommitWithTarget()
        assertNotNull(flushed)
        assertEquals(ReleaseAction.COMMIT_RIGHT, flushed!!.direction)
        assertEquals(20L, flushed.fromPhotoId)
        assertEquals(10L, flushed.targetPhotoId)
        assertTrue(flushed.targetHasPrev)
        assertEquals(1, committed)
        assertFalse(coordinator.isCommittingSwipe)
        assertNull(coordinator.flushCommitWithTarget())
        assertEquals(1, committed)
    }

    @Test
    fun `trash arc interrupts at 0, 10, 50, 95 percent and post-impact invoke impact and commit exactly once`() = runBlocking(TestFrameClock()) {
        for (progressTarget in listOf(0f, 0.10f, 0.50f, 0.95f)) {
            val coordinator = DeckGestureCoordinator(this)
            coordinator.bindPhoto(100L)
            val arc = Animatable(0f)
            val depth = Animatable(0f)
            var impacts = 0
            var commits = 0

            coordinator.commitTrashArc(
                arcProgress = arc,
                animDepthProgress = depth,
                depthSpring = tween(durationMillis = 260, easing = LinearEasing),
                durationMillis = 260,
                targetPhotoId = 200L,
                targetHasPrev = false,
                onArcImpact = { impacts++ },
                onCommitSuccess = { commits++ }
            )
            if (progressTarget > 0f) {
                while (arc.value < progressTarget && coordinator.isCommittingSwipe) {
                    yield()
                }
            }
            val flushed = coordinator.flushCommitWithTarget()
            assertNotNull("Expected flush at $progressTarget", flushed)
            assertEquals(ReleaseAction.COMMIT_UP, flushed!!.direction)
            assertEquals(200L, flushed.targetPhotoId)
            assertEquals("impact count at $progressTarget", 1, impacts)
            assertEquals("commit count at $progressTarget", 1, commits)
            assertNull(coordinator.flushCommitWithTarget())
        }

        // Post-impact (arc finished quickly) but depth spring still running
        val coordinator = DeckGestureCoordinator(this)
        coordinator.bindPhoto(300L)
        val arc = Animatable(0f)
        val depth = Animatable(0f)
        var impacts = 0
        var commits = 0
        coordinator.commitTrashArc(
            arcProgress = arc,
            animDepthProgress = depth,
            depthSpring = tween(durationMillis = 480, easing = LinearEasing),
            durationMillis = 32,
            targetPhotoId = null,
            targetHasPrev = false,
            onArcImpact = { impacts++ },
            onCommitSuccess = { commits++ }
        )
        while (impacts == 0 && coordinator.isCommittingSwipe) {
            yield()
        }
        assertEquals(1, impacts)
        assertTrue(coordinator.isCommittingSwipe)
        val flushed = coordinator.flushCommitWithTarget()
        assertNotNull(flushed)
        assertNull(flushed!!.targetPhotoId)
        assertEquals(1, impacts)
        assertEquals(1, commits)
        assertNull(coordinator.pendingHandoffPhotoId)
    }

    @Test
    fun `direct drag writes synchronously without launching drag coroutines`() = runBlocking(TestFrameClock()) {
        val coordinator = DeckGestureCoordinator(this)
        val motion = DeckCardMotionState(42L)
        coordinator.bindPhoto(42L)
        coordinator.onDragStart(initialX = 0f, initialY = 0f, hThreshold = 150f, vThreshold = 120f, initialDepth = 0f)

        coordinator.onDragUpdate(
            newX = -75f,
            newY = 12f,
            hThreshold = 150f,
            vThreshold = 120f,
            animDepthProgress = motion.depthProgress,
            updateJobScope = this,
            directMotion = motion
        )
        coordinator.updateVisualOffset(
            targetX = -75f,
            targetY = 12f,
            animOffsetX = motion.offsetX,
            animOffsetY = motion.offsetY,
            updateJobScope = this,
            directMotion = motion
        )

        assertNull(coordinator.dragVisualJob)
        assertTrue(motion.useDirectOffset)
        assertTrue(motion.useDirectDepth)
        assertEquals(-75f, motion.currentOffsetX, 0.0001f)
        assertEquals(12f, motion.currentOffsetY, 0.0001f)
        assertEquals(0.5f, motion.currentDepthProgress, 0.0001f)
        // Animatable backing fields remain untouched during direct 1:1 drag.
        assertEquals(0f, motion.offsetX.value, 0.0001f)
        assertEquals(0f, motion.depthProgress.value, 0.0001f)
    }

    @Test
    fun `direct drag hands off seamlessly into commitSwipe and bounceBack`() = runBlocking(TestFrameClock()) {
        val coordinator = DeckGestureCoordinator(this)
        val motion1 = DeckCardMotionState(1L)
        coordinator.bindPhoto(1L)
        coordinator.onDragStart(0f, 0f, 150f, 120f, 0f)
        coordinator.onDragUpdate(-90f, -8f, 150f, 120f, motion1.depthProgress, this, directMotion = motion1)
        coordinator.updateVisualOffset(-90f, -8f, motion1.offsetX, motion1.offsetY, this, directMotion = motion1)
        coordinator.onDragEnd()

        var committed = 0
        coordinator.commitSwipe(
            commitSpring = tween(durationMillis = 32, easing = LinearEasing),
            animDepthProgress = motion1.depthProgress,
            animOffset = motion1.offsetX,
            targetOffset = -1000f,
            targetDepthP = 1f,
            startOffset = -90f,
            direction = ReleaseAction.COMMIT_LEFT,
            targetPhotoId = 2L,
            targetHasPrev = true,
            directMotion = motion1,
            onCommitSuccess = { committed++ }
        )
        // Before the commit coroutine runs, direct values remain visible so there is zero jump to 0f.
        assertEquals(-90f, motion1.currentOffsetX, 0.0001f)
        assertEquals(0.6f, motion1.currentDepthProgress, 0.0001f)

        coordinator.activeSwipeJob?.join()
        assertEquals(1, committed)
        assertFalse(motion1.useDirectOffset)
        assertFalse(motion1.useDirectDepth)
        assertEquals(-1000f, motion1.currentOffsetX, 0.001f)
        assertEquals(1f, motion1.currentDepthProgress, 0.001f)

        val motion2 = DeckCardMotionState(2L)
        coordinator.bindPhoto(2L)
        coordinator.onDragStart(0f, 0f, 150f, 120f, 0f)
        coordinator.onDragUpdate(-60f, 10f, 150f, 120f, motion2.depthProgress, this, directMotion = motion2)
        coordinator.updateVisualOffset(-60f, 10f, motion2.offsetX, motion2.offsetY, this, directMotion = motion2)
        coordinator.onDragEnd()

        var bounced = 0
        coordinator.bounceBack(
            softSpring = tween(durationMillis = 32, easing = LinearEasing),
            animDepthProgress = motion2.depthProgress,
            animOffsetX = motion2.offsetX,
            animOffsetY = motion2.offsetY,
            startOffsetX = -60f,
            startOffsetY = 10f,
            directMotion = motion2,
            onBounceComplete = { bounced++ }
        )
        assertEquals(-60f, motion2.currentOffsetX, 0.0001f)
        assertEquals(0.4f, motion2.currentDepthProgress, 0.0001f)

        coordinator.activeSwipeJob?.join()
        assertEquals(1, bounced)
        assertFalse(motion2.useDirectOffset)
        assertFalse(motion2.useDirectDepth)
        assertEquals(0f, motion2.currentOffsetX, 0.001f)
        assertEquals(0f, motion2.currentOffsetY, 0.001f)
        assertEquals(0f, motion2.currentDepthProgress, 0.001f)
    }
}
