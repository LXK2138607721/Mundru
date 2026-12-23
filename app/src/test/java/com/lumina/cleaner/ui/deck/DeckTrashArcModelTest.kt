package com.lumina.cleaner.ui.deck

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeckTrashArcModelTest {

    @Test
    fun `dragTrashPull responds only to upward-dominant drag and stays zero on horizontal or downward drag`() {
        val vThreshold = 150f
        assertEquals(0f, DeckTrashArcModel.dragTrashPull(0f, 0f, vThreshold), 0.0001f)
        assertEquals(0f, DeckTrashArcModel.dragTrashPull(-200f, 0f, vThreshold), 0.0001f)
        assertEquals(0f, DeckTrashArcModel.dragTrashPull(200f, 0f, vThreshold), 0.0001f)
        assertEquals(0f, DeckTrashArcModel.dragTrashPull(0f, 120f, vThreshold), 0.0001f)

        val midPull = DeckTrashArcModel.dragTrashPull(0f, -100f, vThreshold)
        val fullPull = DeckTrashArcModel.dragTrashPull(0f, -260f, vThreshold)
        assertTrue("midPull should be positive: $midPull", midPull in 0.2f..0.95f)
        assertTrue("fullPull should exceed midPull: $fullPull > $midPull", fullPull > midPull)
        assertTrue("fullPull should clamp at 1f: $fullPull", fullPull <= 1f)
    }

    @Test
    fun `lidOpenDegrees opens smoothly during drag and snaps to 44 degrees past threshold`() {
        assertEquals(0f, DeckTrashArcModel.lidOpenDegrees(0f, false), 0.0001f)
        val half = DeckTrashArcModel.lidOpenDegrees(0.5f, false)
        assertTrue("half pull lid angle should be mid-open: $half", half in 15f..30f)
        assertEquals(44f, DeckTrashArcModel.lidOpenDegrees(0.8f, true), 0.0001f)
    }

    @Test
    fun `durationForVelocity adapts smoothly between fast flick and gentle release`() {
        val density = 3f
        val gentle = DeckTrashArcModel.durationForVelocity(0f, density)
        val medium = DeckTrashArcModel.durationForVelocity(-2250f, density)
        val fast = DeckTrashArcModel.durationForVelocity(-5000f, density)

        assertEquals(DeckTrashArcModel.MAX_DURATION_MS, gentle)
        assertEquals(DeckTrashArcModel.MIN_DURATION_MS, fast)
        assertEquals(265, medium)
        assertTrue("medium ($medium) should be strictly between fast ($fast) and gentle ($gentle)", medium in (fast + 1) until gentle)
    }

    @Test
    fun `resolveSpinSign honors horizontal velocity threshold, raw displacement threshold and defaults clockwise`() {
        val densities = listOf(1f, 2f, 3f, 3.25f, 4f)
        for (d in densities) {
            assertEquals(1f, DeckTrashArcModel.resolveSpinSign(180f * d, -40f * d, d), 0.0001f)
            assertEquals(-1f, DeckTrashArcModel.resolveSpinSign(-180f * d, 40f * d, d), 0.0001f)
            assertEquals(1f, DeckTrashArcModel.resolveSpinSign(179f * d, 12f * d, d), 0.0001f)
            assertEquals(-1f, DeckTrashArcModel.resolveSpinSign(-179f * d, -12f * d, d), 0.0001f)
            assertEquals(1f, DeckTrashArcModel.resolveSpinSign(0f, 11.9f * d, d), 0.0001f)
            assertEquals(1f, DeckTrashArcModel.resolveSpinSign(0f, -11.9f * d, d), 0.0001f)
            assertEquals(1f, DeckTrashArcModel.resolveSpinSign(0f, 0f, d), 0.0001f)
        }
    }

    @Test
    fun `frameAt begins at exact release coordinates, spins full arc with bounded 3D tilt, and lands cleanly`() {
        val density = 3f
        val start = DeckTrashArcModel.capture(
            startX = -24f,
            startY = -180f,
            targetX = 360f,
            targetY = -920f,
            vx = 180f,
            vy = -2100f,
            startScale = 0.88f,
            startRotationZ = 3.5f,
            density = density,
            rawDx = -24f,
            startRotationX = 7.5f
        )

        val absSpin = kotlin.math.abs(start.spinDegrees)
        assertTrue("Expected spin in 260..400 deg, got $absSpin", absSpin in 260f..400f)

        val f0 = DeckTrashArcModel.frameAt(0f, start, density)
        assertEquals(start.startX, f0.x, 0.01f)
        assertEquals(start.startY, f0.y, 0.01f)
        assertEquals(start.startScale, f0.scaleX, 0.01f)
        assertEquals(start.startScale, f0.scaleY, 0.01f)
        assertEquals(start.startRotationZ, f0.rotationZ, 0.01f)
        assertEquals(start.startRotationX, f0.rotationX, 0.01f)
        assertEquals(0f, f0.rotationY, 0.001f)
        assertEquals(1f, f0.alpha, 0.001f)

        val fMid = DeckTrashArcModel.frameAt(0.58f, start, density)
        assertTrue("Expected Genie vertical stretch at mid-arc: scaleY=${fMid.scaleY} > scaleX=${fMid.scaleX}", fMid.scaleY > fMid.scaleX)
        assertEquals(1f, fMid.alpha, 0.001f)

        var prevRot = f0.rotationZ
        for (i in 1..100) {
            val f = DeckTrashArcModel.frameAt(i / 100f, start, density)
            assertTrue(f.x.isFinite() && f.y.isFinite() && f.scaleX.isFinite() && f.scaleY.isFinite())
            assertTrue(f.rotationZ.isFinite() && f.rotationX.isFinite() && f.rotationY.isFinite())
            assertTrue("rotationX out of bounds: ${f.rotationX}", kotlin.math.abs(f.rotationX) <= 12f + 0.001f)
            assertTrue("rotationY out of bounds: ${f.rotationY}", kotlin.math.abs(f.rotationY) <= 6f + 0.001f)
            if (start.spinDegrees >= 0f) {
                assertTrue("Spin should be monotonic clockwise", f.rotationZ >= prevRot - 0.001f)
            } else {
                assertTrue("Spin should be monotonic counter-clockwise", f.rotationZ <= prevRot + 0.001f)
            }
            prevRot = f.rotationZ
        }

        val f1 = DeckTrashArcModel.frameAt(1f, start, density)
        assertEquals(start.targetX, f1.x, 0.01f)
        assertEquals(start.targetY, f1.y, 0.01f)
        assertEquals(start.startRotationZ + start.spinDegrees, f1.rotationZ, 0.01f)
        assertEquals(0f, f1.rotationX, 0.001f)
        assertEquals(0f, f1.rotationY, 0.001f)
        assertEquals(0f, f1.alpha, 0.001f)
        assertTrue("End scale should shrink cleanly into bin mouth", f1.scaleX <= 0.16f && f1.scaleY <= 0.16f)
    }

    @Test
    fun `spin angle hits exact bounds for zero and extreme upward speeds`() {
        val density = 3.25f
        val slow = DeckTrashArcModel.capture(0f, -100f, 300f, -900f, 0f, 0f, 0.9f, 0f, density, rawDx = 0f)
        val fast = DeckTrashArcModel.capture(0f, -100f, 300f, -900f, -800f * density, -4000f * density, 0.9f, 0f, density, rawDx = 0f)
        assertEquals(260f, slow.spinDegrees, 0.01f)
        assertEquals(295, slow.durationMillis)
        assertEquals(-400f, fast.spinDegrees, 0.01f)
        assertEquals(235, fast.durationMillis)
    }

    @Test
    fun `trashTargetAnchor applies icon slot offset and pull transform without feedback jitter`() {
        val anchor = TrashTargetAnchor(
            pillCenterX = 1000f,
            pillCenterY = 200f,
            iconOffsetX = -28f,
            iconOffsetY = 0f
        )
        val (restX, restY) = anchor.resolveAtPull(0f, 3f)
        assertEquals(972f, restX, 0.01f)
        assertEquals(200f, restY, 0.01f)

        val (pullX, pullY) = anchor.resolveAtPull(1f, 3f)
        assertEquals(1000f - 9f - 28f * 1.14f, pullX, 0.01f)
        assertEquals(200f + 6f, pullY, 0.01f)
    }

    @Test
    fun `flushCommitIfInFlight settles outgoing swipe once and unlocks coordinator immediately`() = runBlocking {
        val coordinator = DeckGestureCoordinator(this)
        coordinator.bindPhoto(101L)
        val depth = Animatable(0.4f)
        val offset = Animatable(-220f)
        var commits = 0

        coordinator.commitSwipe(
            commitSpring = tween(300),
            animDepthProgress = depth,
            animOffset = offset,
            targetOffset = -1200f,
            targetDepthP = 1f,
            direction = ReleaseAction.COMMIT_LEFT,
            onCommitSuccess = { commits++ }
        )
        assertTrue(coordinator.isCommittingSwipe)

        // 模拟用户在切图动画中途立刻触控下一张照片
        val flushedDir = coordinator.flushCommitIfInFlight()
        assertEquals(ReleaseAction.COMMIT_LEFT, flushedDir)
        assertFalse(coordinator.isCommittingSwipe)
        assertEquals(1, commits)

        // 再次刷新或等待原动画窗口均不得重复回调
        assertNull(coordinator.flushCommitIfInFlight())
        delay(30)
        assertEquals(1, commits)
    }

    @Test
    fun `flushCommitIfInFlight settles trash arc impact and commit exactly once`() = runBlocking {
        val coordinator = DeckGestureCoordinator(this)
        coordinator.bindPhoto(202L)
        val arc = Animatable(0f)
        val depth = Animatable(0.5f)
        var impacts = 0
        var commits = 0

        coordinator.commitTrashArc(
            arcProgress = arc,
            animDepthProgress = depth,
            depthSpring = tween(250),
            durationMillis = 250,
            onArcImpact = { impacts++ },
            onCommitSuccess = { commits++ }
        )
        assertTrue(coordinator.isCommittingSwipe)

        val flushedDir = coordinator.flushCommitIfInFlight()
        assertEquals(ReleaseAction.COMMIT_UP, flushedDir)
        assertFalse(coordinator.isCommittingSwipe)
        assertEquals(1, impacts)
        assertEquals(1, commits)
        assertNull(coordinator.flushCommitIfInFlight())
    }

    @Test
    fun `fourth layer is invisible at rest, monotonic across drag, and matches third layer resting state at p=1`() {
        val rest = DeckDepthModel.interpolateFourthLayer(0f)
        val thirdRest = DeckDepthModel.interpolateThirdLayer(0f)
        val full = DeckDepthModel.interpolateFourthLayer(1f)

        // 静息态完全隐形，不干扰原版三层卡堆视觉
        assertEquals(0f, rest.alpha, 0.0001f)
        assertEquals(0f, DeckDepthModel.interpolateFourthLayer(0.08f).alpha, 0.0001f)

        // p = 1 交接瞬间与第三层 p = 0 像素级 100% 严丝合缝（零 1 帧突兀弹出）
        assertEquals(thirdRest.scale, full.scale, 0.0001f)
        assertEquals(thirdRest.offsetYDp, full.offsetYDp, 0.0001f)
        assertEquals(thirdRest.blurDp, full.blurDp, 0.0001f)
        assertEquals(thirdRest.scrimAlpha, full.scrimAlpha, 0.0001f)
        assertEquals(1f, full.alpha, 0.0001f)

        // 来回拖拽 0..1 严格单调无跳变
        var prev = rest
        for (i in 1..100) {
            val cur = DeckDepthModel.interpolateFourthLayer(i / 100f)
            assertTrue(cur.scale >= prev.scale - 0.0001f)
            assertTrue(cur.offsetYDp <= prev.offsetYDp + 0.0001f)
            assertTrue(cur.blurDp <= prev.blurDp + 0.0001f)
            assertTrue(cur.alpha >= prev.alpha - 0.0001f)
            prev = cur
        }
    }
}
