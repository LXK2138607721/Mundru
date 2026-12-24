package com.lumina.cleaner.ui.deck

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class DownSlingGestureTest {

    private val densities = listOf(1f, 2f, 3f, 3.25f, 4f)

    @Test
    fun `downThresholdPx clamps strictly between 80dp and 108dp across densities`() {
        for (d in densities) {
            assertEquals(80f * d, DownSlingGestureModel.downThresholdPx(400f * d, d), 0.01f)
            assertEquals(92f * d, DownSlingGestureModel.downThresholdPx(800f * d, d), 0.01f)
            assertEquals(108f * d, DownSlingGestureModel.downThresholdPx(1400f * d, d), 0.01f)
            assertEquals(80f * d, DownSlingGestureModel.downThresholdPx(0f, d), 0.01f)
        }
    }

    @Test
    fun `arming hysteresis enforces D plus-minus 1px and 0_78D plus-minus 1px`() {
        for (d in densities) {
            val thresh = DownSlingGestureModel.downThresholdPx(820f * d, d)
            assertEquals(
                DownArm.PULLING,
                DownSlingGestureModel.nextDownArm(DownArm.IDLE, 0f, thresh - 1f, thresh, blocked = false)
            )
            assertEquals(
                DownArm.ARMED,
                DownSlingGestureModel.nextDownArm(DownArm.PULLING, 0f, thresh, thresh, blocked = false)
            )
            assertEquals(
                DownArm.ARMED,
                DownSlingGestureModel.nextDownArm(DownArm.PULLING, 0f, thresh + 1f, thresh, blocked = false)
            )
            // Stay armed above 0.78D, disarm to PULLING at or below 0.78D
            val holdLine = thresh * DownSlingGestureModel.DISARM_DISTANCE_FRACTION
            assertEquals(
                DownArm.ARMED,
                DownSlingGestureModel.nextDownArm(DownArm.ARMED, 0f, holdLine + 1f, thresh, blocked = false)
            )
            assertEquals(
                DownArm.PULLING,
                DownSlingGestureModel.nextDownArm(DownArm.ARMED, 0f, holdLine - 1f, thresh, blocked = false)
            )
            // After vertical retract, must reach D again to re-arm
            assertEquals(
                DownArm.PULLING,
                DownSlingGestureModel.nextDownArm(DownArm.PULLING, 0f, thresh - 1f, thresh, blocked = false)
            )
            assertEquals(
                DownArm.ARMED,
                DownSlingGestureModel.nextDownArm(DownArm.PULLING, 0f, thresh, thresh, blocked = false)
            )
        }
    }

    @Test
    fun `angle cones enforce 0_42 entry, 0_50 hold and 0_60 horizontal lock`() {
        val d = 3f
        val thresh = 100f * d

        // Entry cone 0.42
        assertEquals(
            DownArm.ARMED,
            DownSlingGestureModel.nextDownArm(DownArm.PULLING, thresh * 0.419f, thresh, thresh, blocked = false)
        )
        assertEquals(
            DownArm.IDLE,
            DownSlingGestureModel.nextDownArm(DownArm.PULLING, thresh * 0.421f, thresh, thresh, blocked = false)
        )

        // Hold cone 0.50 when already armed
        assertEquals(
            DownArm.ARMED,
            DownSlingGestureModel.nextDownArm(DownArm.ARMED, thresh * 0.499f, thresh, thresh, blocked = false)
        )
        assertEquals(
            DownArm.DISARMED,
            DownSlingGestureModel.nextDownArm(DownArm.ARMED, thresh * 0.501f, thresh, thresh, blocked = false)
        )
        // Once laterally disarmed, pulling straight back down cannot re-arm
        assertEquals(
            DownArm.DISARMED,
            DownSlingGestureModel.nextDownArm(DownArm.DISARMED, 0f, thresh * 1.5f, thresh, blocked = false)
        )

        // Horizontal lock triggers at >= 16dp and |dx| >= 0.60|dy|
        assertTrue(DownSlingGestureModel.isHorizontalLockTriggered(16f * d, 26f * d, d))
        assertTrue(DownSlingGestureModel.isHorizontalLockTriggered(-16f * d, 26f * d, d))
        assertFalse(DownSlingGestureModel.isHorizontalLockTriggered(15.5f * d, 20f * d, d))
        assertFalse(DownSlingGestureModel.isHorizontalLockTriggered(20f * d, 40f * d, d))
    }

    @Test
    fun `first card 90dp 110dp diagonal and mirror counterexamples never trash`() {
        for (d in densities) {
            val hThresh = 50f * d
            val vThresh = 55f * d
            val dThresh = 108f * d
            for (sign in listOf(1f, -1f)) {
                val rawDx = sign * 90f * d
                val rawDy = 110f * d
                val blocked = DownSlingGestureModel.isHorizontalLockTriggered(rawDx, rawDy, d)
                assertTrue("Expected horizontal lock for ($rawDx, $rawDy) at density=$d", blocked)
                val arm = DownSlingGestureModel.nextDownArm(DownArm.IDLE, rawDx, rawDy, dThresh, blocked)
                assertEquals(DownArm.DISARMED, arm)

                // Even if caller mistakenly passed post-resistance logical X (0.28x = 25.2dp), raw check still vetoes trash
                val decision = DownSlingGestureModel.resolveRelease(
                    sample = ReleaseSample(
                        rawDx = rawDx,
                        rawDy = rawDy,
                        logicalDx = rawDx * 0.28f,
                        logicalDy = rawDy,
                        vx = 0f,
                        vy = 0f,
                        hThreshold = hThresh,
                        vThreshold = vThresh,
                        downThreshold = dThresh,
                        hasPreviousPhoto = false,
                        density = d,
                        downEligible = true,
                        horizontalLocked = blocked,
                        downWasEverArmed = false
                    ),
                    arm = arm
                )
                assertTrue(
                    "First card diagonal must never COMMIT_UP, got $decision",
                    decision.action != ReleaseAction.COMMIT_UP
                )
            }
        }
    }

    @Test
    fun `upward retract velocity minus 450dp per sec vetoes release and armed veto blocks up flick`() {
        val d = 3.25f
        val dThresh = 100f * d
        val hThresh = 50f * d
        val vThresh = 55f * d

        // -450dp/s vetoes down commit; -449dp/s allows commit
        val vetoed = DownSlingGestureModel.resolveRelease(
            ReleaseSample(
                rawDx = 0f, rawDy = dThresh * 1.1f, logicalDx = 0f, logicalDy = dThresh * 1.1f,
                vx = 0f, vy = -450f * d, hThreshold = hThresh, vThreshold = vThresh,
                downThreshold = dThresh, hasPreviousPhoto = true, density = d,
                downWasEverArmed = true
            ),
            arm = DownArm.ARMED
        )
        assertEquals(ReleaseAction.BOUNCE, vetoed.action)
        assertNull(vetoed.launch)

        val allowed = DownSlingGestureModel.resolveRelease(
            ReleaseSample(
                rawDx = 0f, rawDy = dThresh * 1.1f, logicalDx = 0f, logicalDy = dThresh * 1.1f,
                vx = 0f, vy = -449f * d, hThreshold = hThresh, vThreshold = vThresh,
                downThreshold = dThresh, hasPreviousPhoto = false, density = d,
                downWasEverArmed = true
            ),
            arm = DownArm.ARMED
        )
        assertEquals(ReleaseAction.COMMIT_UP, allowed.action)
        assertEquals(TrashLaunchMode.DOWN_SLINGSHOT, allowed.launch)

        // Rapid push upward past origin after arming must NOT trigger UP_FLICK deletion
        val upFlickVeto = DownSlingGestureModel.resolveRelease(
            ReleaseSample(
                rawDx = 0f, rawDy = -80f * d, logicalDx = 0f, logicalDy = -80f * d,
                vx = 0f, vy = -1200f * d, hThreshold = hThresh, vThreshold = vThresh,
                downThreshold = dThresh, hasPreviousPhoto = true, density = d,
                downWasEverArmed = true
            ),
            arm = DownArm.DISARMED
        )
        assertEquals(ReleaseAction.BOUNCE, upFlickVeto.action)

        // Only UP event crossing D (last MOVE sample was still PULLING) must bounce
        val upOnly = DownSlingGestureModel.resolveRelease(
            ReleaseSample(
                rawDx = 0f, rawDy = dThresh * 1.3f, logicalDx = 0f, logicalDy = dThresh * 1.3f,
                vx = 0f, vy = 2000f * d, hThreshold = hThresh, vThreshold = vThresh,
                downThreshold = dThresh, hasPreviousPhoto = true, density = d,
                downWasEverArmed = false
            ),
            arm = DownArm.PULLING
        )
        assertEquals(ReleaseAction.BOUNCE, upOnly.action)
    }

    @Test
    fun `over 120 diagonal, retract, canceled and ineligible matrix produces zero false trash`() {
        val d = 3f
        val dThresh = 100f * d
        val hThresh = 50f * d
        val vThresh = 55f * d
        var cases = 0
        var falseTrash = 0

        val ratios = listOf(0.45f, 0.52f, 0.62f, 0.82f, 1.15f)
        val distances = listOf(0.3f, 0.65f, 0.78f, 0.99f, 1.25f)
        val signs = listOf(-1f, 1f)
        for (ratio in ratios) {
            for (dist in distances) {
                for (sign in signs) {
                    val rawDy = dThresh * dist
                    val rawDx = sign * rawDy * ratio
                    val blocked = DownSlingGestureModel.isHorizontalLockTriggered(rawDx, rawDy, d)
                    val arm = DownSlingGestureModel.nextDownArm(DownArm.IDLE, rawDx, rawDy, dThresh, blocked)
                    val decision = DownSlingGestureModel.resolveRelease(
                        ReleaseSample(
                            rawDx = rawDx, rawDy = rawDy, logicalDx = rawDx, logicalDy = rawDy,
                            vx = 0f, vy = 900f * d, hThreshold = hThresh, vThreshold = vThresh,
                            downThreshold = dThresh, hasPreviousPhoto = false, density = d,
                            downEligible = true, horizontalLocked = blocked, downWasEverArmed = false
                        ),
                        arm = arm
                    )
                    cases++
                    if (decision.action == ReleaseAction.COMMIT_UP) falseTrash++
                }
            }
        }

        // Sub-D straight pulls & fast downward flicks (no velocity bypass)
        for (dist in listOf(0.1f, 0.3f, 0.5f, 0.7f, 0.85f, 0.98f)) {
            for (vyDp in listOf(0f, 500f, 1500f, 3000f, 6000f)) {
                val rawDy = dThresh * dist
                val arm = DownSlingGestureModel.nextDownArm(DownArm.IDLE, 0f, rawDy, dThresh, blocked = false)
                val decision = DownSlingGestureModel.resolveRelease(
                    ReleaseSample(
                        rawDx = 0f, rawDy = rawDy, logicalDx = 0f, logicalDy = rawDy,
                        vx = 0f, vy = vyDp * d, hThreshold = hThresh, vThreshold = vThresh,
                        downThreshold = dThresh, hasPreviousPhoto = true, density = d,
                        downEligible = true, horizontalLocked = false, downWasEverArmed = false
                    ),
                    arm = arm
                )
                cases++
                if (decision.action == ReleaseAction.COMMIT_UP) falseTrash++
            }
        }

        // Retract / cancel / ineligible / horizontalLocked / armed-then-up-flick
        for (mode in 0 until 40) {
            val decision = when (mode % 5) {
                0 -> DownSlingGestureModel.resolveRelease(
                    ReleaseSample(0f, dThresh * 1.4f, 0f, dThresh * 1.4f, 0f, 0f, hThresh, vThresh, dThresh, true, d, canceled = true, downWasEverArmed = true),
                    DownArm.ARMED
                )
                1 -> DownSlingGestureModel.resolveRelease(
                    ReleaseSample(0f, dThresh * 1.4f, 0f, dThresh * 1.4f, 0f, 0f, hThresh, vThresh, dThresh, true, d, downEligible = false, downWasEverArmed = true),
                    DownArm.ARMED
                )
                2 -> DownSlingGestureModel.resolveRelease(
                    ReleaseSample(0f, dThresh * 1.4f, 0f, dThresh * 1.4f, 0f, 0f, hThresh, vThresh, dThresh, true, d, horizontalLocked = true, downWasEverArmed = true),
                    DownArm.ARMED
                )
                3 -> DownSlingGestureModel.resolveRelease(
                    ReleaseSample(0f, dThresh * 0.77f, 0f, dThresh * 0.77f, 0f, 0f, hThresh, vThresh, dThresh, true, d, downWasEverArmed = true),
                    DownArm.ARMED
                )
                else -> DownSlingGestureModel.resolveRelease(
                    ReleaseSample(0f, -60f * d, 0f, -60f * d, 0f, -900f * d, hThresh, vThresh, dThresh, true, d, downWasEverArmed = true),
                    DownArm.DISARMED
                )
            }
            cases++
            if (decision.action == ReleaseAction.COMMIT_UP) falseTrash++
        }

        assertTrue("Expected >= 120 safety cases, ran $cases", cases >= 120)
        assertEquals("Zero false trash allowed", 0, falseTrash)
    }

    @Test
    fun `slingshot cubic bezier preserves endpoints, dip squash, bounded tilt and left-target mirror`() {
        val d = 3.25f
        val pose = ReleasePose(
            translationX = 12f,
            translationY = 260f,
            scaleX = 0.925f,
            scaleY = 0.925f,
            rotationX = -7f,
            rotationZ = 3f,
            pull = 1f,
            rawDx = 12f
        )
        val right = DeckTrashArcModel.captureTrashFlight(
            pose = pose, targetX = 360f, targetY = -920f, vx = 0f, vy = 800f * d,
            mode = TrashLaunchMode.DOWN_SLINGSHOT, density = d, bottomMarginPx = 240f
        )
        assertTrue(right.durationMillis in 260..310)
        assertTrue(abs(right.spinDegrees) in 200f..300f)

        val f0 = DeckTrashArcModel.frameAt(0f, right, d)
        assertEquals(pose.translationX, f0.x, 0.01f)
        assertEquals(pose.translationY, f0.y, 0.01f)
        assertEquals(pose.scaleX, f0.scaleX, 0.01f)
        assertEquals(pose.scaleY, f0.scaleY, 0.01f)
        assertEquals(1f, f0.alpha, 0.001f)

        // End of 28ms dip phase: moves down <= 4dp, wider scaleX, shorter scaleY
        val fDip = DeckTrashArcModel.frameAt(28f / right.durationMillis, right, d)
        assertTrue("Dip should sink downward <= 4dp", fDip.y > f0.y && (fDip.y - f0.y) <= 4.01f * d)
        assertTrue("Dip should squash vertically and widen horizontally", fDip.scaleX > f0.scaleX && fDip.scaleY < f0.scaleY)

        for (i in 0..100) {
            val f = DeckTrashArcModel.frameAt(i / 100f, right, d)
            assertTrue(f.x.isFinite() && f.y.isFinite() && f.scaleX.isFinite() && f.scaleY.isFinite())
            assertTrue("rotX <= 10° violated: ${f.rotationX}", abs(f.rotationX) <= 10.01f)
            assertTrue("rotY <= 5° violated: ${f.rotationY}", abs(f.rotationY) <= 5.01f)
        }

        val f1 = DeckTrashArcModel.frameAt(1f, right, d)
        assertEquals(right.targetX, f1.x, 0.01f)
        assertEquals(right.targetY, f1.y, 0.01f)
        assertEquals(0f, f1.alpha, 0.001f)
        assertEquals(0f, f1.rotationX, 0.001f)
        assertEquals(0f, f1.rotationY, 0.001f)

        // Left-target mirror symmetry
        val centerPose = ReleasePose(0f, 260f, 0.925f, 0.925f, -7f, 0f, 0f, 1f, 0f)
        val rSym = DeckTrashArcModel.captureTrashFlight(centerPose, 360f, -920f, 0f, 0f, TrashLaunchMode.DOWN_SLINGSHOT, d)
        val lSym = DeckTrashArcModel.captureTrashFlight(centerPose, -360f, -920f, 0f, 0f, TrashLaunchMode.DOWN_SLINGSHOT, d)
        val fr = DeckTrashArcModel.frameAt(0.65f, rSym, d)
        val fl = DeckTrashArcModel.frameAt(0.65f, lSym, d)
        assertEquals(fr.x, -fl.x, 0.1f)
        assertEquals(fr.y, fl.y, 0.1f)
    }

    @Test
    fun `dampedDownY has unit slope at origin and stays smooth across cone blend`() {
        val d = 3f
        val thresh = 100f * d
        assertEquals(0f, DownSlingGestureModel.dampedDownY(0f, thresh), 0.001f)
        val tiny = DownSlingGestureModel.dampedDownY(1f, thresh)
        assertEquals(1f, tiny, 0.01f)
        assertTrue(DownSlingGestureModel.dampedDownY(thresh, thresh) < thresh)

        val wIn = DownSlingGestureModel.downConeBlendWeight(0.42f * thresh, thresh)
        val wMid = DownSlingGestureModel.downConeBlendWeight(0.51f * thresh, thresh)
        val wOut = DownSlingGestureModel.downConeBlendWeight(0.60f * thresh, thresh)
        assertEquals(1f, wIn, 0.001f)
        assertTrue(wMid in 0.05f..0.95f)
        assertEquals(0f, wOut, 0.001f)
    }

    @Test
    fun `canceled gesture across down, up, left and right strictly bounces`() {
        val d = 3.25f
        val dThresh = 100f * d
        val hThresh = 50f * d
        val vThresh = 55f * d
        val samples = listOf(
            ReleaseSample(0f, dThresh * 1.4f, 0f, dThresh * 1.4f, 0f, 800f * d, hThresh, vThresh, dThresh, true, d, canceled = true, downWasEverArmed = true) to DownArm.ARMED,
            ReleaseSample(0f, -vThresh * 1.8f, 0f, -vThresh * 1.8f, 0f, -1500f * d, hThresh, vThresh, dThresh, true, d, canceled = true, downWasEverArmed = false) to DownArm.IDLE,
            ReleaseSample(-hThresh * 2.5f, 0f, -hThresh * 2.5f, 0f, -1200f * d, 0f, hThresh, vThresh, dThresh, true, d, canceled = true, horizontalLocked = true) to DownArm.DISARMED,
            ReleaseSample(hThresh * 2.5f, 0f, hThresh * 2.5f, 0f, 1200f * d, 0f, hThresh, vThresh, dThresh, true, d, canceled = true, horizontalLocked = true) to DownArm.DISARMED
        )
        for ((sample, arm) in samples) {
            val decision = DownSlingGestureModel.resolveRelease(sample, arm)
            assertEquals("Canceled gesture must always BOUNCE", ReleaseAction.BOUNCE, decision.action)
            assertNull(decision.launch)
        }
    }

    @Test
    fun `handoff origin check validates against incoming card paper rect and fails closed when unknown`() {
        val density = 3.25f
        val stageW = 1224
        val stageH = 2664
        val horizontalPadPx = 24f * density
        val centerX = stageW / 2f
        val centerY = stageH / 2f
        val outsidePos = Offset(centerX, centerY - 900f)
        val centerPos = Offset(centerX, centerY)

        // Incoming 16:9 wide card after a 9:16 tall card (matchedRestingBounds == null during handoff):
        // Touch at y = centerY - 900f is inside the old tall card, but OUTSIDE the incoming wide card.
        assertEquals(
            DownOriginCheck.OUTSIDE,
            DownSlingGestureModel.checkDownOriginAgainstCard(
                downPosInStage = outsidePos,
                downRootPos = outsidePos,
                matchedRestingBounds = null,
                stageWidthPx = stageW,
                stageHeightPx = stageH,
                horizontalPadPx = horizontalPadPx,
                knownAspectRatio = 16f / 9f,
                density = density
            )
        )
        // Legitimate fast down-pull inside the incoming wide card MUST remain ELIGIBLE during handoff!
        assertEquals(
            DownOriginCheck.ELIGIBLE,
            DownSlingGestureModel.checkDownOriginAgainstCard(
                downPosInStage = centerPos,
                downRootPos = centerPos,
                matchedRestingBounds = null,
                stageWidthPx = stageW,
                stageHeightPx = stageH,
                horizontalPadPx = horizontalPadPx,
                knownAspectRatio = 16f / 9f,
                density = density
            )
        )
        // Unknown incoming ratio or unlaid-out stage MUST fail closed to PENDING_BOUNDS.
        assertEquals(
            DownOriginCheck.PENDING_BOUNDS,
            DownSlingGestureModel.checkDownOriginAgainstCard(
                downPosInStage = centerPos,
                downRootPos = centerPos,
                matchedRestingBounds = null,
                stageWidthPx = stageW,
                stageHeightPx = stageH,
                horizontalPadPx = horizontalPadPx,
                knownAspectRatio = null,
                density = density
            )
        )
        assertEquals(
            DownOriginCheck.PENDING_BOUNDS,
            DownSlingGestureModel.checkDownOriginAgainstCard(
                downPosInStage = centerPos,
                downRootPos = centerPos,
                matchedRestingBounds = null,
                stageWidthPx = 0,
                stageHeightPx = stageH,
                horizontalPadPx = horizontalPadPx,
                knownAspectRatio = 16f / 9f,
                density = density
            )
        )
    }

    @Test
    fun `visualDownY stays C0 continuous across 0_42, 0_50 and 0_60 angle boundaries`() {
        val thresh = 300f
        val rawDy = 300f
        var prevY = DownSlingGestureModel.visualDownY(
            newY = rawDy,
            rawDx = 0f,
            rawDy = rawDy,
            threshold = thresh,
            downEligible = true,
            upLocked = false
        )
        assertEquals(DownSlingGestureModel.dampedDownY(rawDy, thresh), prevY, 0.01f)
        var maxJump = 0f
        for (dxPx in 1..300) {
            val curY = DownSlingGestureModel.visualDownY(
                newY = rawDy,
                rawDx = dxPx.toFloat(),
                rawDy = rawDy,
                threshold = thresh,
                downEligible = true,
                upLocked = false
            )
            maxJump = maxOf(maxJump, abs(curY - prevY))
            prevY = curY
        }
        assertTrue("Expected smooth visualDownY without step jump, maxJump=$maxJump", maxJump <= 2.5f)
        assertEquals(rawDy, prevY, 0.01f)
    }
}
