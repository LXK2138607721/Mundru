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

    @Test
    fun `repeated pull-down retract-to-origin with thumb drift re-arms and commits slingshot every cycle`() {
        for (d in densities) {
            val dThresh = DownSlingGestureModel.downThresholdPx(820f * d, d)
            val hThresh = 50f * d
            val vThresh = 55f * d

            var arm = DownArm.IDLE
            var downWasEverArmed = false
            var horizontalLocked = false
            var dampingCap = 1f
            var enteredArmedCount = 0
            var prevDx = 0f
            var prevDy = 0f

            fun step(rawDx: Float, rawDy: Float) {
                val stepDist = kotlin.math.hypot(rawDx - prevDx, rawDy - prevDy)
                prevDx = rawDx
                prevDy = rawDy
                if (!horizontalLocked && DownSlingGestureModel.isHorizontalLockTriggered(
                        rawDx = rawDx,
                        rawDy = rawDy,
                        density = d,
                        downWasEverArmed = downWasEverArmed
                    )
                ) {
                    horizontalLocked = true
                }
                val prevArm = arm
                arm = DownSlingGestureModel.nextDownArm(arm, rawDx, rawDy, dThresh, blocked = horizontalLocked)
                if (arm == DownArm.ARMED) {
                    downWasEverArmed = true
                    if (prevArm != DownArm.ARMED) enteredArmedCount++
                }
                dampingCap = DownSlingGestureModel.nextDownDampingCap(
                    previousCap = dampingCap,
                    rawDx = rawDx,
                    rawDy = rawDy,
                    stepDistancePx = stepDist,
                    threshold = dThresh,
                    downDisabled = horizontalLocked || arm == DownArm.DISARMED
                )
            }

            // 6 consecutive pull-down -> retract-to-origin cycles without lifting, with realistic 20..42dp thumb drift
            val driftDpPerCycle = listOf(20f, -26f, 32f, -38f, 42f, -18f)
            for ((idx, driftDp) in driftDpPerCycle.withIndex()) {
                val driftPx = driftDp * d
                // Pull down into cone and cross D
                step(driftPx * 0.3f, dThresh * 0.55f)
                assertEquals(DownArm.PULLING, arm)
                step(driftPx * 0.5f, dThresh * 1.15f)
                assertEquals("Cycle ${idx + 1} must reach ARMED at density=$d", DownArm.ARMED, arm)

                if (idx == 2) {
                    // Fast single-frame retract jumping straight from ARMED past origin (dy < 0) with thumb drift
                    step(driftPx, -8f * d)
                    assertEquals("Fast retract past origin must reset to IDLE, not DISARMED", DownArm.IDLE, arm)
                } else {
                    // Gradual retract through 0.78D back to origin with natural thumb drift (> 16dp, < 48dp)
                    step(driftPx * 0.7f, dThresh * 0.75f)
                    assertTrue(arm == DownArm.PULLING || arm == DownArm.IDLE)
                    step(driftPx, 4f * d)
                    assertEquals(DownArm.IDLE, arm)
                    step(driftPx, -4f * d)
                    assertEquals(DownArm.IDLE, arm)
                }

                // Releasing while retracted or pushing far up must NEVER trash
                val retractBounce = DownSlingGestureModel.resolveRelease(
                    ReleaseSample(
                        rawDx = driftPx, rawDy = -80f * d, logicalDx = driftPx * 0.28f, logicalDy = -80f * d,
                        vx = 0f, vy = -1100f * d, hThreshold = hThresh, vThreshold = vThresh,
                        downThreshold = dThresh, hasPreviousPhoto = false, density = d,
                        downEligible = true, horizontalLocked = horizontalLocked, downWasEverArmed = downWasEverArmed
                    ),
                    arm = arm
                )
                assertEquals(ReleaseAction.BOUNCE, retractBounce.action)
                assertFalse("Cycle ${idx + 1} thumb drift ${driftDp}dp must not false-lock horizontal", horizontalLocked)
                assertEquals(1f, dampingCap, 0.001f)
            }

            // Final pull down after 6 retract cycles still arms, fires haptic edge, and slingshots on release (first card!)
            step(24f * d, dThresh * 1.2f)
            assertEquals(DownArm.ARMED, arm)
            assertEquals(7, enteredArmedCount)
            val finalDecision = DownSlingGestureModel.resolveRelease(
                ReleaseSample(
                    rawDx = 24f * d, rawDy = dThresh * 1.2f, logicalDx = 24f * d * 0.28f, logicalDy = dThresh * 1.2f,
                    vx = 0f, vy = 0f, hThreshold = hThresh, vThreshold = vThresh,
                    downThreshold = dThresh, hasPreviousPhoto = false, density = d,
                    downEligible = true, horizontalLocked = horizontalLocked, downWasEverArmed = downWasEverArmed
                ),
                arm = arm
            )
            assertEquals(ReleaseAction.COMMIT_UP, finalDecision.action)
            assertEquals(TrashLaunchMode.DOWN_SLINGSHOT, finalDecision.launch)
        }
    }

    @Test
    fun `post-arm deliberate horizontal lock or lateral escape disables arming and exits damping smoothly`() {
        val d = 3.25f
        val dThresh = 100f * d
        val hThresh = 50f * d
        val vThresh = 55f * d

        // Case 1: Armed -> retract to origin -> deliberate horizontal swipe (>= 48dp) locks permanently & zeroes damping immediately
        assertFalse(DownSlingGestureModel.isHorizontalLockTriggered(47.5f * d, 4f * d, d, downWasEverArmed = true))
        assertTrue(DownSlingGestureModel.isHorizontalLockTriggered(48f * d, 4f * d, d, downWasEverArmed = true))
        assertTrue(DownSlingGestureModel.isHorizontalLockTriggered(-52f * d, 10f * d, d, downWasEverArmed = true))
        // Pre-arm 16dp horizontal lock remains strictly unchanged
        assertTrue(DownSlingGestureModel.isHorizontalLockTriggered(16f * d, 0f, d, downWasEverArmed = false))

        val lockedArm = DownSlingGestureModel.nextDownArm(DownArm.IDLE, -52f * d, 10f * d, dThresh, blocked = true)
        assertEquals(DownArm.DISARMED, lockedArm)
        val capAtLock = DownSlingGestureModel.nextDownDampingCap(
            previousCap = 1f, rawDx = -52f * d, rawDy = 10f * d,
            stepDistancePx = 5f * d, threshold = dThresh, downDisabled = true
        )
        assertEquals(0f, capAtLock, 0.001f)
        // Subsequent downward pull after horizontal lock has zero rubber-band damping and cannot re-arm
        assertEquals(DownArm.DISARMED, DownSlingGestureModel.nextDownArm(lockedArm, 0f, dThresh * 1.4f, dThresh, blocked = true))
        val rawDownY = dThresh * 1.4f
        assertEquals(
            rawDownY,
            DownSlingGestureModel.visualDownY(rawDownY, 0f, rawDownY, dThresh, downEligible = true, upLocked = false, dampingCap = capAtLock),
            0.001f
        )

        // Case 2: Armed lateral escape past 0.50 hold cone while > 0.78D disarms permanently & exits damping continuously
        val rawDy = dThresh * 1.1f
        val escapedArm = DownSlingGestureModel.nextDownArm(DownArm.ARMED, rawDy * 0.51f, rawDy, dThresh, blocked = false)
        assertEquals(DownArm.DISARMED, escapedArm)

        var cap = 1f
        var prevVisualY = DownSlingGestureModel.visualDownY(rawDy, rawDy * 0.50f, rawDy, dThresh, true, false, dampingCap = cap)
        var maxJump = 0f
        // Pull straight back inward from 0.51 -> 0.0 over 40 small steps: damping must smoothly decay to 0 without snap jump
        val startX = rawDy * 0.51f
        val steps = 40
        for (i in 1..steps) {
            val curX = startX * (1f - i.toFloat() / steps)
            val stepPx = startX / steps
            cap = DownSlingGestureModel.nextDownDampingCap(cap, curX, rawDy, stepPx, dThresh, downDisabled = true)
            val visY = DownSlingGestureModel.visualDownY(rawDy, curX, rawDy, dThresh, true, false, dampingCap = cap)
            maxJump = maxOf(maxJump, abs(visY - prevVisualY))
            prevVisualY = visY
        }
        assertTrue("Damping exit after DISARMED must stay continuous, maxJump=$maxJump", maxJump <= 8f)
        assertEquals("Damping cap must reach 0 after 0.35D travel while DISARMED", 0f, cap, 0.001f)
        assertEquals("Final visualDownY must match raw 1:1 follow once damping exited", rawDy, prevVisualY, 0.01f)

        val releaseAfterEscape = DownSlingGestureModel.resolveRelease(
            ReleaseSample(
                rawDx = 0f, rawDy = rawDy, logicalDx = 0f, logicalDy = rawDy,
                vx = 0f, vy = 0f, hThreshold = hThresh, vThreshold = vThresh,
                downThreshold = dThresh, hasPreviousPhoto = true, density = d,
                downEligible = true, horizontalLocked = false, downWasEverArmed = true
            ),
            arm = escapedArm
        )
        assertEquals(ReleaseAction.BOUNCE, releaseAfterEscape.action)
    }

    @Test
    fun `120Hz dense first-card repeated pull-down and retract with thumb arc and cumulative right drift always re-arms and slingshots`() {
        val d = 3.25f
        // Honor real stage geometry: D = 80dp (0.78D = 62.4dp -> hold cone half-width at 0.78D was only 31.2dp!)
        val dThresh = DownSlingGestureModel.downThresholdPx(680f * d, d)
        assertEquals(80f * d, dThresh, 0.01f)
        val hThresh = 49f * d
        val vThresh = 53f * d
        val touchSlop = 8f * d

        val tracker = DownPullCycleTracker()
        var curX = 0f
        var curY = 0f
        var enteredArmedCount = 0
        var prevVisualY = 0f
        var maxVisualJumpPx = 0f

        fun moveLinear(targetXDp: Float, targetYDp: Float, steps: Int) {
            val startX = curX
            val startY = curY
            val endX = targetXDp * d
            val endY = targetYDp * d
            for (i in 1..steps) {
                val t = i.toFloat() / steps
                val nx = startX + (endX - startX) * t
                val ny = startY + (endY - startY) * t
                val sdx = nx - curX
                val sdy = ny - curY
                curX = nx
                curY = ny
                val prevArm = tracker.downArm
                val arm = tracker.update(
                    rawDx = curX,
                    rawDy = curY,
                    stepDx = sdx,
                    stepDy = sdy,
                    threshold = dThresh,
                    touchSlop = touchSlop,
                    density = d,
                    downEligible = true,
                    hasPreviousPhoto = false
                )
                if (prevArm != DownArm.ARMED && arm == DownArm.ARMED) {
                    enteredArmedCount++
                }
                val visY = DownSlingGestureModel.visualDownY(
                    newY = curY,
                    rawDx = tracker.visualEffectiveDx(curX),
                    rawDy = curY,
                    threshold = dThresh,
                    downEligible = true,
                    upLocked = tracker.upLocked,
                    dampingCap = tracker.downDampingCap
                )
                if (i > 1) {
                    maxVisualJumpPx = maxOf(maxVisualJumpPx, abs(visY - prevVisualY))
                }
                prevVisualY = visY
            }
        }

        // Cycle 1: The exact 120Hz killer — deep pull to (38dp, 165dp) then straight-up retract passing 72dp, 68dp, 64dp!
        moveLinear(38f, 165f, steps = 40)
        assertEquals(DownArm.ARMED, tracker.downArm)
        assertEquals(1, enteredArmedCount)
        moveLinear(38f, 0f, steps = 45)
        assertFalse("Straight vertical retract must never horizontal-lock", tracker.horizontalLocked)
        assertTrue("Straight vertical retract must never permanently DISARM", tracker.downArm != DownArm.DISARMED)

        // Cycles 2..12: realistic right-handed thumb arc + cumulative rightward drift (+8dp/cycle -> +104dp total!)
        // Includes full reset to -8dp AND partial reset to +34dp
        var baseX = 38f
        for (cycle in 2..12) {
            val peakX = baseX + 18f
            val peakY = 150f + (cycle % 3) * 20f
            moveLinear(peakX, peakY, steps = 38)
            assertEquals("Cycle $cycle must reach ARMED", DownArm.ARMED, tracker.downArm)
            assertEquals("Cycle $cycle must fire haptic edge", cycle, enteredArmedCount)

            // Retract along a slight outward thumb arc before settling near origin (cumulative +6dp right drift)
            val midArcX = peakX + 5f
            moveLinear(midArcX, 70f, steps = 25)
            val resetY = if (cycle % 4 == 0) 34f else if (cycle % 3 == 0) -8f else 2f
            baseX += 6f
            moveLinear(baseX, resetY, steps = 20)

            assertFalse("Cycle $cycle must not false-lock horizontal", tracker.horizontalLocked)
            assertTrue("Cycle $cycle must not enter permanent DISARMED", tracker.downArm != DownArm.DISARMED)
            assertEquals(1f, tracker.downDampingCap, 0.001f)
        }

        // Final cycle (Cycle 13): pull down past D and release on 1st card -> MUST commit DOWN_SLINGSHOT!
        moveLinear(baseX + 10f, 125f, steps = 30)
        assertEquals(DownArm.ARMED, tracker.downArm)
        assertEquals(13, enteredArmedCount)
        val decision = DownSlingGestureModel.resolveRelease(
            ReleaseSample(
                rawDx = curX,
                rawDy = curY,
                logicalDx = curX * 0.28f,
                logicalDy = curY,
                vx = 0f,
                vy = 0f,
                hThreshold = hThresh,
                vThreshold = vThresh,
                downThreshold = dThresh,
                hasPreviousPhoto = false,
                density = d,
                downEligible = true,
                horizontalLocked = tracker.horizontalLocked,
                downWasEverArmed = tracker.downWasEverArmed,
                downCycleAnchorX = tracker.cycleAnchorX
            ),
            arm = tracker.downArm
        )
        assertEquals(ReleaseAction.COMMIT_UP, decision.action)
        assertEquals(TrashLaunchMode.DOWN_SLINGSHOT, decision.launch)
        assertTrue("Visual Y should stay smooth across all 13 cycles, maxJumpPx=$maxVisualJumpPx", maxVisualJumpPx <= 12f * d)
    }

    @Test
    fun `120Hz tracker preserves curved return to origin while locking post-arm horizontal, diagonal up-left and armed lateral escape`() {
        val d = 3.25f
        val dThresh = 80f * d
        val hThresh = 49f * d
        val vThresh = 53f * d
        val touchSlop = 8f * d

        fun runPath(
            pointsDp: List<Pair<Float, Float>>,
            hasPreviousPhoto: Boolean,
            stepsPerSeg: Int = 25
        ): Pair<DownPullCycleTracker, Pair<Float, Float>> {
            val tracker = DownPullCycleTracker()
            var cx = 0f
            var cy = 0f
            for ((txDp, tyDp) in pointsDp) {
                val sx = cx
                val sy = cy
                val ex = txDp * d
                val ey = tyDp * d
                for (i in 1..stepsPerSeg) {
                    val t = i.toFloat() / stepsPerSeg
                    val nx = sx + (ex - sx) * t
                    val ny = sy + (ey - sy) * t
                    tracker.update(
                        rawDx = nx,
                        rawDy = ny,
                        stepDx = nx - cx,
                        stepDy = ny - cy,
                        threshold = dThresh,
                        touchSlop = touchSlop,
                        density = d,
                        downEligible = true,
                        hasPreviousPhoto = hasPreviousPhoto
                    )
                    cx = nx
                    cy = ny
                }
            }
            return tracker to (cx to cy)
        }

        // 1. Deep pull with +52dp swing then curved arc all the way back to (-4dp, -6dp), then re-pull -> re-arms!
        val (curved, curvedEnd) = runPath(
            listOf(52f to 190f, 32f to 110f, 12f to 45f, -4f to -6f, -2f to 115f),
            hasPreviousPhoto = false
        )
        assertFalse(curved.horizontalLocked)
        assertEquals(DownArm.ARMED, curved.downArm)
        val curvedRelease = DownSlingGestureModel.resolveRelease(
            ReleaseSample(
                curvedEnd.first, curvedEnd.second, curvedEnd.first, curvedEnd.second,
                0f, 0f, hThresh, vThresh, dThresh, false, d,
                downEligible = true, horizontalLocked = curved.horizontalLocked,
                downWasEverArmed = curved.downWasEverArmed, downCycleAnchorX = curved.cycleAnchorX
            ),
            curved.downArm
        )
        assertEquals(ReleaseAction.COMMIT_UP, curvedRelease.action)
        assertEquals(TrashLaunchMode.DOWN_SLINGSHOT, curvedRelease.launch)

        // 2. Armed -> retract to origin -> deliberate horizontal left swipe (-58dp, 2dp) -> locked permanently!
        val (leftAfterArm, _) = runPath(
            listOf(0f to 160f, 0f to 0f, -58f to 2f, 0f to 160f),
            hasPreviousPhoto = false
        )
        assertTrue(leftAfterArm.horizontalLocked)
        assertEquals(DownArm.DISARMED, leftAfterArm.downArm)
        assertEquals(0f, leftAfterArm.downDampingCap, 0.001f)

        // 3. Armed -> retract to origin -> diagonal up-left swipe (-62dp, -35dp) -> locked permanently!
        val (diagUpLeft, _) = runPath(
            listOf(0f to 160f, 0f to 0f, -62f to -35f, 0f to 160f),
            hasPreviousPhoto = true
        )
        assertTrue(diagUpLeft.horizontalLocked)
        assertEquals(DownArm.DISARMED, diagUpLeft.downArm)

        // 4. Armed -> deliberate sideways escape at constant depth (0, 110dp) -> (60dp, 106dp) -> permanently DISARMED!
        val (lateralEscape, _) = runPath(
            listOf(0f to 110f, 60f to 106f, 0f to 150f),
            hasPreviousPhoto = true
        )
        assertEquals(DownArm.DISARMED, lateralEscape.downArm)
        assertEquals(0f, lateralEscape.downDampingCap, 0.001f)

        // 5. Pre-arm first card diagonal (90dp, 110dp) at 120Hz -> strictly locked, zero false trash!
        val (firstDiag, firstEnd) = runPath(
            listOf(90f to 110f),
            hasPreviousPhoto = false
        )
        assertTrue(firstDiag.horizontalLocked)
        assertEquals(DownArm.DISARMED, firstDiag.downArm)
        val diagRelease = DownSlingGestureModel.resolveRelease(
            ReleaseSample(
                firstEnd.first, firstEnd.second, firstEnd.first * 0.28f, firstEnd.second,
                0f, 0f, hThresh, vThresh, dThresh, false, d,
                downEligible = true, horizontalLocked = firstDiag.horizontalLocked,
                downWasEverArmed = firstDiag.downWasEverArmed, downCycleAnchorX = firstDiag.cycleAnchorX
            ),
            firstDiag.downArm
        )
        assertTrue(diagRelease.action != ReleaseAction.COMMIT_UP)
    }
}
