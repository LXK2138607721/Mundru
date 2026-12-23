package com.lumina.cleaner.ui.onboarding

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingArtworkTest {

    private val density = 3f
    private val vThresholdPx = 36f * density
    private val pullFromLeftStartX = -(204f + 94f + 16f) * density
    private val absPullDist = -pullFromLeftStartX
    private val trashTargetXPx = 126f * density
    private val trashTargetYPx = -134f * density

    private fun frame(
        delta: Int,
        offsetX: Float = 0f,
        offsetY: Float = 0f,
        depthProgress: Float = 0f,
        trashFlyProgress: Float = 0f,
        allowPullRight: Boolean = true
    ): DemoCardFrameState = OnboardingDeckMotionModel.computeFrameState(
        delta = delta,
        offsetX = offsetX,
        offsetY = offsetY,
        depthProgress = depthProgress,
        trashFlyProgress = trashFlyProgress,
        density = density,
        vThresholdPx = vThresholdPx,
        pullFromLeftStartX = pullFromLeftStartX,
        absPullDist = absPullDist,
        trashTargetXPx = trashTargetXPx,
        trashTargetYPx = trashTargetYPx,
        allowPullRight = allowPullRight
    )

    private fun frameWithDown(
        delta: Int,
        offsetX: Float = 0f,
        offsetY: Float = 0f,
        depthProgress: Float = 0f,
        trashFlyProgress: Float = 0f,
        allowPullRight: Boolean = true,
        downPull: Float = 0f,
        trashLaunchMode: com.lumina.cleaner.ui.deck.TrashLaunchMode = com.lumina.cleaner.ui.deck.TrashLaunchMode.UP_FLICK
    ): DemoCardFrameState = OnboardingDeckMotionModel.computeFrameState(
        delta = delta,
        offsetX = offsetX,
        offsetY = offsetY,
        depthProgress = depthProgress,
        trashFlyProgress = trashFlyProgress,
        density = density,
        vThresholdPx = vThresholdPx,
        pullFromLeftStartX = pullFromLeftStartX,
        absPullDist = absPullDist,
        trashTargetXPx = trashTargetXPx,
        trashTargetYPx = trashTargetYPx,
        allowPullRight = allowPullRight,
        downPull = downPull,
        trashLaunchMode = trashLaunchMode
    )

    private fun assertStateMatches(expected: DemoCardFrameState, actual: DemoCardFrameState) {
        assertEquals(expected.scale, actual.scale, 1e-4f)
        assertEquals(expected.translationX, actual.translationX, 1e-3f)
        assertEquals(expected.translationY, actual.translationY, 1e-3f)
        assertEquals(expected.rotationZ, actual.rotationZ, 1e-4f)
        assertEquals(expected.alpha, actual.alpha, 1e-4f)
        assertEquals(expected.blurDp, actual.blurDp, 1e-4f)
        assertEquals(expected.badgeAlpha, actual.badgeAlpha, 1e-4f)
        assertEquals(expected.trashGlow, actual.trashGlow, 1e-4f)
    }

    @Test
    fun demoCardAt_wrapsInfinitelyInBothDirections() {
        val zero = demoCardAt(0)
        val prev = demoCardAt(-1)
        val next = demoCardAt(1)

        assertEquals(0, zero.serial)
        assertEquals(-1, prev.serial)
        assertEquals(1, next.serial)
        assertNotEquals(zero.title, prev.title)
        assertNotEquals(zero.title, next.title)

        // 每 6 张一个完整循环周期，负向与正向严格无缝衔接
        assertEquals(zero.title, demoCardAt(6).title)
        assertEquals(zero.title, demoCardAt(-6).title)
        assertEquals(prev.title, demoCardAt(-7).title)
        assertEquals(prev.title, demoCardAt(5).title)
    }

    @Test
    fun leftAndUpCommit_atomicHandoffHasZeroVisualOrBadgeJump() {
        // 1. 左滑完成末帧 (offsetX = -316dp, depthProgress = 1f) -> 原子提交 virtualCursor + 1 且清零
        val leftFlyX = -(204f + 112.8f) * density
        val prevFrontEnd = frame(delta = 0, offsetX = leftFlyX, depthProgress = 1f)
        assertEquals(0f, prevFrontEnd.alpha, 1e-4f) // 飞出卡末帧完全隐形
        // 提交瞬间原 FRONT (delta = -1) 保持 0 透明，绝不诈尸闪现
        assertEquals(0f, frame(delta = -1).alpha, 1e-4f)

        // 存活卡片 NEXT->FRONT, THIRD->NEXT, FOURTH->THIRD 提交前后所有属性（含 badgeAlpha）严格 0 跳变
        assertStateMatches(frame(delta = 1, offsetX = leftFlyX, depthProgress = 1f), frame(delta = 0))
        assertStateMatches(frame(delta = 2, offsetX = leftFlyX, depthProgress = 1f), frame(delta = 1))
        assertStateMatches(frame(delta = 3, offsetX = leftFlyX, depthProgress = 1f), frame(delta = 2))

        // 2. 上滑飞桶完成末帧 (trashFlyProgress = 1f, depthProgress = 1f) -> 原子提交同样 0 跳变
        assertEquals(0f, frame(delta = 0, trashFlyProgress = 1f, depthProgress = 1f).alpha, 1e-4f)
        assertStateMatches(frame(delta = 1, trashFlyProgress = 1f, depthProgress = 1f), frame(delta = 0))
        assertStateMatches(frame(delta = 2, trashFlyProgress = 1f, depthProgress = 1f), frame(delta = 1))
        assertStateMatches(frame(delta = 3, trashFlyProgress = 1f, depthProgress = 1f), frame(delta = 2))
    }

    @Test
    fun rightCommit_atomicHandoffHasZeroVisualOrBadgeJump() {
        // 右滑拉满末帧 (offsetX = absPullDist) -> 原子提交 virtualCursor - 1 且清零
        // PREV->FRONT, FRONT->NEXT, NEXT->THIRD, THIRD->FOURTH 像素与角标 100% 连续
        assertStateMatches(frame(delta = -1, offsetX = absPullDist), frame(delta = 0))
        assertStateMatches(frame(delta = 0, offsetX = absPullDist), frame(delta = 1))
        assertStateMatches(frame(delta = 1, offsetX = absPullDist), frame(delta = 2))
        assertStateMatches(frame(delta = 2, offsetX = absPullDist), frame(delta = 3))
    }

    @Test
    fun upwardDragWithSlightRightDrift_neverHijacksIntoRightPullOrFlashesPrevCard() {
        // 模拟右手大拇指自然略微偏右的上滑轨迹 (dx = +18px, dy = -90px)
        val front = frame(delta = 0, offsetX = 18f, offsetY = -90f, depthProgress = 0.5f, allowPullRight = false)
        val prev = frame(delta = -1, offsetX = 18f, offsetY = -90f, depthProgress = 0.5f, allowPullRight = false)

        // 主卡必须老老实实跟随上滑坐标、保持 0 模糊且角标稳定可见 1f
        assertEquals(18f, front.translationX, 1e-3f)
        assertEquals(-90f, front.translationY, 1e-3f)
        assertEquals(0f, front.blurDp, 1e-4f)
        assertEquals(1f, front.badgeAlpha, 1e-4f)
        assertTrue(front.trashGlow > 0.3f)

        // PREV 卡严禁被召唤闪现，alpha 与 badgeAlpha 严格为 0
        assertEquals(0f, prev.alpha, 1e-4f)
        assertEquals(0f, prev.badgeAlpha, 1e-4f)
    }

    @Test
    fun restingBackCards_hideBadgesToPreventPeekFlicker() {
        assertEquals(1f, frame(delta = 0).badgeAlpha, 1e-4f)
        assertEquals(0f, frame(delta = 1).badgeAlpha, 1e-4f)
        assertEquals(0f, frame(delta = 2).badgeAlpha, 1e-4f)
        assertEquals(0f, frame(delta = 3).badgeAlpha, 1e-4f)
        assertEquals(0f, frame(delta = -1).badgeAlpha, 1e-4f)
        // 过期 delta 严格隐形
        assertEquals(0f, frame(delta = -2).alpha, 1e-4f)
        assertEquals(0f, frame(delta = 4).alpha, 1e-4f)
    }

    @Test
    fun downDragAndSlingshotLaunch_matchTiltScaleAndExactTarget() {
        val dragging = frameWithDown(
            delta = 0,
            offsetX = 0f,
            offsetY = 54f * density,
            depthProgress = 1f,
            allowPullRight = false,
            downPull = 1f
        )
        assertEquals(-7f, dragging.rotationX, 0.01f)
        assertEquals(0.925f, dragging.scaleX, 0.001f)
        assertEquals(1f, dragging.trashGlow, 0.001f)

        val fEnd = frameWithDown(
            delta = 0,
            offsetX = 0f,
            offsetY = 54f * density,
            depthProgress = 1f,
            trashFlyProgress = 1f,
            allowPullRight = false,
            downPull = 1f,
            trashLaunchMode = com.lumina.cleaner.ui.deck.TrashLaunchMode.DOWN_SLINGSHOT
        )
        assertEquals(trashTargetXPx, fEnd.translationX, 0.1f)
        assertEquals(trashTargetYPx, fEnd.translationY, 0.1f)
        assertEquals(0f, fEnd.alpha, 0.001f)
        assertEquals(0f, fEnd.rotationX, 0.001f)
        assertEquals(0f, fEnd.rotationY, 0.001f)
    }

    @Test
    fun scatteredRearCards_atomicHandoffHasZeroJumpAcrossAllDirections() {
        fun frameWithSerial(
            delta: Int,
            serial: Int,
            offsetX: Float = 0f,
            depthProgress: Float = 0f,
            trashFlyProgress: Float = 0f
        ) = OnboardingDeckMotionModel.computeFrameState(
            delta = delta,
            offsetX = offsetX,
            offsetY = 0f,
            depthProgress = depthProgress,
            trashFlyProgress = trashFlyProgress,
            density = density,
            vThresholdPx = vThresholdPx,
            pullFromLeftStartX = pullFromLeftStartX,
            absPullDist = absPullDist,
            trashTargetXPx = trashTargetXPx,
            trashTargetYPx = trashTargetYPx,
            cardSerial = serial
        )

        // 相邻后卡严格左右反向倾斜
        val restNext = frameWithSerial(delta = 1, serial = 1)
        val restThird = frameWithSerial(delta = 2, serial = 2)
        assertTrue(restNext.rotationZ > 0f && restNext.translationX > 0f)
        assertTrue(restThird.rotationZ < 0f && restThird.translationX < 0f)

        // 左滑/上滑提交末帧 -> 同一 serial 晋升一层，位置与旋转严格 0 跳变
        val leftFlyX = -(204f + 112.8f) * density
        assertStateMatches(frameWithSerial(delta = 1, serial = 1, offsetX = leftFlyX, depthProgress = 1f), frameWithSerial(delta = 0, serial = 1))
        assertStateMatches(frameWithSerial(delta = 2, serial = 2, offsetX = leftFlyX, depthProgress = 1f), frameWithSerial(delta = 1, serial = 2))
        assertStateMatches(frameWithSerial(delta = 3, serial = 3, offsetX = leftFlyX, depthProgress = 1f), frameWithSerial(delta = 2, serial = 3))

        // 右滑拉满末帧 -> 同一 serial 退后一层，位置与旋转严格 0 跳变
        assertStateMatches(frameWithSerial(delta = 0, serial = 0, offsetX = absPullDist), frameWithSerial(delta = 1, serial = 0))
        assertStateMatches(frameWithSerial(delta = 1, serial = 1, offsetX = absPullDist), frameWithSerial(delta = 2, serial = 1))
        assertStateMatches(frameWithSerial(delta = 2, serial = 2, offsetX = absPullDist), frameWithSerial(delta = 3, serial = 2))
    }
}
