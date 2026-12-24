package com.lumina.cleaner.ui.deck

import com.lumina.cleaner.ui.glass.LocalDeckFrameRateController
import com.lumina.cleaner.ui.glass.LocalDeckRenderPolicy
import com.lumina.cleaner.ui.glass.MotionStyle
import android.os.Build
import androidx.compose.ui.platform.LocalView
import com.lumina.cleaner.BuildConfig
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.lumina.cleaner.core.model.PhotoDisplayAspectCache
import com.lumina.cleaner.core.model.PhotoItem
import com.lumina.cleaner.core.util.HapticFeedback
import com.lumina.cleaner.core.util.MundruPerfTrace
import com.lumina.cleaner.ui.glass.LiquidBackdropState
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

enum class CardSwipeAction {
    KEEP,
    DELETE
}

private val FullPaperAlpha: () -> Float = { 1f }
private val FullSoftShadowLevel: () -> Float = { DeckDepthModel.FRONT_SOFT_SHADOW_LEVEL }
private val ZeroSoftShadowLevel: () -> Float = { 0f }

/**
 * Mundru 卡片主舞台 (CardStack)
 * 品牌释义：Mundru 源自格陵兰语（Greenlandic），意为「擦掉 / 擦除」。
 *
 * v1.6.1 零断触 & 零停顿手势架构重构：
 * 1. 全舞台稳定统一手势层 (`pointerInput(Unit)` 挂载于静态外层 `fillMaxSize()` 舞台)：
 *    - 绝不因 `currentPhoto.id` 或 `trashTargetInRoot` 变化而重启手势协程，彻底根除左右滑动断触；
 *    - 无论横图 (16:9) 还是竖图 (9:16)，手指落在整个主舞台任意位置都可顺畅拖拽，绝不漏触；
 * 2. 可打断毫秒级无缝交接 (`flushCommitIfInFlight` + `precreatedMotion`)：
 *    - 左滑切图采用继承甩出初速的紧致弹簧（~140-175ms，消除 350ms 隐形收尾死区）；
 *    - 即使在上一张刚刚滑出的瞬间立刻点击看大图或连续快滑下一张，触控瞬间同步落定上一张并无缝绑定到新卡片，
 *      实现「左滑后立刻点就能秒开大图、连续快滑零断触」的旗舰系统相册手感；
 * 3. 100% 保留原版三层可见模糊景深卡堆、Q 弹 `DeckReturnModel` 回看曲线与三段式神灯上滑回收联动。
 */
@Composable
fun CardStack(
    photos: List<PhotoItem>,
    currentIndex: Int,
    onSwipeLeft: (PhotoItem) -> Unit,
    onSwipeRight: () -> Unit,
    onSwipeUp: (PhotoItem) -> Unit,
    onClickPhoto: (PhotoItem, DeckViewerSource?) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
    onDoubleClickPhoto: (PhotoItem, Offset, DeckViewerSource?) -> Unit = { photo, _, source -> onClickPhoto(photo, source) },
    showFileSize: Boolean = false,
    trashTargetInRootProvider: () -> Offset? = { null },
    trashAnchorProvider: (() -> TrashTargetAnchor?)? = null,
    trashPullState: MutableFloatState? = null,
    trashThresholdState: MutableState<Boolean>? = null,
    onTrashArcImpact: () -> Unit = {},
    backdropState: LiquidBackdropState? = null,
    horizontalOnlySwipeState: MutableState<Boolean>? = null,
    ambientMotionSignal: (() -> Float)? = null,
    vortexBloomProgress: () -> Float = { 1f },
    isVortexActive: Boolean = false,
    completionCardPreview: (@Composable (isTrashingLastPhoto: Boolean, contentBlurModifier: Modifier) -> Unit)? = null,
    gesturesEnabled: Boolean = true,
    startupPlaceholderIds: Set<Long> = emptySet(),
    onPhotoLoad: ((photoId: Long, succeeded: Boolean) -> Unit)? = null,
    onInteractiveDraw: ((photoId: Long) -> Unit)? = null,
    batchGeneration: Int = 0,
    viewingPhotoId: Long? = null,
    viewerHasSourceBounds: Boolean = false,
    viewerProgressProvider: () -> Float = { 0f }
) {
    if (photos.isEmpty() || currentIndex >= photos.size) {
        return
    }

    val context = LocalContext.current
    val frameRate = LocalDeckFrameRateController.current
    val latestFrameRate by rememberUpdatedState(frameRate)
    val renderPolicy = LocalDeckRenderPolicy.current
    val isSimpleMode = renderPolicy.style == MotionStyle.SIMPLE
    val latestRenderPolicy by rememberUpdatedState(renderPolicy)
    val coroutineScope = rememberCoroutineScope()
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current

    val screenWidthPx = with(density) { configuration.screenWidthDp.dp.toPx() }
    val screenHeightPx = with(density) { configuration.screenHeightDp.dp.toPx() }

    val horizontalPaddingDp = 24.dp
    val padPx = with(density) { horizontalPaddingDp.toPx() }
    val cardWidthPx = screenWidthPx - padPx * 2

    // 隐藏基准距离：当 translationX 为该值时，上一张卡片的右边缘刚好紧贴屏幕左边缘 (x = 0)
    val hiddenBaseOffset = -(cardWidthPx + padPx)

    val horizontalThreshold = screenWidthPx * 0.13f
    val verticalThreshold = screenHeightPx * 0.065f

    val prev2Photo = if (currentIndex > 1) photos.getOrNull(currentIndex - 2) else null
    val prevPhoto = if (currentIndex > 0) photos.getOrNull(currentIndex - 1) else null
    val currentPhoto = photos[currentIndex]
    val nextPhoto = photos.getOrNull(currentIndex + 1)
    val thirdPhoto = if (isSimpleMode) null else photos.getOrNull(currentIndex + 2)
    val fourthPhoto = if (isSimpleMode) null else photos.getOrNull(currentIndex + 3)

    val motionController = rememberDeckStageMotionController(coroutineScope, horizontalOnlySwipeState)
    val motion = remember(currentPhoto.id) { motionController.motionFor(currentPhoto.id) }

    // 批次内稳定顺序映射：保证每张照片拥有固定散排奇偶方向，上滑删图或回看均不导致剩余后卡重排跳动
    val batchRanks = remember(batchGeneration) { HashMap<Long, Int>() }
    photos.forEach { item ->
        if (!batchRanks.containsKey(item.id)) {
            batchRanks[item.id] = batchRanks.size
        }
    }
    val scatterPoseOf: (Long) -> DeckScatterPose = remember(batchRanks) {
        { id -> DeckDepthModel.scatterPoseFor(id, batchRanks[id] ?: 0) }
    }
    val latestScatterPoseOf by rememberUpdatedState(scatterPoseOf)

    val stageLayoutRef = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val stageHeightRef = remember { floatArrayOf(screenHeightPx * 0.78f) }
    val frontRestingBoundsRef = remember(currentPhoto.id, batchGeneration) { arrayOfNulls<DeckFrontCardBounds>(1) }
    val isPointerDraggingState = remember { mutableStateOf(false) }

    // 生产环境手势协同器：持有真实生命周期，管理双动画协调、照片身份守卫、无缝打断与景深连续过渡
    val coordinator = remember(frameRate) { DeckGestureCoordinator(coroutineScope, frameRate) }

    // 通过 rememberUpdatedState 提供最新状态给永不重启的 pointerInput(Unit)
    val latestPhotos by rememberUpdatedState(photos)
    val latestIndex by rememberUpdatedState(currentIndex)
    val latestBatchGeneration by rememberUpdatedState(batchGeneration)
    val latestMotion by rememberUpdatedState(motion)
    val latestFrontBoundsRef by rememberUpdatedState(frontRestingBoundsRef)
    val latestTrashTargetProvider by rememberUpdatedState(trashTargetInRootProvider)
    val latestTrashAnchorProvider by rememberUpdatedState(trashAnchorProvider)
    val latestOnSwipeLeft by rememberUpdatedState(onSwipeLeft)
    val latestOnSwipeRight by rememberUpdatedState(onSwipeRight)
    val latestOnSwipeUp by rememberUpdatedState(onSwipeUp)
    val latestOnClickPhoto by rememberUpdatedState(onClickPhoto)
    val latestOnDoubleClickPhoto by rememberUpdatedState(onDoubleClickPhoto)
    val latestOnTrashArcImpact by rememberUpdatedState(onTrashArcImpact)
    val latestHThreshold by rememberUpdatedState(horizontalThreshold)
    val latestVThreshold by rememberUpdatedState(verticalThreshold)
    val latestScreenW by rememberUpdatedState(screenWidthPx)
    val latestScreenH by rememberUpdatedState(screenHeightPx)
    val latestPadPx by rememberUpdatedState(padPx)
    val latestDensity by rememberUpdatedState(density.density)
    val latestHiddenBaseOffset by rememberUpdatedState(hiddenBaseOffset)
    val latestVortexActive by rememberUpdatedState(isVortexActive)
    val latestVortexActiveProvider: () -> Boolean = remember { { latestVortexActive } }
    val flattenVortexCards = MundruPerfTrace.flattenVortexCards
    val hideVortexRims: () -> Boolean = remember(flattenVortexCards) {
        { flattenVortexCards && latestVortexActive }
    }
    val latestGesturesEnabled by rememberUpdatedState(gesturesEnabled)
    val latestWindowFocused by rememberUpdatedState(LocalWindowInfo.current.isWindowFocused)
    val latestStartupPlaceholderIds by rememberUpdatedState(startupPlaceholderIds)

    DeckStageLifecycleEffects(
        controller = motionController,
        coordinator = coordinator,
        currentPhotoId = currentPhoto.id,
        photos = photos,
        motion = motion,
        isVortexActive = isVortexActive,
        trashPullState = trashPullState,
        trashThresholdState = trashThresholdState,
        batchGeneration = batchGeneration
    )

    DisposableEffect(backdropState, motion, ambientMotionSignal) {
        backdropState?.bindMotionSignal {
            val upwardY = motion.currentOffsetY.let { if (it < -6f) it else 0f }
            val downSignal = motion.downPull.floatValue * 100f
            val arcP = motion.trashArcProgress.value * 100f
            val ambientP = ambientMotionSignal?.invoke() ?: 0f
            upwardY + downSignal + arcP + ambientP
        }
        onDispose {
            backdropState?.bindMotionSignal(null)
        }
    }

    // Start the front request first, while keeping the visual order of the depth layers.
    val layers = listOfNotNull(
        DeckRole.FRONT to currentPhoto,
        nextPhoto?.let { DeckRole.NEXT to it },
        thirdPhoto?.let { DeckRole.THIRD to it },
        fourthPhoto?.let { DeckRole.FOURTH to it },
        prevPhoto?.let { DeckRole.PREVIOUS to it },
        prev2Photo?.takeIf {
            motionController.promotedPhotoId != null && motionController.promotedPhotoId == prevPhoto?.id
        }?.let { DeckRole.PREVIOUS_2 to it }
    )

    Box(
        modifier = modifier
            .fillMaxSize()
            .onGloballyPositioned { coords ->
                stageLayoutRef[0] = coords
                if (coords.size.height > 0) {
                    stageHeightRef[0] = coords.size.height.toFloat()
                }
            }
            // 永不重启的静态外层统一手势层：彻底消除切图/徽标更新引起的断触与左滑后点击顿感
            .pointerInput(Unit) {
                val touchSlop = viewConfiguration.touchSlop
                val doubleTapSlopPx = 96.dp.toPx()
                val doubleTapWindowMs = 135L

                var pendingTapJob: Job? = null
                var lastTapPhotoId: Long = -1L
                var lastTapUpUptimeMs: Long = 0L
                var lastTapStagePos: Offset = Offset.Zero
                var isPointerPressed = false

                fun resolveTargetAfterCommit(
                    photosNow: List<PhotoItem>,
                    fromPhotoId: Long,
                    dir: ReleaseAction?
                ): Pair<PhotoItem?, Boolean> {
                    val fromIdx = photosNow.indexOfFirst { it.id == fromPhotoId }
                    if (fromIdx < 0) return null to false
                    return when (dir) {
                        ReleaseAction.COMMIT_RIGHT -> {
                            val target = photosNow.getOrNull(fromIdx - 1)
                            target to ((fromIdx - 1) > 0)
                        }
                        ReleaseAction.COMMIT_LEFT -> {
                            val target = photosNow.getOrNull(fromIdx + 1)
                            target to (target != null)
                        }
                        ReleaseAction.COMMIT_UP -> {
                            val target = photosNow.getOrNull(fromIdx + 1)
                            target to (fromIdx > 0)
                        }
                        else -> photosNow.getOrNull(fromIdx) to (fromIdx > 0)
                    }
                }

                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = true)
                    if (latestVortexActive || !latestGesturesEnabled || !latestWindowFocused) return@awaitEachGesture
                    val downTimeMs = down.uptimeMillis
                    val downPos = down.position

                    // 1. 解析当前触控应绑定的目标照片：覆盖「提交收尾打断」「自然提交刚完成但未重组」「稳态」三分支
                    val photosNow = latestPhotos
                    val idxNow = latestIndex
                    if (photosNow.isEmpty() || idxNow >= photosNow.size) return@awaitEachGesture

                    val activeBatchGen = latestBatchGeneration
                    var activePhoto: PhotoItem
                    var activeMotion: DeckCardMotionState
                    var activeHasPrev: Boolean
                    var wasFlushed = false

                    if (coordinator.isCommittingSwipe) {
                        latestFrontBoundsRef[0] = null
                        val oldId = coordinator.currentPhotoId
                        val oldMotion = motionController.motionPool[oldId]
                        val oldOffsetX = oldMotion?.currentOffsetX ?: 0f
                        val oldReturnStart = oldMotion?.returnStart
                        val oldReturnP = oldMotion?.returnProgress?.value ?: 1f
                        val flushed = coordinator.flushCommitWithTarget() ?: return@awaitEachGesture
                        if (flushed.direction == ReleaseAction.COMMIT_LEFT &&
                            oldOffsetX > -(latestScreenW - latestPadPx) + 24f
                        ) {
                            motionController.startExitingLeftGlide(
                                photoId = flushed.fromPhotoId,
                                fromOffsetX = oldOffsetX,
                                hiddenBaseOffset = latestHiddenBaseOffset
                            )
                        } else if (flushed.direction == ReleaseAction.COMMIT_RIGHT &&
                            oldReturnStart != null &&
                            oldReturnP < 0.98f
                        ) {
                            // 立即跟手抢断右滑，同时用纯视觉短时缓动消化旧卡沉降与新卡残余入场位移，杜绝瞬移跳帧与断触
                            val oldScatter = if (latestRenderPolicy.style == MotionStyle.SIMPLE) null
                            else latestScatterPoseOf(flushed.fromPhotoId)
                            val oldFrame = DeckReturnModel.currentCard(oldReturnP, oldReturnStart, latestDensity, oldScatter)
                            motionController.startSettlingReturn(flushed.fromPhotoId, oldFrame, oldReturnP)
                            val incomingX = DeckReturnModel.previousX(
                                oldReturnP,
                                latestHiddenBaseOffset + oldReturnStart.x,
                                oldReturnStart.vx
                            )
                            flushed.targetPhotoId?.let {
                                motionController.startIncomingReturnSettle(it, incomingX, oldReturnP)
                            }
                        }
                        val targetId = flushed.targetPhotoId ?: return@awaitEachGesture
                        val expectedPhoto = photosNow.firstOrNull { it.id == targetId } ?: return@awaitEachGesture

                        val freshMotion = motionController.acquireFreshMotion(expectedPhoto.id)
                        motionController.flushedPhotoId =
                            if (flushed.direction == ReleaseAction.COMMIT_RIGHT) null else flushed.fromPhotoId
                        motionController.promotedPhotoId = expectedPhoto.id
                        coordinator.bindPhoto(expectedPhoto.id)
                        trashPullState?.floatValue = 0f
                        trashThresholdState?.value = false
                        motionController.setHorizontalSwipePause(
                            coordinator = coordinator,
                            active = flushed.direction != ReleaseAction.COMMIT_UP,
                            immediate = flushed.direction == ReleaseAction.COMMIT_UP
                        )

                        activePhoto = expectedPhoto
                        activeMotion = freshMotion
                        activeHasPrev = flushed.targetHasPrev
                        wasFlushed = true
                    } else if (coordinator.pendingHandoffPhotoId != null &&
                        photosNow.getOrNull(idxNow)?.id != coordinator.pendingHandoffPhotoId
                    ) {
                        val targetId = coordinator.pendingHandoffPhotoId!!
                        val expectedPhoto = photosNow.firstOrNull { it.id == targetId } ?: return@awaitEachGesture
                        val handoffFromId = coordinator.pendingHandoffFromPhotoId ?: photosNow.getOrNull(idxNow)?.id
                        val handoffDir = coordinator.pendingHandoffDirection

                        val freshMotion = if (coordinator.currentPhotoId == expectedPhoto.id) {
                            motionController.motionPool[expectedPhoto.id]
                                ?: motionController.acquireFreshMotion(expectedPhoto.id)
                        } else {
                            motionController.acquireFreshMotion(expectedPhoto.id)
                        }
                        motionController.flushedPhotoId =
                            if (handoffDir == ReleaseAction.COMMIT_RIGHT) null else handoffFromId
                        motionController.promotedPhotoId = expectedPhoto.id
                        coordinator.bindPhoto(expectedPhoto.id)
                        trashPullState?.floatValue = 0f
                        trashThresholdState?.value = false
                        motionController.setHorizontalSwipePause(
                            coordinator = coordinator,
                            active = handoffDir != ReleaseAction.COMMIT_UP,
                            immediate = handoffDir == ReleaseAction.COMMIT_UP
                        )

                        activePhoto = expectedPhoto
                        activeMotion = freshMotion
                        activeHasPrev = coordinator.pendingHandoffHasPrev
                        wasFlushed = true
                    } else {
                        val currentItem = photosNow[idxNow]
                        activePhoto = currentItem
                        activeMotion = motionController.motionPool[currentItem.id] ?: latestMotion
                        activeHasPrev = idxNow > 0 && photosNow.getOrNull(idxNow - 1) != null
                        if (coordinator.currentPhotoId != activePhoto.id) {
                            coordinator.bindPhoto(activePhoto.id)
                        }
                    }

                    // 2. 启动可选实况照片长按预览计时器（不阻塞单击与滑动）
                    val canLiveLongPress = activePhoto.isLivePhoto && activePhoto.motionVideoLength > 0L
                    var longPressed = false
                    var longPressJob: Job? = null
                    if (canLiveLongPress) {
                        val targetId = activePhoto.id
                        longPressJob = coroutineScope.launch {
                            delay(viewConfiguration.longPressTimeoutMillis)
                            longPressed = true
                            HapticFeedback.tick(context)
                            motionController.livePressingPhotoId = targetId
                        }
                    }

                    var isDragActive = false
                    var totalDx = 0f
                    var totalDy = 0f
                    var lastChangePos = downPos
                    var upUptimeMs = downTimeMs
                    var upConsumedByChild = false
                    var gestureCanceled = false
                    val isPlaceholderPhoto = activePhoto.id in latestStartupPlaceholderIds
                    val downBoundsSnapshot = if (wasFlushed) {
                        null
                    } else {
                        latestFrontBoundsRef[0]?.takeIf {
                            it.photoId == activePhoto.id && it.batchGeneration == activeBatchGen
                        }
                    }
                    val stageLayout = stageLayoutRef[0]
                    val stageOriginInRoot = stageLayout?.localToRoot(Offset.Zero)
                    val downRootPos = stageLayout?.localToRoot(downPos)
                    val knownActiveRatio = PhotoDisplayAspectCache.get(activePhoto.id)
                        ?: activePhoto.aspectRatio.takeIf { activePhoto.width > 0 && activePhoto.height > 0 && it.isFinite() && it > 0f }
                    var downOriginCheck = DownSlingGestureModel.checkDownOriginAgainstCard(
                        downPosInStage = downPos,
                        downRootPos = downRootPos,
                        matchedRestingBounds = downBoundsSnapshot,
                        stageWidthPx = stageLayout?.size?.width ?: 0,
                        stageHeightPx = stageLayout?.size?.height ?: 0,
                        horizontalPadPx = latestPadPx,
                        knownAspectRatio = knownActiveRatio,
                        density = latestDensity
                    )
                    var downEligible = !isPlaceholderPhoto &&
                        latestGesturesEnabled &&
                        !latestVortexActive &&
                        latestWindowFocused &&
                        !down.isConsumed &&
                        downOriginCheck == DownOriginCheck.ELIGIBLE
                    var downArm = DownArm.IDLE
                    var downWasEverArmed = false
                    var horizontalLocked = false
                    var upLocked = false
                    var downDampingCap = 1f
                    var downThresholdNow = DownSlingGestureModel.downThresholdPx(
                        viewportHeightPx = stageHeightRef[0],
                        density = latestDensity
                    )
                    var lastMoveRawDx = 0f
                    var lastMoveRawDy = 0f
                    activeMotion.resetDownGestureState()
                    activeMotion.downEligible = downEligible
                    val velocityTracker = VelocityTracker()
                    isPointerPressed = true
                    val refreshRate = latestFrameRate
                    refreshRate?.acquireHighRefreshRate(down)

                    fun applyDragMoveUpdate(
                        changePos: Offset,
                        stepDx: Float,
                        stepDy: Float,
                        isInitialSlop: Boolean
                    ) {
                        val rawDx = changePos.x - downPos.x
                        val rawDy = changePos.y - downPos.y
                        lastMoveRawDx = rawDx
                        lastMoveRawDy = rawDy

                        val dNow = latestDensity
                        downThresholdNow = DownSlingGestureModel.downThresholdPx(stageHeightRef[0], dNow)
                        if (!horizontalLocked && DownSlingGestureModel.isHorizontalLockTriggered(
                                rawDx = rawDx,
                                rawDy = rawDy,
                                density = dNow,
                                downWasEverArmed = downWasEverArmed
                            )
                        ) {
                            horizontalLocked = true
                        }
                        if (!upLocked && !downWasEverArmed && rawDy < -touchSlop &&
                            abs(rawDy) >= abs(rawDx) * DeckDepthModel.VERTICAL_UP_DIRECTION_RATIO
                        ) {
                            upLocked = true
                        }

                        val prevArm = downArm
                        if (downOriginCheck == DownOriginCheck.PENDING_BOUNDS && downRootPos != null && !horizontalLocked && !upLocked) {
                            val freshBounds = latestFrontBoundsRef[0]?.takeIf {
                                it.photoId == activePhoto.id && it.batchGeneration == activeBatchGen
                            }
                            if (freshBounds != null) {
                                downOriginCheck = if (freshBounds.outerInRoot.inflate(16f).contains(downRootPos)) {
                                    DownOriginCheck.ELIGIBLE
                                } else {
                                    DownOriginCheck.OUTSIDE
                                }
                                downEligible = downOriginCheck == DownOriginCheck.ELIGIBLE &&
                                    activePhoto.id !in latestStartupPlaceholderIds &&
                                    latestGesturesEnabled &&
                                    !latestVortexActive &&
                                    latestWindowFocused
                            }
                        } else if (downEligible && activePhoto.id in latestStartupPlaceholderIds) {
                            downEligible = false
                        }
                        val downBlocked = !downEligible || horizontalLocked || upLocked
                        downArm = DownSlingGestureModel.nextDownArm(prevArm, rawDx, rawDy, downThresholdNow, downBlocked)
                        if (downArm == DownArm.ARMED) {
                            downWasEverArmed = true
                        }
                        val isDownActive = !downBlocked && (downArm == DownArm.PULLING || downArm == DownArm.ARMED)
                        val downPull = DownSlingGestureModel.downDragPull(rawDx, rawDy, downThresholdNow, isDownActive)
                        downDampingCap = DownSlingGestureModel.nextDownDampingCap(
                            previousCap = downDampingCap,
                            rawDx = rawDx,
                            rawDy = rawDy,
                            stepDistancePx = kotlin.math.hypot(stepDx, stepDy),
                            threshold = downThresholdNow,
                            downDisabled = downBlocked || downArm == DownArm.DISARMED
                        )

                        val hThresh = latestHThreshold
                        val vThresh = latestVThreshold
                        val curX = coordinator.dragLogicalX
                        val effDx = if (!activeHasPrev && (curX + stepDx) > 0f) stepDx * 0.28f else stepDx
                        val newX = curX + effDx
                        val newY = coordinator.dragLogicalY + stepDy
                        val visualY = DownSlingGestureModel.visualDownY(
                            newY = newY,
                            rawDx = rawDx,
                            rawDy = rawDy,
                            threshold = downThresholdNow,
                            downEligible = downEligible,
                            upLocked = upLocked,
                            dampingCap = downDampingCap
                        )
                        if (newX > 0f && motionController.exitingLeftPhotoId != null) {
                            motionController.cancelExitingLeftGlide()
                        }

                        activeMotion.downEligible = downEligible
                        activeMotion.downHorizontalLocked = horizontalLocked
                        activeMotion.downUpLocked = upLocked
                        activeMotion.downWasEverArmed = downWasEverArmed
                        activeMotion.downRawDx = rawDx
                        activeMotion.downRawDy = rawDy
                        activeMotion.downArm.value = downArm
                        activeMotion.downPull.floatValue = downPull

                        coordinator.onDragUpdate(
                            newX = newX,
                            newY = newY,
                            hThreshold = hThresh,
                            vThreshold = vThresh,
                            animDepthProgress = activeMotion.depthProgress,
                            updateJobScope = coroutineScope,
                            directMotion = activeMotion,
                            isDownActive = isDownActive,
                            downPull = downPull
                        )
                        coordinator.updateVisualOffset(
                            targetX = newX,
                            targetY = visualY,
                            animOffsetX = activeMotion.offsetX,
                            animOffsetY = activeMotion.offsetY,
                            updateJobScope = coroutineScope,
                            directMotion = activeMotion
                        )

                        val upPull = if (downWasEverArmed) 0f else DeckTrashArcModel.dragTrashPull(newX, newY, vThresh)
                        val upThresholdReached = !downWasEverArmed &&
                            newY < -vThresh &&
                            abs(newY) >= abs(newX) * DeckDepthModel.VERTICAL_UP_DIRECTION_RATIO
                        val downThresholdReached = downArm == DownArm.ARMED
                        val combinedPull = maxOf(upPull, downPull)
                        val trashThresholdReached = upThresholdReached || downThresholdReached

                        trashPullState?.floatValue = combinedPull
                        trashThresholdState?.value = trashThresholdReached

                        val isHorizontalOnly = newY >= -6f && combinedPull <= 0.005f
                        motionController.setHorizontalSwipePause(
                            coordinator = coordinator,
                            active = isHorizontalOnly,
                            immediate = !isHorizontalOnly
                        )

                        if (!isInitialSlop) {
                            val enteredDownArmed = prevArm != DownArm.ARMED && downArm == DownArm.ARMED
                            val reachedOtherThreshold = (newX > hThresh && activeHasPrev) ||
                                (newX < -hThresh) ||
                                upThresholdReached
                            val reachedAny = reachedOtherThreshold || downThresholdReached
                            if (enteredDownArmed || (reachedAny && !activeMotion.hasTriggeredThresholdHaptic)) {
                                activeMotion.hasTriggeredThresholdHaptic = true
                                HapticFeedback.tick(context)
                            } else if (!reachedAny && activeMotion.hasTriggeredThresholdHaptic) {
                                activeMotion.hasTriggeredThresholdHaptic = false
                            }
                        } else if (downArm == DownArm.ARMED) {
                            activeMotion.hasTriggeredThresholdHaptic = true
                            HapticFeedback.tick(context)
                        }
                    }

                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (latestVortexActive || !latestGesturesEnabled || !latestWindowFocused) {
                                downEligible = false
                                gestureCanceled = true
                                break
                            }
                            if (event.changes.count { it.pressed } > 1) {
                                downEligible = false
                                gestureCanceled = true
                                break
                            }
                            val change = event.changes.firstOrNull { it.id == down.id }
                            if (change == null) {
                                downEligible = false
                                gestureCanceled = true
                                break
                            }

                            if (!change.pressed) {
                                lastChangePos = change.position
                                upUptimeMs = change.uptimeMillis
                                upConsumedByChild = change.isConsumed
                                if (change.isConsumed || event.type != PointerEventType.Release) {
                                    // Android ACTION_CANCEL / 系统手势接管 / 子控件消费终止：一律送入取消放弃路径，绝不提交任何动作
                                    downEligible = false
                                    gestureCanceled = true
                                }
                                break
                            }

                            if (change.isConsumed) {
                                // 子级徽标或外层系统在拖拽前/中接管事件，立即放弃并清零待提交态
                                downEligible = false
                                upConsumedByChild = true
                                gestureCanceled = true
                                longPressJob?.cancel()
                                break
                            }

                            if (change.positionChanged()) {
                                val delta = change.positionChange()
                                if (!isDragActive) {
                                    totalDx += delta.x
                                    totalDy += delta.y
                                    if (Offset(totalDx, totalDy).getDistance() > touchSlop) {
                                        // 越过防抖阈值：立刻取消待定单击与长按，1:1 丝滑进入拖拽模式
                                        pendingTapJob?.cancel()
                                        pendingTapJob = null
                                        lastTapPhotoId = -1L
                                        longPressJob?.cancel()
                                        if (longPressed) {
                                            downEligible = false
                                            longPressed = false
                                            motionController.livePressingPhotoId = null
                                        }

                                        isDragActive = true
                                        isPointerDraggingState.value = true
                                        velocityTracker.resetTracking()
                                        velocityTracker.addPosition(downTimeMs, downPos)
                                        velocityTracker.addPosition(change.uptimeMillis, change.position)

                                        coordinator.onDragStart(
                                            initialX = activeMotion.currentOffsetX,
                                            initialY = activeMotion.currentOffsetY,
                                            hThreshold = latestHThreshold,
                                            vThreshold = latestVThreshold,
                                            initialDepth = activeMotion.currentDepthProgress
                                        )
                                        applyDragMoveUpdate(
                                            changePos = change.position,
                                            stepDx = totalDx,
                                            stepDy = totalDy,
                                            isInitialSlop = true
                                        )
                                        change.consume()
                                    }
                                } else {
                                    change.consume()
                                    velocityTracker.addPosition(change.uptimeMillis, change.position)
                                    applyDragMoveUpdate(
                                        changePos = change.position,
                                        stepDx = delta.x,
                                        stepDy = delta.y,
                                        isInitialSlop = false
                                    )
                                }
                            }
                        }
                    } finally {
                        refreshRate?.releaseHighRefreshRate(down)
                        isPointerPressed = false
                        isPointerDraggingState.value = false
                        longPressJob?.cancel()
                        if (longPressed) {
                            downEligible = false
                            motionController.livePressingPhotoId = null
                        }
                    }

                    // 3A. 拖拽抬手/取消裁决
                    if (isDragActive) {
                        val hThresh = latestHThreshold
                        val vThresh = latestVThreshold
                        val softSpring = spring<Float>(dampingRatio = 0.68f, stiffness = 380f)

                        val isCanceledNow = gestureCanceled ||
                            upConsumedByChild ||
                            !latestGesturesEnabled ||
                            latestVortexActive ||
                            !latestWindowFocused ||
                            activePhoto.id in latestStartupPlaceholderIds
                        if (isCanceledNow) {
                            activeMotion.hasTriggeredThresholdHaptic = false
                            activeMotion.resetDownGestureState()
                            trashPullState?.floatValue = 0f
                            trashThresholdState?.value = false
                            val visX = activeMotion.currentOffsetX
                            val visY = activeMotion.currentOffsetY
                            coordinator.onDragEnd()
                            coordinator.bounceBack(
                                softSpring = softSpring,
                                animDepthProgress = activeMotion.depthProgress,
                                animOffsetX = activeMotion.offsetX,
                                animOffsetY = activeMotion.offsetY,
                                startOffsetX = visX,
                                startOffsetY = visY,
                                directMotion = activeMotion,
                                onBounceComplete = {
                                    motionController.setHorizontalSwipePause(coordinator, active = false, immediate = false)
                                }
                            )
                            return@awaitEachGesture
                        }

                        coordinator.onDragEnd()
                        val dx = coordinator.dragLogicalX
                        val dy = coordinator.dragLogicalY
                        val finalRawDx = lastChangePos.x - downPos.x
                        val finalRawDy = lastChangePos.y - downPos.y
                        val velocity = velocityTracker.calculateVelocity()
                        val vx = velocity.x
                        val vy = velocity.y

                        val decision = DownSlingGestureModel.resolveRelease(
                            sample = ReleaseSample(
                                rawDx = finalRawDx,
                                rawDy = finalRawDy,
                                logicalDx = dx,
                                logicalDy = dy,
                                vx = vx,
                                vy = vy,
                                hThreshold = hThresh,
                                vThreshold = vThresh,
                                downThreshold = downThresholdNow,
                                hasPreviousPhoto = activeHasPrev,
                                density = latestDensity,
                                canceled = gestureCanceled || upConsumedByChild,
                                downEligible = downEligible && activePhoto.id !in latestStartupPlaceholderIds,
                                horizontalLocked = horizontalLocked,
                                downWasEverArmed = downWasEverArmed
                            ),
                            arm = downArm
                        )
                        val action = decision.action

                        // 紧致无死区切图弹簧：visibilityThreshold 设为 12px / 0.012f，彻底消灭 350ms 隐形收尾锁死
                        val commitSpring = spring<Float>(
                            dampingRatio = 0.98f,
                            stiffness = 620f,
                            visibilityThreshold = 12f
                        )
                        val depthRiseSpring = spring<Float>(
                            dampingRatio = 0.96f,
                            stiffness = 560f,
                            visibilityThreshold = 0.012f
                        )

                        when (action) {
                            ReleaseAction.COMMIT_RIGHT -> {
                                activeMotion.resetDownGestureState()
                                trashPullState?.floatValue = 0f
                                trashThresholdState?.value = false
                                motionController.setHorizontalSwipePause(coordinator, active = true)
                                HapticFeedback.click(context)
                                val (nextTarget, nextHasPrev) = resolveTargetAfterCommit(
                                    latestPhotos, activePhoto.id, ReleaseAction.COMMIT_RIGHT
                                )
                                // 快甩松手时若 dragVisualJob 尚未落地到 >0f，回落至逻辑位移 dx，防止 previousAlpha 跌回 0.001f 透明闪入
                                val useLogicalStart = activeMotion.currentOffsetX <= 0f && dx > 0f
                                activeMotion.returnStart = DeckReturnModel.capture(
                                    if (useLogicalStart) dx else activeMotion.currentOffsetX,
                                    if (useLogicalStart) dy else activeMotion.currentOffsetY,
                                    activeMotion.currentDepthProgress,
                                    vx,
                                    vy,
                                    hThresh
                                )
                                coordinator.commitReturn(
                                    progress = activeMotion.returnProgress,
                                    targetPhotoId = nextTarget?.id,
                                    targetHasPrev = nextHasPrev,
                                    directMotion = activeMotion,
                                    onCommitSuccess = {
                                        motionController.setHorizontalSwipePause(coordinator, active = false, immediate = false)
                                        latestOnSwipeRight()
                                    }
                                )
                            }
                            ReleaseAction.BOUNCE_RIGHT_FIRST -> {
                                activeMotion.hasTriggeredThresholdHaptic = false
                                activeMotion.resetDownGestureState()
                                trashPullState?.floatValue = 0f
                                trashThresholdState?.value = false
                                HapticFeedback.tick(context)
                                coordinator.bounceBack(
                                    softSpring = softSpring,
                                    animDepthProgress = activeMotion.depthProgress,
                                    animOffsetX = activeMotion.offsetX,
                                    animOffsetY = activeMotion.offsetY,
                                    startOffsetX = activeMotion.currentOffsetX,
                                    startOffsetY = activeMotion.currentOffsetY,
                                    directMotion = activeMotion,
                                    onBounceComplete = {
                                        motionController.setHorizontalSwipePause(coordinator, active = false, immediate = false)
                                    }
                                )
                            }
                            ReleaseAction.COMMIT_LEFT -> {
                                activeMotion.resetDownGestureState()
                                trashPullState?.floatValue = 0f
                                trashThresholdState?.value = false
                                motionController.setHorizontalSwipePause(coordinator, active = true)
                                HapticFeedback.click(context)
                                val (nextTarget, nextHasPrev) = resolveTargetAfterCommit(
                                    latestPhotos, activePhoto.id, ReleaseAction.COMMIT_LEFT
                                )
                                val targetOffX = -(latestScreenW + latestPadPx + 24f)
                                coordinator.commitSwipe(
                                    commitSpring = commitSpring,
                                    animDepthProgress = activeMotion.depthProgress,
                                    animOffset = activeMotion.offsetX,
                                    targetOffset = targetOffX,
                                    targetDepthP = 1f,
                                    startOffset = dx,
                                    depthSpring = depthRiseSpring,
                                    initialVelocity = vx.coerceAtMost(0f),
                                    direction = ReleaseAction.COMMIT_LEFT,
                                    targetPhotoId = nextTarget?.id,
                                    targetHasPrev = nextHasPrev,
                                    directMotion = activeMotion,
                                    onCommitSuccess = {
                                        motionController.setHorizontalSwipePause(coordinator, active = false, immediate = false)
                                        latestOnSwipeLeft(activePhoto)
                                    }
                                )
                            }
                            ReleaseAction.COMMIT_UP -> {
                                val launchMode = decision.launch ?: TrashLaunchMode.UP_FLICK
                                if (launchMode == TrashLaunchMode.UP_FLICK) {
                                    HapticFeedback.tick(context)
                                }
                                trashPullState?.floatValue = 1f
                                trashThresholdState?.value = true
                                motionController.setHorizontalSwipePause(coordinator, active = false, immediate = true)
                                val (nextTarget, nextHasPrev) = resolveTargetAfterCommit(
                                    latestPhotos, activePhoto.id, ReleaseAction.COMMIT_UP
                                )

                                val validBounds = latestFrontBoundsRef[0]?.takeIf {
                                    it.photoId == activePhoto.id && it.batchGeneration == activeBatchGen
                                }
                                val cardCenter = validBounds?.outerInRoot?.center
                                    ?: Offset(latestScreenW * 0.5f, latestScreenH * 0.5f)

                                val pull = if (launchMode == TrashLaunchMode.DOWN_SLINGSHOT) {
                                    activeMotion.downPull.floatValue
                                } else {
                                    DeckTrashArcModel.dragTrashPull(dx, dy, vThresh)
                                }
                                val targetCenter = latestTrashAnchorProvider?.invoke()
                                    ?.resolveAtPull(pull, latestDensity)
                                    ?.let { Offset(it.first, it.second) }
                                    ?: latestTrashTargetProvider()
                                    ?: Offset(latestScreenW * 0.88f, latestScreenH * 0.08f)

                                val pose = if (launchMode == TrashLaunchMode.DOWN_SLINGSHOT) {
                                    val sc = DownSlingGestureModel.downDragScale(pull)
                                    ReleasePose(
                                        translationX = activeMotion.currentOffsetX,
                                        translationY = activeMotion.currentOffsetY,
                                        scaleX = sc,
                                        scaleY = sc,
                                        rotationX = DownSlingGestureModel.downDragTiltXDegrees(pull),
                                        rotationY = 0f,
                                        rotationZ = DownSlingGestureModel.downDragRotationZDegrees(finalRawDx, downThresholdNow, pull),
                                        pull = pull,
                                        rawDx = finalRawDx
                                    )
                                } else {
                                    val sc = DeckTrashArcModel.dragScale(pull)
                                    ReleasePose(
                                        translationX = dx,
                                        translationY = dy,
                                        scaleX = sc,
                                        scaleY = sc,
                                        rotationX = DeckTrashArcModel.dragTiltXDegrees(pull),
                                        rotationY = 0f,
                                        rotationZ = (dx * 0.02f) + pull * 4.5f,
                                        pull = pull,
                                        rawDx = finalRawDx
                                    )
                                }
                                val bottomMarginPx = if (launchMode == TrashLaunchMode.DOWN_SLINGSHOT) {
                                    val originY = stageOriginInRoot?.y ?: 0f
                                    val cardBottomInStage = (validBounds?.outerInRoot?.bottom ?: (originY + stageHeightRef[0] * 0.8f)) - originY
                                    (stageHeightRef[0] - (cardBottomInStage + pose.translationY)).coerceAtLeast(0f)
                                } else 0f

                                val arc = DeckTrashArcModel.captureTrashFlight(
                                    pose = pose,
                                    targetX = targetCenter.x - cardCenter.x,
                                    targetY = targetCenter.y - cardCenter.y,
                                    vx = vx,
                                    vy = vy,
                                    mode = launchMode,
                                    density = latestDensity,
                                    bottomMarginPx = bottomMarginPx
                                )
                                val simpleNow = latestRenderPolicy.style == MotionStyle.SIMPLE
                                val arcDurationMs = if (simpleNow) 150 else arc.durationMillis
                                activeMotion.trashArcStart = arc
                                activeMotion.resetDownGestureState()
                                coordinator.commitTrashArc(
                                    arcProgress = activeMotion.trashArcProgress,
                                    animDepthProgress = activeMotion.depthProgress,
                                    depthSpring = depthRiseSpring,
                                    durationMillis = arcDurationMs,
                                    targetPhotoId = nextTarget?.id,
                                    targetHasPrev = nextHasPrev,
                                    directMotion = activeMotion,
                                    onArcImpact = {
                                        HapticFeedback.heavy(context)
                                        trashPullState?.floatValue = 0f
                                        trashThresholdState?.value = false
                                        latestOnTrashArcImpact()
                                    },
                                    onCommitSuccess = {
                                        latestOnSwipeUp(activePhoto)
                                    }
                                )
                            }
                            ReleaseAction.BOUNCE -> {
                                activeMotion.hasTriggeredThresholdHaptic = false
                                val visX = activeMotion.currentOffsetX
                                val visY = activeMotion.currentOffsetY
                                activeMotion.resetDownGestureState()
                                trashPullState?.floatValue = 0f
                                trashThresholdState?.value = false
                                coordinator.bounceBack(
                                    softSpring = softSpring,
                                    animDepthProgress = activeMotion.depthProgress,
                                    animOffsetX = activeMotion.offsetX,
                                    animOffsetY = activeMotion.offsetY,
                                    startOffsetX = visX,
                                    startOffsetY = visY,
                                    directMotion = activeMotion,
                                    onBounceComplete = {
                                        motionController.setHorizontalSwipePause(coordinator, active = false, immediate = false)
                                    }
                                )
                            }
                        }
                        return@awaitEachGesture
                    }

                    // 3B. 非拖拽纯点击（支持左滑后毫秒级秒开大图 + 135ms 极速双击放大，且绝不阻塞下一次立即拖拽）
                    motionController.setHorizontalSwipePause(coordinator, active = false, immediate = true)
                    if (longPressed || upConsumedByChild || gestureCanceled || !latestGesturesEnabled || latestVortexActive) {
                        return@awaitEachGesture
                    }

                    val layout = stageLayoutRef[0]
                    val rootTap = layout?.localToRoot(lastChangePos)
                    val cardBounds = if (wasFlushed) {
                        null
                    } else {
                        latestFrontBoundsRef[0]?.takeIf {
                            it.photoId == activePhoto.id && it.batchGeneration == activeBatchGen
                        }
                    }
                    val hitCard = when {
                        cardBounds != null && rootTap != null -> cardBounds.outerInRoot.inflate(16f).contains(rootTap)
                        else -> true // 刚抢先落定新图时允许直接打开，不因旧图 bounds 误拦截
                    }
                    if (!hitCard) return@awaitEachGesture

                    val isDoubleTap = lastTapPhotoId == activePhoto.id &&
                        (downTimeMs - lastTapUpUptimeMs) in 0L..doubleTapWindowMs &&
                        (upUptimeMs - downTimeMs) <= 250L &&
                        (lastChangePos - lastTapStagePos).getDistance() <= doubleTapSlopPx

                    if (isDoubleTap) {
                        pendingTapJob?.cancel()
                        pendingTapJob = null
                        lastTapPhotoId = -1L

                        val focus = if (cardBounds != null && rootTap != null &&
                            cardBounds.innerInRoot.width > 1f && cardBounds.innerInRoot.height > 1f
                        ) {
                            val inner = cardBounds.innerInRoot
                            val f = mapInnerPointToImageFocus(
                                localX = rootTap.x - inner.left,
                                localY = rootTap.y - inner.top,
                                sourceAspectRatio = cardBounds.imageRatio,
                                innerWidth = inner.width,
                                innerHeight = inner.height
                            )
                            Offset(f.x, f.y)
                        } else {
                            Offset(0.5f, 0.5f)
                        }
                        if (latestBatchGeneration == activeBatchGen &&
                            latestPhotos.getOrNull(latestIndex)?.id == activePhoto.id
                        ) {
                            latestOnDoubleClickPhoto(activePhoto, focus, cardBounds?.toViewerSource())
                        }
                    } else {
                        pendingTapJob?.cancel()
                        lastTapPhotoId = activePhoto.id
                        lastTapUpUptimeMs = upUptimeMs
                        lastTapStagePos = lastChangePos

                        val tappedPhoto = activePhoto
                        val tappedBounds = cardBounds
                        pendingTapJob = coroutineScope.launch {
                            delay(doubleTapWindowMs)
                            // 若用户已再次落指（准备双击或极速左/右滑），绝不抢开大图，彻底杜绝大图与底层划卡并发穿透
                            if (isPointerPressed) return@launch
                            lastTapPhotoId = -1L
                            if (!latestVortexActive &&
                                latestGesturesEnabled &&
                                !coordinator.isDragging &&
                                !coordinator.isCommittingSwipe &&
                                latestBatchGeneration == activeBatchGen &&
                                latestPhotos.getOrNull(latestIndex)?.id == tappedPhoto.id
                            ) {
                                val resolvedBounds = (tappedBounds ?: latestFrontBoundsRef[0])?.takeIf {
                                    it.photoId == tappedPhoto.id && it.batchGeneration == activeBatchGen
                                }
                                latestOnClickPhoto(tappedPhoto, resolvedBounds?.toViewerSource())
                            }
                        }
                    }
                }
            }
            .padding(horizontal = horizontalPaddingDp),
        contentAlignment = Alignment.Center
    ) {
        val promotedId = motionController.promotedPhotoId
        val promotedRoleOffset = when {
            promotedId != null && promotedId == nextPhoto?.id -> 1
            promotedId != null && promotedId == thirdPhoto?.id -> 2
            promotedId != null && promotedId == fourthPhoto?.id -> 3
            promotedId != null && promotedId == prevPhoto?.id -> -1
            else -> 0
        }
        val promotedFallbackMotion = remember(promotedId) {
            promotedId?.let { DeckCardMotionState(it) }
        }
        val activeFrontMotion = when {
            promotedRoleOffset != 0 && promotedId != null ->
                motionController.motionPool[promotedId] ?: promotedFallbackMotion ?: motion
            else -> motion
        }
        val activeFrontHasPrev = when (promotedRoleOffset) {
            1, 2, 3 -> true
            -1 -> (currentIndex - 1) > 0
            else -> prevPhoto != null
        }
        val showCompletionPreview = completionCardPreview != null && when (promotedRoleOffset) {
            0 -> nextPhoto == null
            1 -> thirdPhoto == null
            2 -> fourthPhoto == null
            3 -> currentIndex + 4 >= photos.size
            else -> false
        }

        // 末卡底层液态玻璃结算卡实时预显：当滑到批次最后一张 (nextPhoto == null 或抢滑预显末卡) 时，
        // 随左滑/上滑 1:1 跟手淡入、上浮推进，并仅在圆角玻璃容器内部对内容施加 TileMode.DECAL 柔焦对焦，
        // 彻底杜绝 CLAMP 拉伸卡片白边造成的四边白条，卡片飞出瞬间与正式结算卡像素级零跳变原地接管
        if (showCompletionPreview) {
            DeckCompletionPreviewLayer(
                activeFrontMotion = activeFrontMotion,
                flushedPhotoId = motionController.flushedPhotoId,
                currentPhotoId = currentPhoto.id,
                promotedRoleOffset = promotedRoleOffset,
                trashPullState = trashPullState,
                density = density,
                vortexBloomProgress = vortexBloomProgress,
                completionCardPreview = completionCardPreview!!
            )
        }

        val depthGraph = if (!isSimpleMode && Build.VERSION.SDK_INT >= 31 &&
            (BuildConfig.DECK_CARD_GRAPH || BuildConfig.DECK_CARD_COMPARE && CardGraphTrial.enabled.value) &&
            LocalView.current.isHardwareAccelerated
        ) remember { DeckDepthGraph() } else null
        val grouped = if (Build.VERSION.SDK_INT >= 31 && depthGraph != null) {
            val rear = listOfNotNull(nextPhoto, thirdPhoto, fourthPhoto)
            if (canGroupDepthCards(promotedRoleOffset, isVortexActive, rear)) {
                rear.map { item ->
                    key(item.id) {
                        val node = remember(depthGraph) { depthGraph.Card(item.id) }
                        DisposableEffect(node) { onDispose { node.release() } }
                        node
                    }
                }
            } else emptyList()
        } else emptyList()

        val blurResumeEpochProvider: () -> Int = remember(backdropState) {
            { backdropState?.resumeEpoch ?: 0 }
        }
        for ((role, photo) in layers) key(photo.id) {
            // The same card moves between layers; its loaded painter stays alive at handoff.
            val isFront = role == DeckRole.FRONT
            val baseSlot = when (role) {
                DeckRole.PREVIOUS_2 -> -2
                DeckRole.PREVIOUS -> -1
                DeckRole.FRONT -> 0
                DeckRole.NEXT -> 1
                DeckRole.THIRD -> 2
                DeckRole.FOURTH -> 3
            }
            val visualSlot = baseSlot - promotedRoleOffset
            val isVisualFront = visualSlot == 0

            val groupedCard = grouped.getOrNull(visualSlot - 1)
            val layerModifier = if (Build.VERSION.SDK_INT >= 31 && groupedCard != null) {
                groupedCard.capture
            } else Modifier.deckRoleLayerTransform(
                role = role,
                photo = photo,
                visualSlot = visualSlot,
                promotedRoleOffset = promotedRoleOffset,
                currentPhotoId = currentPhoto.id,
                activeFrontMotion = activeFrontMotion,
                controller = motionController,
                hiddenBaseOffset = hiddenBaseOffset,
                verticalThreshold = verticalThreshold,
                density = density,
                vortexBloomProgress = vortexBloomProgress,
                flattenVortexCards = flattenVortexCards,
                latestVortexActiveProvider = latestVortexActiveProvider,
                simpleMode = isSimpleMode,
                downThresholdPx = DownSlingGestureModel.downThresholdPx(stageHeightRef[0], density.density),
                scatter = scatterPoseOf(photo.id)
            )
            val onPhotoLoadedCallback = remember(onPhotoLoad, photo.id) {
                onPhotoLoad?.let { callback -> { succeeded: Boolean -> callback(photo.id, succeeded) } }
            }
            val onInteractiveDrawCallback = remember(onInteractiveDraw, photo.id) {
                onInteractiveDraw?.let { callback -> { callback(photo.id) } }
            }
            val isExitingLeft = motionController.exitingLeftPhotoId == photo.id
            val isSettlingReturn = motionController.settlingReturnPhotoId == photo.id
            val cardGeometrySlot = remember(photo.id) { DeckCardGeometrySlot() }
            val isViewingThisCard = isFront && viewingPhotoId == photo.id && viewerHasSourceBounds
            val cardPaperAlphaProvider: () -> Float = if (isViewingThisCard) {
                { stagePaperAlphaForViewerProgress(viewerProgressProvider()) }
            } else {
                FullPaperAlpha
            }
            val lockCardGeometry = isFront && (
                isPointerDraggingState.value ||
                    activeFrontMotion.returnStart != null ||
                    activeFrontMotion.trashArcStart != null ||
                    isViewingThisCard
                )
            Box(
                modifier = Modifier.fillMaxWidth().zIndex(role.ordinal.toFloat()).then(layerModifier),
                contentAlignment = Alignment.Center
            ) {
                val useMovingCardCache = !isSimpleMode && !isViewingThisCard &&
                    ((isFront && motion.returnStart == null) || isExitingLeft)
                val softShadowLevelProvider: () -> Float = if (isSimpleMode) {
                    ZeroSoftShadowLevel
                } else if (useMovingCardCache) {
                    // 移动主卡与左飞卡恒定为 1.0 满幅柔和阴影，零状态读取保证 MovingCardLayer 离屏缓存全程不失效
                    FullSoftShadowLevel
                } else {
                    {
                        computeDeckRoleSoftShadowLevel(
                            visualSlot = visualSlot,
                            photoId = photo.id,
                            currentPhotoId = currentPhoto.id,
                            promotedRoleOffset = promotedRoleOffset,
                            activeFrontMotion = activeFrontMotion,
                            controller = motionController
                        )
                    }
                }
                val mayNeedDepthBlur = !isSimpleMode && renderPolicy.allowDepthBlur &&
                    (visualSlot >= 1 || (visualSlot == 0 && activeFrontHasPrev))
                DeckCard(
                    photo = photo,
                    showFileSize = showFileSize,
                    isFront = isFront,
                    isLivePressingExternal = motionController.livePressingPhotoId == photo.id,
                    isVortexActive = isFront && isVortexActive,
                    hideRimStroke = hideVortexRims,
                    enableTrashGlow = isVisualFront,
                    mayNeedDepthBlur = mayNeedDepthBlur,
                    softShadowLevel = softShadowLevelProvider,
                    blurResumeEpoch = blurResumeEpochProvider,
                    smoothOutline = !isSimpleMode && (isFront || isExitingLeft || isSettlingReturn),
                    cacheFixedBlur = !isSimpleMode && (visualSlot == 2 || (visualSlot == 3 && !isVortexActive)) && photo.canReuseDeckBitmap(),
                    cacheVortexBlur = !isSimpleMode && visualSlot == 1 && isVortexActive && photo.canReuseDeckBitmap(),
                    depthLayer = if (Build.VERSION.SDK_INT >= 31) groupedCard?.depth(visualSlot >= 2) else null,
                    cacheMovingCard = useMovingCardCache,
                    deferImage = role == DeckRole.FOURTH && promotedRoleOffset == 0 && (isVortexActive || !gesturesEnabled),
                    showLoadingSurface = photo.id in startupPlaceholderIds,
                    lockGeometry = lockCardGeometry,
                    paperFrameAlphaProvider = cardPaperAlphaProvider,
                    geometrySlot = cardGeometrySlot,
                    onImageLoaded = onPhotoLoadedCallback,
                    onInteractiveDraw = onInteractiveDrawCallback?.takeIf {
                        isFront && gesturesEnabled && !isVortexActive && photo.id !in startupPlaceholderIds
                    },
                    modifier = deckVisualFrontCardModifier(
                        isVisualFront = isVisualFront,
                        isFront = isFront,
                        photoId = photo.id,
                        batchGeneration = batchGeneration,
                        isVortexActive = isVortexActive,
                        activeFrontMotion = activeFrontMotion,
                        activeFrontHasPrev = activeFrontHasPrev,
                        horizontalThreshold = horizontalThreshold,
                        verticalThreshold = verticalThreshold,
                        geometrySlot = cardGeometrySlot,
                        frontRestingBoundsRef = frontRestingBoundsRef
                    ),
                    // 卡片主体单击/双击/长按已由外层稳定统一手势层零延迟接管；徽标继续独立隔离交互
                    enableGestures = false,
                    enableBadgeGestures = gesturesEnabled && photo.id !in startupPlaceholderIds &&
                        isFront && activeFrontMotion.returnStart == null && activeFrontMotion.trashArcStart == null,
                    trashGlowAlpha = {
                        computeDeckRoleTrashGlowAlpha(
                            isVisualFront = isVisualFront,
                            activeFrontMotion = activeFrontMotion,
                            densityPx = density.density,
                            verticalThreshold = verticalThreshold
                        )
                    },
                    depthBlurRadiusDp = {
                        if (!renderPolicy.allowDepthBlur) 0f else computeDeckRoleDepthBlurDp(
                            visualSlot = visualSlot,
                            photoId = photo.id,
                            currentPhotoId = currentPhoto.id,
                            promotedRoleOffset = promotedRoleOffset,
                            isVortexActive = isVortexActive,
                            activeFrontMotion = activeFrontMotion,
                            controller = motionController,
                            vortexBloomProgress = vortexBloomProgress
                        )
                    },
                    depthScrimAlpha = {
                        computeDeckRoleDepthScrimAlpha(
                            visualSlot = visualSlot,
                            photoId = photo.id,
                            currentPhotoId = currentPhoto.id,
                            promotedRoleOffset = promotedRoleOffset,
                            activeFrontMotion = activeFrontMotion,
                            controller = motionController
                        )
                    }
                )
            }
        }
        if (Build.VERSION.SDK_INT >= 31 && depthGraph != null && grouped.isNotEmpty()) {
            Box(
                Modifier.matchParentSize()
                    .zIndex(DeckRole.NEXT.ordinal + 0.5f)
                    .then(
                        depthGraph.stack(
                            grouped, currentPhoto.id, activeFrontMotion, motionController, vortexBloomProgress,
                            scatterPoseProvider = scatterPoseOf,
                            simpleMode = isSimpleMode
                        )
                    )
            )
        }
    }
}
