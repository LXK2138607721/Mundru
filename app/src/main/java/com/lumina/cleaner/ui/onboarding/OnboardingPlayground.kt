package com.lumina.cleaner.ui.onboarding

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.lumina.cleaner.core.util.HapticFeedback
import com.lumina.cleaner.ui.deck.DeckDepthModel
import com.lumina.cleaner.ui.deck.DeckTrashArcModel
import com.lumina.cleaner.ui.deck.DownArm
import com.lumina.cleaner.ui.deck.DownSlingGestureModel
import com.lumina.cleaner.ui.deck.ReleaseAction
import com.lumina.cleaner.ui.deck.ReleasePose
import com.lumina.cleaner.ui.deck.ReleaseSample
import com.lumina.cleaner.ui.deck.TrashLaunchMode
import com.lumina.cleaner.ui.glass.AnimatedTrashIcon
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

private enum class DemoSlotRole { FOURTH, THIRD, NEXT, FRONT, PREV }
private enum class DemoDragAxis { NONE, HORIZONTAL, VERTICAL_UP, VERTICAL_DOWN }
private data class DemoCardSlot(val role: DemoSlotRole, val card: DemoArtCard)

@Composable
internal fun OnboardingPlayground(
    isDark: Boolean,
    isActivePage: Boolean,
    doneLeft: Boolean,
    doneUp: Boolean,
    doneDown: Boolean,
    doneRight: Boolean,
    onDoneLeft: () -> Unit,
    onDoneUp: () -> Unit,
    onDoneDown: () -> Unit,
    onDoneRight: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val configuration = LocalConfiguration.current
    val scope = rememberCoroutineScope()
    val renderPolicy = com.lumina.cleaner.ui.glass.LocalDeckRenderPolicy.current
    val blurCache = remember(density.density, renderPolicy.allowDepthBlur) {
        if (renderPolicy.allowDepthBlur) DemoBlurEffectCache(density.density) else null
    }

    var virtualCursor by remember { mutableIntStateOf(0) }
    var demoTrashCount by remember { mutableIntStateOf(0) }
    var isCommitting by remember { mutableStateOf(false) }
    var isUserTouching by remember { mutableStateOf(false) }
    var hasUserSwipedOnce by remember { mutableStateOf(false) }

    var offsetX by remember { mutableFloatStateOf(0f) }
    var offsetY by remember { mutableFloatStateOf(0f) }
    var depthProgress by remember { mutableFloatStateOf(0f) }
    var trashFlyProgress by remember { mutableFloatStateOf(0f) }
    var trashLaunchMode by remember { mutableStateOf(TrashLaunchMode.UP_FLICK) }
    var lidProgress by remember { mutableFloatStateOf(0f) }
    var downPullState by remember { mutableFloatStateOf(0f) }
    var downArmState by remember { mutableStateOf(DownArm.IDLE) }
    var activeDragAxis by remember { mutableStateOf(DemoDragAxis.NONE) }
    val trashBounce = remember { Animatable(1f) }
    var activeMotionJob by remember { mutableStateOf<Job?>(null) }
    val coachState = remember { DemoCoachState() }

    val hThresholdPx = with(density) { 34.dp.toPx() }
    val vThresholdPx = with(density) { 36.dp.toPx() }
    val downThresholdPx = with(density) { 54.dp.toPx() }
    val minFlickDispPx = with(density) { 12.dp.toPx() }
    val cardWidthPx = with(density) { 188.dp.toPx() }
    val screenWidthPx = with(density) { configuration.screenWidthDp.dp.toPx() }
    val flyLeftXPx = -(screenWidthPx * 0.5f + cardWidthPx * 0.6f)
    // 让上一张回看卡静息时完全位于屏幕左侧外，拉入瞬间即以 100% 实体不透明覆盖当前卡（绝无透视叠影）
    val pullFromLeftStartX = -(screenWidthPx * 0.5f + cardWidthPx * 0.5f + with(density) { 16.dp.toPx() })
    val absPullDist = abs(pullFromLeftStartX)
    val trashTargetXPx = with(density) { 126.dp.toPx() }
    val trashTargetYPx = with(density) { -134.dp.toPx() }

    val allDone = doneLeft && doneUp && doneDown && doneRight
    val remainingDirections = remember(doneLeft, doneUp, doneDown, doneRight) {
        buildList {
            if (!doneLeft) add(DemoCoachDirection.LEFT)
            if (!doneUp) add(DemoCoachDirection.UP)
            if (!doneDown) {
                add(DemoCoachDirection.DOWN_CANCEL)
                add(DemoCoachDirection.DOWN)
            }
            if (!doneRight) add(DemoCoachDirection.RIGHT)
        }
    }

    LaunchedEffect(isActivePage, isUserTouching, isCommitting, remainingDirections, hasUserSwipedOnce) {
        if (!isActivePage || isUserTouching || isCommitting || remainingDirections.isEmpty()) {
            coachState.resetImmediate()
            return@LaunchedEffect
        }
        runDemoCoach(
            state = coachState,
            density = density.density,
            directions = remainingDirections,
            initialDelayMs = if (hasUserSwipedOnce) 1900L else 550L
        )
    }

    val visibleSlots = remember(virtualCursor) {
        listOf(
            DemoCardSlot(DemoSlotRole.FOURTH, demoCardAt(virtualCursor + 3)),
            DemoCardSlot(DemoSlotRole.THIRD, demoCardAt(virtualCursor + 2)),
            DemoCardSlot(DemoSlotRole.NEXT, demoCardAt(virtualCursor + 1)),
            DemoCardSlot(DemoSlotRole.FRONT, demoCardAt(virtualCursor)),
            DemoCardSlot(DemoSlotRole.PREV, demoCardAt(virtualCursor - 1))
        )
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(316.dp),
            contentAlignment = Alignment.Center
        ) {
            val trashRed = MaterialTheme.colorScheme.error
            Surface(
                shape = CircleShape,
                color = if (isDark) Color(0xFF1D1E24) else Color.White,
                border = BorderStroke(
                    width = 0.8.dp,
                    color = if (demoTrashCount > 0) trashRed.copy(alpha = 0.45f)
                    else if (isDark) Color.White.copy(alpha = 0.14f)
                    else Color.Black.copy(alpha = 0.08f)
                ),
                shadowElevation = if (isDark) 0.dp else 4.dp,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(end = 6.dp, top = 2.dp)
                    .graphicsLayer {
                        val effLid = maxOf(lidProgress, coachState.cardLidP)
                        val s = trashBounce.value * (1f + effLid * 0.14f)
                        scaleX = s
                        scaleY = s
                    }
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp)
                ) {
                    AnimatedTrashIcon(
                        tint = if (demoTrashCount > 0) trashRed else MaterialTheme.colorScheme.onSurfaceVariant,
                        lidOpenDegrees = { maxOf(lidProgress, coachState.cardLidP) * 44f },
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = "$demoTrashCount",
                        style = TextStyle(fontFeatureSettings = "tnum"),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (demoTrashCount > 0) trashRed else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Box(
                modifier = Modifier
                    .size(width = 224.dp, height = 274.dp)
                    .pointerInput(Unit) {
                        val slop = viewConfiguration.touchSlop
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            if (isCommitting) return@awaitEachGesture

                            isUserTouching = true
                            coachState.resetImmediate()

                            val velocityTracker = VelocityTracker()
                            velocityTracker.addPosition(down.uptimeMillis, down.position)
                            var dragging = false
                            var thresholdTicked = false
                            var horizontalLocked = false
                            var upLocked = false
                            var downWasEverArmed = false
                            var downArm = DownArm.IDLE
                            var rawDx = 0f
                            var rawDy = 0f
                            var logicalX = 0f
                            var logicalY = 0f
                            var accX = 0f
                            var accY = 0f
                            activeDragAxis = DemoDragAxis.NONE

                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    if (event.changes.count { it.pressed } > 1) break
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!change.pressed) break

                                    val delta = change.positionChange()
                                    velocityTracker.addPosition(change.uptimeMillis, change.position)
                                    rawDx = change.position.x - down.position.x
                                    rawDy = change.position.y - down.position.y
                                    if (!dragging) {
                                        accX += delta.x
                                        accY += delta.y
                                        if (abs(accX) > slop * 0.42f || abs(accY) > slop * 0.42f) {
                                            activeMotionJob?.cancel()
                                            dragging = true
                                            logicalX = offsetX + accX
                                            logicalY = offsetY + accY
                                            activeDragAxis = when {
                                                accY < 0f && abs(accY) >= abs(accX) * 0.85f -> DemoDragAxis.VERTICAL_UP
                                                accY > 0f && abs(accX) <= DownSlingGestureModel.ENTRY_CONE_RATIO * accY -> DemoDragAxis.VERTICAL_DOWN
                                                else -> DemoDragAxis.HORIZONTAL
                                            }
                                        }
                                    } else {
                                        logicalX += delta.x
                                        logicalY += delta.y
                                    }
                                    if (dragging) {
                                        change.consume()
                                        if (!horizontalLocked && DownSlingGestureModel.isHorizontalLockTriggered(rawDx, rawDy, density.density)) {
                                            horizontalLocked = true
                                        }
                                        if (!upLocked && !downWasEverArmed && rawDy < -slop &&
                                            abs(rawDy) >= abs(rawDx) * DeckDepthModel.VERTICAL_UP_DIRECTION_RATIO
                                        ) {
                                            upLocked = true
                                        }
                                        val prevArm = downArm
                                        val downBlocked = horizontalLocked || upLocked
                                        downArm = DownSlingGestureModel.nextDownArm(prevArm, rawDx, rawDy, downThresholdPx, downBlocked)
                                        if (downArm == DownArm.ARMED) downWasEverArmed = true
                                        val isDownActive = !downBlocked && (downArm == DownArm.PULLING || downArm == DownArm.ARMED)
                                        val downPullNow = DownSlingGestureModel.downDragPull(rawDx, rawDy, downThresholdPx, isDownActive)

                                        val lockedUp = activeDragAxis == DemoDragAxis.VERTICAL_UP
                                        val newX = logicalX
                                        val newY = if (logicalY > 0f && isDownActive) {
                                            val damped = DownSlingGestureModel.dampedDownY(logicalY, downThresholdPx)
                                            val w = DownSlingGestureModel.downConeBlendWeight(rawDx, rawDy)
                                            logicalY + (damped - logicalY) * w
                                        } else if (logicalY > 0f) {
                                            logicalY * 0.20f
                                        } else {
                                            logicalY
                                        }
                                        val isUpDom = !downWasEverArmed && (lockedUp || (newY < -10f && abs(newY) >= abs(newX) * 0.72f))
                                        val leftPull = if (!lockedUp && !isDownActive && newX < 0f) (-newX / (hThresholdPx * 2.1f)).coerceIn(0f, 1f) else 0f
                                        val upPull = if (isUpDom && newY < 0f) (-newY / (vThresholdPx * 1.6f)).coerceIn(0f, 1f) else 0f
                                        val pullingRightNow = !isUpDom && !isDownActive && newX > 1f
                                        val crossed = if (lockedUp) {
                                            !downWasEverArmed && newY < -vThresholdPx
                                        } else {
                                            newX < -hThresholdPx || newX > hThresholdPx ||
                                                (isUpDom && newY < -vThresholdPx) ||
                                                downArm == DownArm.ARMED
                                        }
                                        val enteredArmed = prevArm != DownArm.ARMED && downArm == DownArm.ARMED
                                        if (enteredArmed || (crossed && !thresholdTicked)) {
                                            thresholdTicked = true
                                            HapticFeedback.tick(context)
                                        } else if (!crossed) {
                                            thresholdTicked = false
                                        }
                                        Snapshot.withMutableSnapshot {
                                            offsetX = newX
                                            offsetY = newY
                                            depthProgress = if (pullingRightNow) 0f else maxOf(leftPull, upPull, downPullNow)
                                            lidProgress = when {
                                                downArm == DownArm.ARMED -> 1f
                                                isDownActive -> downPullNow * 0.78f
                                                isUpDom -> upPull
                                                else -> 0f
                                            }
                                            downPullState = downPullNow
                                            downArmState = downArm
                                        }
                                    }
                                }
                            } finally {
                                isUserTouching = false
                            }

                            if (!dragging || isCommitting) return@awaitEachGesture
                            hasUserSwipedOnce = true

                            val vel = velocityTracker.calculateVelocity()
                            val dx = offsetX
                            val dy = offsetY
                            val startDepth = depthProgress
                            val startLid = lidProgress
                            val startDownPull = downPullState
                            val decision = DownSlingGestureModel.resolveRelease(
                                sample = ReleaseSample(
                                    rawDx = rawDx,
                                    rawDy = rawDy,
                                    logicalDx = logicalX,
                                    logicalDy = logicalY,
                                    vx = vel.x,
                                    vy = vel.y,
                                    hThreshold = hThresholdPx,
                                    vThreshold = vThresholdPx,
                                    downThreshold = downThresholdPx,
                                    hasPreviousPhoto = true,
                                    density = density.density,
                                    canceled = false,
                                    downEligible = true,
                                    horizontalLocked = horizontalLocked,
                                    downWasEverArmed = downWasEverArmed
                                ),
                                arm = downArm
                            )
                            val lockedUp = activeDragAxis == DemoDragAxis.VERTICAL_UP
                            val isDownCommit = decision.action == ReleaseAction.COMMIT_UP &&
                                decision.launch == TrashLaunchMode.DOWN_SLINGSHOT
                            val isUpAxis = !downWasEverArmed && (lockedUp || (dy < -minFlickDispPx && abs(dy) >= abs(dx) * 0.72f))
                            val isUp = !isDownCommit && !downWasEverArmed && isUpAxis && dy < -minFlickDispPx && (dy < -vThresholdPx || vel.y < -340f)
                            val isLeft = !lockedUp && !isUp && !isDownCommit && dx < -minFlickDispPx && (dx < -hThresholdPx || vel.x < -320f)
                            val isRight = !lockedUp && !isUp && !isDownCommit && dx > minFlickDispPx && (dx > hThresholdPx || vel.x > 320f)

                            when {
                                isLeft -> {
                                    isCommitting = true
                                    HapticFeedback.click(context)
                                    activeMotionJob = scope.launch {
                                        animate(0f, 1f, animationSpec = tween(175, easing = CubicBezierEasing(0.20f, 0.90f, 0.30f, 1f))) { t, _ ->
                                            Snapshot.withMutableSnapshot {
                                                offsetX = dx + (flyLeftXPx - dx) * t
                                                offsetY = dy * (1f - t)
                                                depthProgress = startDepth + (1f - startDepth) * t
                                                lidProgress = startLid * (1f - t)
                                                downPullState = startDownPull * (1f - t)
                                                downArmState = DownArm.IDLE
                                            }
                                        }
                                        Snapshot.withMutableSnapshot {
                                            offsetX = 0f
                                            offsetY = 0f
                                            depthProgress = 0f
                                            lidProgress = 0f
                                            downPullState = 0f
                                            downArmState = DownArm.IDLE
                                            activeDragAxis = DemoDragAxis.NONE
                                            virtualCursor += 1
                                            isCommitting = false
                                        }
                                        onDoneLeft()
                                    }
                                }

                                isUp || isDownCommit -> {
                                    isCommitting = true
                                    trashLaunchMode = if (isDownCommit) TrashLaunchMode.DOWN_SLINGSHOT else TrashLaunchMode.UP_FLICK
                                    val flyMs = if (isDownCommit) 295 else 215
                                    activeMotionJob = scope.launch {
                                        animate(0f, 1f, animationSpec = tween(flyMs, easing = if (isDownCommit) androidx.compose.animation.core.LinearEasing else CubicBezierEasing(0.22f, 0.88f, 0.32f, 1f))) { t, _ ->
                                            Snapshot.withMutableSnapshot {
                                                trashFlyProgress = t
                                                depthProgress = startDepth + (1f - startDepth) * t
                                                lidProgress = startLid + (1f - startLid) * (t * 1.6f).coerceAtMost(1f)
                                                downArmState = DownArm.IDLE
                                            }
                                        }
                                        HapticFeedback.heavy(context)
                                        Snapshot.withMutableSnapshot {
                                            offsetX = 0f
                                            offsetY = 0f
                                            depthProgress = 0f
                                            trashFlyProgress = 0f
                                            trashLaunchMode = TrashLaunchMode.UP_FLICK
                                            downPullState = 0f
                                            downArmState = DownArm.IDLE
                                            activeDragAxis = DemoDragAxis.NONE
                                            virtualCursor += 1
                                            demoTrashCount += 1
                                            isCommitting = false
                                        }
                                        if (isDownCommit) onDoneDown() else onDoneUp()
                                        launch {
                                            trashBounce.snapTo(1.24f)
                                            trashBounce.animateTo(1f, spring(dampingRatio = 0.52f, stiffness = 480f))
                                        }
                                        launch {
                                            animate(lidProgress, 0f, animationSpec = spring(dampingRatio = 0.56f, stiffness = 420f)) { v, _ ->
                                                lidProgress = v
                                            }
                                        }
                                    }
                                }

                                isRight -> {
                                    isCommitting = true
                                    HapticFeedback.click(context)
                                    activeMotionJob = scope.launch {
                                        animate(
                                            initialValue = dx,
                                            targetValue = absPullDist,
                                            animationSpec = tween(220, easing = CubicBezierEasing(0.18f, 0.92f, 0.28f, 1f))
                                        ) { v, _ ->
                                            Snapshot.withMutableSnapshot {
                                                offsetX = v
                                                offsetY = dy * ((absPullDist - v) / (absPullDist - dx).coerceAtLeast(1f)).coerceIn(0f, 1f)
                                                depthProgress = 0f
                                                lidProgress = 0f
                                                downPullState = 0f
                                                downArmState = DownArm.IDLE
                                            }
                                        }
                                        Snapshot.withMutableSnapshot {
                                            offsetX = 0f
                                            offsetY = 0f
                                            depthProgress = 0f
                                            lidProgress = 0f
                                            downPullState = 0f
                                            downArmState = DownArm.IDLE
                                            activeDragAxis = DemoDragAxis.NONE
                                            virtualCursor -= 1
                                            isCommitting = false
                                        }
                                        onDoneRight()
                                    }
                                }

                                else -> {
                                    activeMotionJob = scope.launch {
                                        Snapshot.withMutableSnapshot { downArmState = DownArm.IDLE }
                                        animate(1f, 0f, animationSpec = spring(dampingRatio = 0.78f, stiffness = 460f)) { rem, _ ->
                                            Snapshot.withMutableSnapshot {
                                                offsetX = dx * rem
                                                offsetY = dy * rem
                                                depthProgress = startDepth * rem
                                                lidProgress = startLid * rem
                                                downPullState = startDownPull * rem
                                            }
                                        }
                                        activeDragAxis = DemoDragAxis.NONE
                                    }
                                }
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                // 单一循环 + key(card.serial) + Snapshot 内原子 delta = serial - virtualCursor：
                // 切卡瞬间无需等待重组即可在同一帧同步角色与坐标，彻底根治 1 帧诈尸闪烁与 HDR/LIVE 角标闪灭
                for (slot in visibleSlots) {
                    key(slot.card.serial) {
                        val cardSerial = slot.card.serial
                        val role = slot.role
                        val frameStateProvider: () -> DemoCardFrameState = {
                            OnboardingDeckMotionModel.computeFrameState(
                                delta = cardSerial - virtualCursor,
                                offsetX = offsetX + coachState.cardOffsetX,
                                offsetY = offsetY + coachState.cardOffsetY,
                                depthProgress = maxOf(depthProgress, coachState.cardDepthP),
                                trashFlyProgress = trashFlyProgress,
                                density = density.density,
                                vThresholdPx = vThresholdPx,
                                pullFromLeftStartX = pullFromLeftStartX,
                                absPullDist = absPullDist,
                                trashTargetXPx = trashTargetXPx,
                                trashTargetYPx = trashTargetYPx,
                                allowPullRight = activeDragAxis != DemoDragAxis.VERTICAL_UP && activeDragAxis != DemoDragAxis.VERTICAL_DOWN,
                                downPull = maxOf(downPullState, coachState.cardDownPull),
                                downThresholdPx = downThresholdPx,
                                trashLaunchMode = trashLaunchMode,
                                cardSerial = cardSerial,
                                simpleMode = renderPolicy.style == com.lumina.cleaner.ui.glass.MotionStyle.SIMPLE
                            )
                        }
                        DemoArtCardView(
                            card = slot.card,
                            blurCache = blurCache,
                            frameStateProvider = frameStateProvider,
                            modifier = Modifier
                                .width(188.dp)
                                .zIndex(
                                    when (role) {
                                        DemoSlotRole.FOURTH -> 0f
                                        DemoSlotRole.THIRD -> 1f
                                        DemoSlotRole.NEXT -> 2f
                                        DemoSlotRole.FRONT -> 3f
                                        DemoSlotRole.PREV -> 4f
                                    }
                                )
                                .graphicsLayer {
                                    val fs = frameStateProvider()
                                    cameraDistance = 14f * density.density
                                    scaleX = fs.scaleX
                                    scaleY = fs.scaleY
                                    translationX = fs.translationX
                                    translationY = fs.translationY
                                    rotationX = fs.rotationX
                                    rotationY = fs.rotationY
                                    rotationZ = fs.rotationZ
                                    alpha = fs.alpha
                                }
                        )
                    }
                }

                // 自动演示触控光球与方向说明浮层（触摸即消失，不抢手势）
                OnboardingDemoCoachOverlay(
                    state = coachState,
                    isDark = isDark,
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(10f)
                )
            }

            if (downArmState == DownArm.ARMED || coachState.cardArmed) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 6.dp)
                        .clip(CircleShape)
                        .background(Color(0xFFEA4335))
                        .border(1.dp, Color.White.copy(alpha = 0.25f), CircleShape)
                        .padding(horizontal = 12.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = "松手移入回收站",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        maxLines = 1
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                GestureCheckPill(label = "左滑保留", done = doneLeft, isDark = isDark)
                GestureCheckPill(label = "右滑回看", done = doneRight, isDark = isDark)
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                GestureCheckPill(label = "上滑入桶", done = doneUp, isDark = isDark)
                GestureCheckPill(label = "下拉入桶", done = doneDown, isDark = isDark)
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        Text(
            text = if (allDone) "全部手势已熟悉，可自由继续试滑或进入下一步"
            else "任意顺序轻滑即可体验：左保留 · 上/下拉入桶 · 右回看",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1
        )
    }
}

@Composable
private fun GestureCheckPill(label: String, done: Boolean, isDark: Boolean) {
    val bgColor by animateColorAsState(
        targetValue = if (done) MaterialTheme.colorScheme.primary
        else if (isDark) Color.White.copy(alpha = 0.07f)
        else Color.Black.copy(alpha = 0.05f),
        animationSpec = tween(200),
        label = "gesture_pill_bg"
    )
    val contentColor by animateColorAsState(
        targetValue = if (done) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = tween(200),
        label = "gesture_pill_content"
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(CircleShape)
            .background(bgColor)
            .border(
                width = 0.6.dp,
                color = if (done) Color.Transparent else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f),
                shape = CircleShape
            )
            .padding(horizontal = 11.dp, vertical = 6.dp)
    ) {
        if (done) {
            Icon(Icons.Rounded.Check, contentDescription = null, tint = contentColor, modifier = Modifier.size(13.dp))
            Spacer(modifier = Modifier.width(4.dp))
        }
        Text(label, fontSize = 11.sp, fontWeight = if (done) FontWeight.SemiBold else FontWeight.Medium, color = contentColor)
    }
}
