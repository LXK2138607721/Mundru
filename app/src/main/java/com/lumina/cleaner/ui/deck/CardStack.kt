package com.lumina.cleaner.ui.deck

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.lumina.cleaner.core.model.PhotoDisplayAspectCache
import com.lumina.cleaner.core.model.PhotoItem
import com.lumina.cleaner.core.util.HapticFeedback
import com.lumina.cleaner.core.util.MundruPerfTrace
import com.lumina.cleaner.ui.glass.LiquidBackdropState
import com.lumina.cleaner.ui.viewer.PhotoTransform
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

private enum class DeckRole { FOURTH, THIRD, NEXT, FRONT, PREVIOUS, PREVIOUS_2 }

enum class CardSwipeAction {
    KEEP,
    DELETE
}

// 稳定对象复用（解决 G5：避免在每帧 graphicsLayer 中重复分配 Shape）
private val CardCornerShape = RoundedCornerShape(24.dp)

@Stable
private class DeckCardMotionState(val photoId: Long) {
    val offsetX = Animatable(0f)
    val offsetY = Animatable(0f)
    val depthProgress = Animatable(0f)
    val returnProgress = Animatable(0f)
    val trashArcProgress = Animatable(0f)
    var returnStart by mutableStateOf<DeckReturnStart?>(null)
    var trashArcStart by mutableStateOf<DeckTrashArcStart?>(null)
    var hasTriggeredThresholdHaptic: Boolean = false
}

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
    onClickPhoto: (PhotoItem, Rect?) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
    onDoubleClickPhoto: (PhotoItem, Offset, Rect?) -> Unit = { photo, _, bounds -> onClickPhoto(photo, bounds) },
    showFileSize: Boolean = false,
    trashTargetInRootProvider: () -> Offset? = { null },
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
    onInteractiveDraw: ((photoId: Long) -> Unit)? = null
) {
    if (photos.isEmpty() || currentIndex >= photos.size) {
        return
    }

    val context = LocalContext.current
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
    val thirdPhoto = photos.getOrNull(currentIndex + 2)
    val fourthPhoto = photos.getOrNull(currentIndex + 3)

    // 动效承载池与跨帧抢滑状态：彻底消除在 remember 内写状态与单槽覆盖导致的漏绑
    val motionPool = remember { HashMap<Long, DeckCardMotionState>() }
    var flushedPhotoId by remember { mutableStateOf<Long?>(null) }
    var promotedPhotoId by remember { mutableStateOf<Long?>(null) }
    var livePressingPhotoId by remember { mutableStateOf<Long?>(null) }

    var exitingLeftPhotoId by remember { mutableStateOf<Long?>(null) }
    val exitingLeftOffsetX = remember { Animatable(0f) }
    val exitingLeftSnappedRef = remember { booleanArrayOf(true) }
    val exitingLeftFallbackXRef = remember { floatArrayOf(0f) }
    val exitingLeftJobRef = remember { arrayOfNulls<Job>(1) }

    // 连续快速右滑立即抢断时的纯视觉收尾：前卡消化残余入场偏移、旧卡平滑沉入第二层（绝不延迟或阻塞手势）
    var settlingReturnPhotoId by remember { mutableStateOf<Long?>(null) }
    var settlingReturnStart by remember { mutableStateOf<DeckReturnCardMetrics?>(null) }
    val settlingReturnProgress = remember { Animatable(1f) }
    val settlingReturnJobRef = remember { arrayOfNulls<Job>(1) }
    var incomingReturnPhotoId by remember { mutableStateOf<Long?>(null) }
    val incomingReturnOffsetX = remember { Animatable(0f) }
    val incomingReturnJobRef = remember { arrayOfNulls<Job>(1) }

    fun acquireFreshMotion(photoId: Long): DeckCardMotionState =
        DeckCardMotionState(photoId).also { motionPool[photoId] = it }

    val motion = remember(currentPhoto.id) {
        motionPool[currentPhoto.id]
            ?: DeckCardMotionState(currentPhoto.id).also { motionPool[currentPhoto.id] = it }
    }

    val stageLayoutRef = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val frontRestingBoundsRef = remember(currentPhoto.id) { arrayOfNulls<Rect>(1) }

    // 生产环境手势协同器：持有真实生命周期，管理双动画协调、照片身份守卫、无缝打断与景深连续过渡
    val coordinator = remember { DeckGestureCoordinator(coroutineScope) }

    // 通过 rememberUpdatedState 提供最新状态给永不重启的 pointerInput(Unit)
    val latestPhotos by rememberUpdatedState(photos)
    val latestIndex by rememberUpdatedState(currentIndex)
    val latestMotion by rememberUpdatedState(motion)
    val latestFrontBoundsRef by rememberUpdatedState(frontRestingBoundsRef)
    val latestTrashTargetProvider by rememberUpdatedState(trashTargetInRootProvider)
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
    val flattenVortexCards = MundruPerfTrace.flattenVortexCards
    val hideVortexRims: () -> Boolean = remember(flattenVortexCards) {
        { flattenVortexCards && latestVortexActive }
    }
    val latestGesturesEnabled by rememberUpdatedState(gesturesEnabled)

    fun cancelExitingLeftGlide() {
        exitingLeftJobRef[0]?.cancel()
        exitingLeftJobRef[0] = null
        exitingLeftPhotoId = null
        exitingLeftSnappedRef[0] = true
    }

    fun startExitingLeftGlide(photoId: Long, fromOffsetX: Float) {
        exitingLeftJobRef[0]?.cancel()
        exitingLeftPhotoId = photoId
        exitingLeftFallbackXRef[0] = fromOffsetX
        exitingLeftSnappedRef[0] = false
        val targetOff = latestHiddenBaseOffset - 24f
        val durationMs = DeckDepthModel.computeInterruptedLeftExitDurationMs(fromOffsetX, targetOff)
        exitingLeftJobRef[0] = coroutineScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                exitingLeftOffsetX.snapTo(fromOffsetX)
                exitingLeftSnappedRef[0] = true
                exitingLeftOffsetX.animateTo(
                    targetValue = targetOff,
                    animationSpec = tween(durationMillis = durationMs, easing = FastOutLinearInEasing)
                )
                if (exitingLeftPhotoId == photoId) {
                    exitingLeftPhotoId = null
                }
            } catch (_: CancellationException) {
            }
        }
    }

    fun cancelSettlingReturn() {
        settlingReturnJobRef[0]?.cancel()
        settlingReturnJobRef[0] = null
        settlingReturnPhotoId = null
        settlingReturnStart = null
    }

    fun startSettlingReturn(photoId: Long, fromFrame: DeckReturnCardMetrics, returnProgress: Float) {
        settlingReturnJobRef[0]?.cancel()
        settlingReturnPhotoId = photoId
        settlingReturnStart = fromFrame
        val durationMs = DeckReturnModel.computeInterruptedReturnSettleDurationMs(returnProgress)
        settlingReturnJobRef[0] = coroutineScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                settlingReturnProgress.snapTo(0f)
                settlingReturnProgress.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = durationMs, easing = FastOutSlowInEasing)
                )
                if (settlingReturnPhotoId == photoId) {
                    settlingReturnPhotoId = null
                    settlingReturnStart = null
                }
            } catch (_: CancellationException) {
            }
        }
    }

    fun cancelIncomingReturnSettle() {
        incomingReturnJobRef[0]?.cancel()
        incomingReturnJobRef[0] = null
        incomingReturnPhotoId = null
    }

    fun startIncomingReturnSettle(photoId: Long, fromOffsetX: Float, returnProgress: Float) {
        incomingReturnJobRef[0]?.cancel()
        if (abs(fromOffsetX) < 1f) {
            incomingReturnPhotoId = null
            return
        }
        incomingReturnPhotoId = photoId
        val durationMs = DeckReturnModel.computeInterruptedReturnSettleDurationMs(returnProgress)
        incomingReturnJobRef[0] = coroutineScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                incomingReturnOffsetX.snapTo(fromOffsetX)
                incomingReturnOffsetX.animateTo(
                    targetValue = 0f,
                    animationSpec = tween(durationMillis = durationMs, easing = FastOutSlowInEasing)
                )
                if (incomingReturnPhotoId == photoId) {
                    incomingReturnPhotoId = null
                }
            } catch (_: CancellationException) {
            }
        }
    }

    // 仅在卡片真正逼近顶栏（上滑拖拽 / 神灯吸入弧线）或顶部氛围流光渐变时驱动液态玻璃 120fps 实时折射；
    // 纯水平左/右滑卡时卡片始终位于顶栏下方，零无效顶栏 AGSL+Blur 重绘与 getImageFilter 洪峰。
    val horizontalPauseSettleJobRef = remember { arrayOfNulls<Job>(1) }
    fun setHorizontalSwipePause(active: Boolean, immediate: Boolean = false) {
        val state = horizontalOnlySwipeState ?: return
        horizontalPauseSettleJobRef[0]?.cancel()
        horizontalPauseSettleJobRef[0] = null
        if (active) {
            if (!state.value) state.value = true
        } else if (immediate) {
            if (state.value) state.value = false
        } else if (state.value) {
            // 连续极速左滑期间（间隔 <260ms）保持状态稳定不翻动，彻底消除每张切卡帧切换 drawLayer/drawContent 造成的 2.7ms Draw 尖峰；
            // 停手 260ms 后静默恢复一次底图录制即归零静息。
            horizontalPauseSettleJobRef[0] = coroutineScope.launch {
                delay(260L)
                if (!coordinator.isDragging && !coordinator.isCommittingSwipe) {
                    state.value = false
                }
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            horizontalPauseSettleJobRef[0]?.cancel()
            horizontalPauseSettleJobRef[0] = null
            exitingLeftJobRef[0]?.cancel()
            exitingLeftJobRef[0] = null
            settlingReturnJobRef[0]?.cancel()
            settlingReturnJobRef[0] = null
            incomingReturnJobRef[0]?.cancel()
            incomingReturnJobRef[0] = null
            horizontalOnlySwipeState?.value = false
        }
    }

    LaunchedEffect(isVortexActive) {
        if (isVortexActive) {
            promotedPhotoId = null
            flushedPhotoId = null
            cancelExitingLeftGlide()
            cancelSettlingReturn()
            cancelIncomingReturnSettle()
            coordinator.clearPendingHandoff()
        }
    }

    val batchHeadId = photos.firstOrNull()?.id
    LaunchedEffect(batchHeadId) {
        cancelSettlingReturn()
        cancelIncomingReturnSettle()
    }

    DisposableEffect(backdropState, motion, ambientMotionSignal) {
        backdropState?.bindMotionSignal {
            val upwardY = motion.offsetY.value.let { if (it < -6f) it else 0f }
            val arcP = motion.trashArcProgress.value * 100f
            val ambientP = ambientMotionSignal?.invoke() ?: 0f
            upwardY + arcP + ambientP
        }
        onDispose {
            backdropState?.bindMotionSignal(null)
        }
    }

    // 照片身份与跨帧抢滑同步守卫：仅当协调器交接已追平且无进行中抢滑时绑定新顶卡，绝不打断已抢先启动的新手势
    LaunchedEffect(currentPhoto.id, photos) {
        val resetNeeded = coordinator.onCompositionSynced(currentPhoto.id) { id ->
            photos.any { it.id == id }
        }
        val promoted = promotedPhotoId
        if (promoted == currentPhoto.id || (promoted != null && photos.none { it.id == promoted })) {
            promotedPhotoId = null
        }
        if (promotedPhotoId == null && flushedPhotoId != null && flushedPhotoId != currentPhoto.id) {
            flushedPhotoId = null
        } else if (flushedPhotoId != null && photos.none { it.id == flushedPhotoId }) {
            flushedPhotoId = null
        }
        val exiting = exitingLeftPhotoId
        if (exiting != null && photos.none { it.id == exiting }) {
            cancelExitingLeftGlide()
        }
        val settling = settlingReturnPhotoId
        if (settling != null && photos.none { it.id == settling }) {
            cancelSettlingReturn()
        }
        val incoming = incomingReturnPhotoId
        if (incoming != null && photos.none { it.id == incoming }) {
            cancelIncomingReturnSettle()
        }
        motionPool.keys.retainAll { id ->
            id == currentPhoto.id || id == promotedPhotoId || id == coordinator.currentPhotoId
        }
        if (resetNeeded) {
            motion.hasTriggeredThresholdHaptic = false
            trashPullState?.floatValue = 0f
            trashThresholdState?.value = false
            setHorizontalSwipePause(active = false, immediate = false)
        }
    }

    fun nextLayerMetricsFor(targetMotion: DeckCardMotionState, keepSettled: Boolean): DeckDepthMetrics {
        if (keepSettled) {
            // 上一张已被同步打断提交但重组尚未落帧，保持第二层处于 1.0 清晰就位态，杜绝 1 帧闪回模糊
            return DeckDepthModel.interpolateSecondLayer(1f)
        }
        return targetMotion.returnStart?.let {
            DeckReturnModel.nextLayer(targetMotion.returnProgress.value, it.depth)
        } ?: DeckDepthModel.interpolateSecondLayer(targetMotion.depthProgress.value)
    }

    fun currentDragTrashPull(targetMotion: DeckCardMotionState = motion): Float {
        if (targetMotion.returnStart != null || targetMotion.trashArcStart != null) return 0f
        return DeckTrashArcModel.dragTrashPull(targetMotion.offsetX.value, targetMotion.offsetY.value, verticalThreshold)
    }

    fun GraphicsLayerScope.applyFrontMotionTransform(targetMotion: DeckCardMotionState) {
        val returning = targetMotion.returnStart
        val trashing = targetMotion.trashArcStart
        val incomingExtraX = if (incomingReturnPhotoId == targetMotion.photoId) incomingReturnOffsetX.value else 0f
        when {
            returning != null -> {
                val frame = DeckReturnModel.currentCard(targetMotion.returnProgress.value, returning, density.density)
                scaleX = frame.scale
                scaleY = frame.scale
                translationX = frame.x + incomingExtraX
                translationY = frame.y
                rotationZ = frame.rotation
                rotationX = 0f
                alpha = 1f
            }
            trashing != null -> {
                val frame = DeckTrashArcModel.frameAt(targetMotion.trashArcProgress.value, trashing, density.density)
                scaleX = frame.scaleX
                scaleY = frame.scaleY
                translationX = frame.x + incomingExtraX * (1f - targetMotion.trashArcProgress.value)
                translationY = frame.y
                rotationZ = frame.rotationZ
                rotationX = 0f
                alpha = frame.alpha
            }
            else -> {
                val pull = DeckTrashArcModel.dragTrashPull(
                    targetMotion.offsetX.value,
                    targetMotion.offsetY.value,
                    verticalThreshold
                )
                val bloom = vortexBloomProgress().coerceIn(0f, 1f)
                if (bloom < 1f) {
                    // 严格单调舒展（0.86x -> 1.000x，绝不过冲变大再回缩抖动）
                    val s = 0.86f + 0.14f * bloom
                    scaleX = s
                    scaleY = s
                    translationX = targetMotion.offsetX.value
                    translationY = targetMotion.offsetY.value
                    rotationZ = if (MundruPerfTrace.alignVortexCards) 0f else -4f * (1f - bloom)
                    rotationX = 0f
                    alpha = (bloom / 0.28f).coerceIn(0f, 1f)
                } else {
                    scaleX = 1f
                    scaleY = 1f
                    translationX = targetMotion.offsetX.value + incomingExtraX
                    translationY = targetMotion.offsetY.value
                    cameraDistance = 14f * density.density
                    rotationX = DeckTrashArcModel.dragTiltXDegrees(pull)
                    rotationZ = when {
                        pull > 0.05f -> (targetMotion.offsetX.value * 0.02f) + pull * 4.5f
                        targetMotion.offsetX.value < 0f -> targetMotion.offsetX.value * 0.035f
                        else -> targetMotion.offsetX.value * 0.012f
                    }
                    alpha = 1f
                }
            }
        }
    }

    // Start the front request first, while keeping the visual order of the depth layers.
    val layers = listOfNotNull(
        DeckRole.FRONT to currentPhoto,
        nextPhoto?.let { DeckRole.NEXT to it },
        thirdPhoto?.let { DeckRole.THIRD to it },
        fourthPhoto?.let { DeckRole.FOURTH to it },
        prevPhoto?.let { DeckRole.PREVIOUS to it },
        prev2Photo?.takeIf { promotedPhotoId != null && promotedPhotoId == prevPhoto?.id }?.let { DeckRole.PREVIOUS_2 to it }
    )

    Box(
        modifier = modifier
            .fillMaxSize()
            .onGloballyPositioned { stageLayoutRef[0] = it }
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
                    if (latestVortexActive || !latestGesturesEnabled) return@awaitEachGesture
                    val downTimeMs = down.uptimeMillis
                    val downPos = down.position

                    // 1. 解析当前触控应绑定的目标照片：覆盖「提交收尾打断」「自然提交刚完成但未重组」「稳态」三分支
                    val photosNow = latestPhotos
                    val idxNow = latestIndex
                    if (photosNow.isEmpty() || idxNow >= photosNow.size) return@awaitEachGesture

                    var activePhoto: PhotoItem
                    var activeMotion: DeckCardMotionState
                    var activeHasPrev: Boolean
                    var wasFlushed = false

                    if (coordinator.isCommittingSwipe) {
                        val oldId = coordinator.currentPhotoId
                        val oldMotion = motionPool[oldId]
                        val oldOffsetX = oldMotion?.offsetX?.value ?: 0f
                        val oldReturnStart = oldMotion?.returnStart
                        val oldReturnP = oldMotion?.returnProgress?.value ?: 1f
                        val flushed = coordinator.flushCommitWithTarget() ?: return@awaitEachGesture
                        if (flushed.direction == ReleaseAction.COMMIT_LEFT &&
                            oldOffsetX > -(latestScreenW - latestPadPx) + 24f
                        ) {
                            startExitingLeftGlide(flushed.fromPhotoId, oldOffsetX)
                        } else if (flushed.direction == ReleaseAction.COMMIT_RIGHT &&
                            oldReturnStart != null &&
                            oldReturnP < 0.98f
                        ) {
                            // 立即跟手抢断右滑，同时用纯视觉短时缓动消化旧卡沉降与新卡残余入场位移，杜绝瞬移跳帧与断触
                            val oldFrame = DeckReturnModel.currentCard(oldReturnP, oldReturnStart, latestDensity)
                            startSettlingReturn(flushed.fromPhotoId, oldFrame, oldReturnP)
                            val incomingX = DeckReturnModel.previousX(
                                oldReturnP,
                                latestHiddenBaseOffset + oldReturnStart.x,
                                oldReturnStart.vx
                            )
                            flushed.targetPhotoId?.let { startIncomingReturnSettle(it, incomingX, oldReturnP) }
                        }
                        val targetId = flushed.targetPhotoId ?: return@awaitEachGesture
                        val expectedPhoto = photosNow.firstOrNull { it.id == targetId } ?: return@awaitEachGesture

                        val freshMotion = acquireFreshMotion(expectedPhoto.id)
                        flushedPhotoId = if (flushed.direction == ReleaseAction.COMMIT_RIGHT) null else flushed.fromPhotoId
                        promotedPhotoId = expectedPhoto.id
                        coordinator.bindPhoto(expectedPhoto.id)
                        trashPullState?.floatValue = 0f
                        trashThresholdState?.value = false
                        setHorizontalSwipePause(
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
                            motionPool[expectedPhoto.id] ?: acquireFreshMotion(expectedPhoto.id)
                        } else {
                            acquireFreshMotion(expectedPhoto.id)
                        }
                        flushedPhotoId = if (handoffDir == ReleaseAction.COMMIT_RIGHT) null else handoffFromId
                        promotedPhotoId = expectedPhoto.id
                        coordinator.bindPhoto(expectedPhoto.id)
                        trashPullState?.floatValue = 0f
                        trashThresholdState?.value = false
                        setHorizontalSwipePause(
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
                        activeMotion = motionPool[currentItem.id] ?: latestMotion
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
                            livePressingPhotoId = targetId
                        }
                    }

                    var isDragActive = false
                    var totalDx = 0f
                    var totalDy = 0f
                    var lastChangePos = downPos
                    var upUptimeMs = downTimeMs
                    var upConsumedByChild = false
                    var gestureCanceled = false
                    val velocityTracker = VelocityTracker()
                    isPointerPressed = true

                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (latestVortexActive || !latestGesturesEnabled) {
                                gestureCanceled = true
                                break
                            }
                            val change = event.changes.firstOrNull { it.id == down.id }
                            if (change == null) {
                                gestureCanceled = true
                                break
                            }

                            if (!change.pressed) {
                                lastChangePos = change.position
                                upUptimeMs = change.uptimeMillis
                                upConsumedByChild = change.isConsumed
                                break
                            }

                            if (change.isConsumed && !isDragActive) {
                                // 子级徽标（如 LIVE/HDR）已接管事件，立即放手绝不干扰
                                upConsumedByChild = true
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
                                            longPressed = false
                                            livePressingPhotoId = null
                                        }

                                        isDragActive = true
                                        velocityTracker.resetTracking()
                                        velocityTracker.addPosition(downTimeMs, downPos)
                                        velocityTracker.addPosition(change.uptimeMillis, change.position)

                                        val hThresh = latestHThreshold
                                        val vThresh = latestVThreshold
                                        coordinator.onDragStart(
                                            initialX = activeMotion.offsetX.value,
                                            initialY = activeMotion.offsetY.value,
                                            hThreshold = hThresh,
                                            vThreshold = vThresh,
                                            initialDepth = activeMotion.depthProgress.value
                                        )

                                        val curX = coordinator.dragLogicalX
                                        val effDx = if (!activeHasPrev && (curX + totalDx) > 0f) totalDx * 0.28f else totalDx
                                        val newX = curX + effDx
                                        val newY = coordinator.dragLogicalY + totalDy
                                        if (newX > 0f && exitingLeftPhotoId != null) {
                                            cancelExitingLeftGlide()
                                        }

                                        coordinator.onDragUpdate(
                                            newX = newX,
                                            newY = newY,
                                            hThreshold = hThresh,
                                            vThreshold = vThresh,
                                            animDepthProgress = activeMotion.depthProgress,
                                            updateJobScope = coroutineScope
                                        )
                                        coordinator.updateVisualOffset(
                                            targetX = newX,
                                            targetY = newY,
                                            animOffsetX = activeMotion.offsetX,
                                            animOffsetY = activeMotion.offsetY,
                                            updateJobScope = coroutineScope
                                        )
                                        setHorizontalSwipePause(
                                            active = newY >= -6f && abs(newX) > 1f,
                                            immediate = newY < -6f
                                        )
                                        change.consume()
                                    }
                                } else {
                                    change.consume()
                                    velocityTracker.addPosition(change.uptimeMillis, change.position)

                                    val hThresh = latestHThreshold
                                    val vThresh = latestVThreshold
                                    val curX = coordinator.dragLogicalX
                                    val effDx = if (!activeHasPrev && (curX + delta.x) > 0f) delta.x * 0.28f else delta.x
                                    val newX = curX + effDx
                                    val newY = coordinator.dragLogicalY + delta.y
                                    if (newX > 0f && exitingLeftPhotoId != null) {
                                        cancelExitingLeftGlide()
                                    }

                                    coordinator.onDragUpdate(
                                        newX = newX,
                                        newY = newY,
                                        hThreshold = hThresh,
                                        vThreshold = vThresh,
                                        animDepthProgress = activeMotion.depthProgress,
                                        updateJobScope = coroutineScope
                                    )
                                    coordinator.updateVisualOffset(
                                        targetX = newX,
                                        targetY = newY,
                                        animOffsetX = activeMotion.offsetX,
                                        animOffsetY = activeMotion.offsetY,
                                        updateJobScope = coroutineScope
                                    )

                                    val pull = DeckTrashArcModel.dragTrashPull(newX, newY, vThresh)
                                    val trashThresholdReached = newY < -vThresh && abs(newY) >= abs(newX) * 0.65f
                                    trashPullState?.floatValue = pull
                                    trashThresholdState?.value = trashThresholdReached
                                    val isHorizontalOnly = newY >= -6f && pull <= 0.005f
                                    setHorizontalSwipePause(active = isHorizontalOnly, immediate = !isHorizontalOnly)

                                    val reachedThreshold = (newX > hThresh && activeHasPrev) ||
                                        (newX < -hThresh) ||
                                        trashThresholdReached
                                    if (reachedThreshold && !activeMotion.hasTriggeredThresholdHaptic) {
                                        activeMotion.hasTriggeredThresholdHaptic = true
                                        HapticFeedback.tick(context)
                                    } else if (!reachedThreshold && activeMotion.hasTriggeredThresholdHaptic) {
                                        activeMotion.hasTriggeredThresholdHaptic = false
                                    }
                                }
                            }
                        }
                    } finally {
                        isPointerPressed = false
                        longPressJob?.cancel()
                        if (longPressed) {
                            livePressingPhotoId = null
                        }
                    }

                    // 3A. 拖拽抬手/取消裁决
                    if (isDragActive) {
                        val hThresh = latestHThreshold
                        val vThresh = latestVThreshold
                        val softSpring = spring<Float>(dampingRatio = 0.68f, stiffness = 380f)

                        if (gestureCanceled || !latestGesturesEnabled || latestVortexActive) {
                            activeMotion.hasTriggeredThresholdHaptic = false
                            trashPullState?.floatValue = 0f
                            trashThresholdState?.value = false
                            val dx = coordinator.dragLogicalX
                            val dy = coordinator.dragLogicalY
                            coordinator.onDragEnd()
                            coordinator.bounceBack(
                                softSpring = softSpring,
                                animDepthProgress = activeMotion.depthProgress,
                                animOffsetX = activeMotion.offsetX,
                                animOffsetY = activeMotion.offsetY,
                                startOffsetX = dx,
                                startOffsetY = dy,
                                onBounceComplete = { setHorizontalSwipePause(active = false, immediate = false) }
                            )
                            return@awaitEachGesture
                        }

                        coordinator.onDragEnd()
                        val dx = coordinator.dragLogicalX
                        val dy = coordinator.dragLogicalY
                        val velocity = velocityTracker.calculateVelocity()
                        val vx = velocity.x
                        val vy = velocity.y

                        val action = coordinator.resolveReleaseAction(
                            vx = vx,
                            vy = vy,
                            hThreshold = hThresh,
                            vThreshold = vThresh,
                            hasPreviousPhoto = activeHasPrev,
                            density = latestDensity
                        )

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
                                trashPullState?.floatValue = 0f
                                trashThresholdState?.value = false
                                setHorizontalSwipePause(active = true)
                                HapticFeedback.click(context)
                                val (nextTarget, nextHasPrev) = resolveTargetAfterCommit(
                                    latestPhotos, activePhoto.id, ReleaseAction.COMMIT_RIGHT
                                )
                                // 快甩松手时若 dragVisualJob 尚未落地到 >0f，回落至逻辑位移 dx，防止 previousAlpha 跌回 0.001f 透明闪入
                                val useLogicalStart = activeMotion.offsetX.value <= 0f && dx > 0f
                                activeMotion.returnStart = DeckReturnModel.capture(
                                    if (useLogicalStart) dx else activeMotion.offsetX.value,
                                    if (useLogicalStart) dy else activeMotion.offsetY.value,
                                    activeMotion.depthProgress.value,
                                    vx,
                                    vy,
                                    hThresh
                                )
                                coordinator.commitReturn(
                                    progress = activeMotion.returnProgress,
                                    targetPhotoId = nextTarget?.id,
                                    targetHasPrev = nextHasPrev,
                                    onCommitSuccess = {
                                        setHorizontalSwipePause(active = false, immediate = false)
                                        latestOnSwipeRight()
                                    }
                                )
                            }
                            ReleaseAction.BOUNCE_RIGHT_FIRST -> {
                                activeMotion.hasTriggeredThresholdHaptic = false
                                trashPullState?.floatValue = 0f
                                trashThresholdState?.value = false
                                HapticFeedback.tick(context)
                                coordinator.bounceBack(
                                    softSpring = softSpring,
                                    animDepthProgress = activeMotion.depthProgress,
                                    animOffsetX = activeMotion.offsetX,
                                    animOffsetY = activeMotion.offsetY,
                                    startOffsetX = dx,
                                    startOffsetY = dy,
                                    onBounceComplete = { setHorizontalSwipePause(active = false, immediate = false) }
                                )
                            }
                            ReleaseAction.COMMIT_LEFT -> {
                                trashPullState?.floatValue = 0f
                                trashThresholdState?.value = false
                                setHorizontalSwipePause(active = true)
                                HapticFeedback.click(context)
                                val (nextTarget, nextHasPrev) = resolveTargetAfterCommit(
                                    latestPhotos, activePhoto.id, ReleaseAction.COMMIT_LEFT
                                )
                                coordinator.commitSwipe(
                                    commitSpring = commitSpring,
                                    animDepthProgress = activeMotion.depthProgress,
                                    animOffset = activeMotion.offsetX,
                                    targetOffset = -(latestScreenW + latestPadPx + 24f),
                                    targetDepthP = 1f,
                                    startOffset = dx,
                                    depthSpring = depthRiseSpring,
                                    initialVelocity = vx.coerceAtMost(0f),
                                    direction = ReleaseAction.COMMIT_LEFT,
                                    targetPhotoId = nextTarget?.id,
                                    targetHasPrev = nextHasPrev,
                                    onCommitSuccess = {
                                        setHorizontalSwipePause(active = false, immediate = false)
                                        latestOnSwipeLeft(activePhoto)
                                    }
                                )
                            }
                            ReleaseAction.COMMIT_UP -> {
                                HapticFeedback.tick(context)
                                trashPullState?.floatValue = 1f
                                trashThresholdState?.value = true
                                setHorizontalSwipePause(active = false, immediate = true)
                                val (nextTarget, nextHasPrev) = resolveTargetAfterCommit(
                                    latestPhotos, activePhoto.id, ReleaseAction.COMMIT_UP
                                )

                                val cardCenter = latestFrontBoundsRef[0]?.center
                                    ?: Offset(latestScreenW * 0.5f, latestScreenH * 0.5f)
                                val targetCenter = latestTrashTargetProvider()
                                    ?: Offset(latestScreenW * 0.88f, latestScreenH * 0.08f)

                                val pull = DeckTrashArcModel.dragTrashPull(dx, dy, vThresh)
                                val startScale = DeckTrashArcModel.dragScale(pull)
                                val startRot = (dx * 0.02f) + pull * 4.5f

                                val arc = DeckTrashArcModel.capture(
                                    startX = dx,
                                    startY = dy,
                                    targetX = targetCenter.x - cardCenter.x,
                                    targetY = targetCenter.y - cardCenter.y,
                                    vx = vx,
                                    vy = vy,
                                    startScale = startScale,
                                    startRotationZ = startRot,
                                    density = latestDensity
                                )
                                activeMotion.trashArcStart = arc
                                coordinator.commitTrashArc(
                                    arcProgress = activeMotion.trashArcProgress,
                                    animDepthProgress = activeMotion.depthProgress,
                                    depthSpring = depthRiseSpring,
                                    durationMillis = arc.durationMillis,
                                    targetPhotoId = nextTarget?.id,
                                    targetHasPrev = nextHasPrev,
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
                                trashPullState?.floatValue = 0f
                                trashThresholdState?.value = false
                                coordinator.bounceBack(
                                    softSpring = softSpring,
                                    animDepthProgress = activeMotion.depthProgress,
                                    animOffsetX = activeMotion.offsetX,
                                    animOffsetY = activeMotion.offsetY,
                                    startOffsetX = dx,
                                    startOffsetY = dy,
                                    onBounceComplete = { setHorizontalSwipePause(active = false, immediate = false) }
                                )
                            }
                        }
                        return@awaitEachGesture
                    }

                    // 3B. 非拖拽纯点击（支持左滑后毫秒级秒开大图 + 135ms 极速双击放大，且绝不阻塞下一次立即拖拽）
                    setHorizontalSwipePause(active = false, immediate = true)
                    if (longPressed || upConsumedByChild || gestureCanceled || !latestGesturesEnabled || latestVortexActive) {
                        return@awaitEachGesture
                    }

                    val layout = stageLayoutRef[0]
                    val rootTap = layout?.localToRoot(lastChangePos)
                    val cardBounds = if (wasFlushed) null else latestFrontBoundsRef[0]
                    val hitCard = when {
                        cardBounds != null && rootTap != null -> cardBounds.inflate(16f).contains(rootTap)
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

                        val focus = if (cardBounds != null && rootTap != null && cardBounds.width > 1f && cardBounds.height > 1f) {
                            val localX = (rootTap.x - cardBounds.left).coerceIn(0f, cardBounds.width)
                            val localY = (rootTap.y - cardBounds.top).coerceIn(0f, cardBounds.height)
                            val f = PhotoTransform.imageFocusFromCrop(
                                localX, localY, PhotoDisplayAspectCache.resolve(activePhoto),
                                cardBounds.width.toInt(), cardBounds.height.toInt()
                            )
                            Offset(f.x, f.y)
                        } else {
                            Offset(0.5f, 0.5f)
                        }
                        latestOnDoubleClickPhoto(activePhoto, focus, cardBounds)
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
                                latestPhotos.getOrNull(latestIndex)?.id == tappedPhoto.id
                            ) {
                                latestOnClickPhoto(tappedPhoto, tappedBounds ?: latestFrontBoundsRef[0])
                            }
                        }
                    }
                }
            }
            .padding(horizontal = horizontalPaddingDp),
        contentAlignment = Alignment.Center
    ) {
        val promotedId = promotedPhotoId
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
            promotedRoleOffset != 0 && promotedId != null -> motionPool[promotedId] ?: promotedFallbackMotion ?: motion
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
            val completionBlurCache = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) remember {
                DeckBlurCache { px ->
                    android.graphics.RenderEffect.createBlurEffect(
                        px, px, android.graphics.Shader.TileMode.DECAL
                    ).asComposeRenderEffect()
                }
            } else null
            val isTrashingLastPhoto by remember(activeFrontMotion, trashPullState) {
                derivedStateOf {
                    activeFrontMotion.trashArcStart != null || (trashPullState?.floatValue ?: 0f) > 0.35f
                }
            }
            val contentBlurModifier = Modifier.graphicsLayer {
                if (completionBlurCache == null || activeFrontMotion.returnStart != null || vortexBloomProgress() < 0.99f) {
                    renderEffect = null
                    return@graphicsLayer
                }
                val p = if (flushedPhotoId == currentPhoto.id && promotedRoleOffset == 0) 1f else activeFrontMotion.depthProgress.value
                val metrics = DeckDepthModel.interpolateCompletionLayer(p)
                val blurPx = with(density) { metrics.blurDp.dp.toPx() }
                renderEffect = completionBlurCache.at(
                    if (metrics.blurDp > 0.5f && blurPx > 1f) blurPx else 0f
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer {
                        if (activeFrontMotion.returnStart != null || vortexBloomProgress() < 0.99f) {
                            alpha = 0f
                            return@graphicsLayer
                        }
                        val p = if (flushedPhotoId == currentPhoto.id && promotedRoleOffset == 0) 1f else activeFrontMotion.depthProgress.value
                        val metrics = DeckDepthModel.interpolateCompletionLayer(p)
                        scaleX = metrics.scale
                        scaleY = metrics.scale
                        translationY = with(density) { metrics.offsetYDp.dp.toPx() }
                        alpha = metrics.alpha
                    },
                contentAlignment = Alignment.Center
            ) {
                completionCardPreview!!(isTrashingLastPhoto, contentBlurModifier)
            }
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

            val layerModifier = Modifier.graphicsLayer {
                val bloom = vortexBloomProgress().coerceIn(0f, 1f)
                when {
                    visualSlot == 0 -> {
                        if (role == DeckRole.FRONT && flushedPhotoId == currentPhoto.id && promotedRoleOffset == 0) {
                            alpha = 0f
                        } else {
                            applyFrontMotionTransform(activeFrontMotion)
                        }
                    }
                    visualSlot < 0 -> {
                        if (exitingLeftPhotoId == photo.id &&
                            activeFrontMotion.returnStart == null &&
                            activeFrontMotion.offsetX.value <= 0f
                        ) {
                            val exX = if (exitingLeftSnappedRef[0]) exitingLeftOffsetX.value else exitingLeftFallbackXRef[0]
                            scaleX = 1f
                            scaleY = 1f
                            translationX = exX
                            translationY = 0f
                            rotationZ = exX * 0.035f
                            alpha = 1f
                            shadowElevation = 0f
                        } else if ((role == DeckRole.PREVIOUS && promotedRoleOffset == 0) ||
                            (role == DeckRole.PREVIOUS_2 && promotedRoleOffset == -1)
                        ) {
                            val returning = activeFrontMotion.returnStart
                            if (returning != null) {
                                val progress = activeFrontMotion.returnProgress.value
                                translationX = DeckReturnModel.previousX(progress, hiddenBaseOffset + returning.x, returning.vx)
                                alpha = DeckReturnModel.previousAlpha(progress, returning)
                                shadowElevation = with(density) { DeckReturnModel.previousShadowDp(progress, returning).dp.toPx() }
                            } else {
                                translationX = hiddenBaseOffset + activeFrontMotion.offsetX.value
                                val isSwipingRight = activeFrontMotion.offsetX.value > 0f
                                alpha = if (isSwipingRight) 1f else 0.001f
                                shadowElevation = if (isSwipingRight) with(density) { 16.dp.toPx() } else 0f
                            }
                            ambientShadowColor = Color.Black.copy(alpha = 0.08f)
                            spotShadowColor = Color.Black.copy(alpha = 0.18f)
                            shape = CardCornerShape
                            clip = false
                        } else if (promotedRoleOffset == 1 && role == DeckRole.FRONT && activeFrontMotion.offsetX.value > 0f) {
                            translationX = hiddenBaseOffset + activeFrontMotion.offsetX.value
                            alpha = 1f
                            shadowElevation = with(density) { 16.dp.toPx() }
                            ambientShadowColor = Color.Black.copy(alpha = 0.08f)
                            spotShadowColor = Color.Black.copy(alpha = 0.18f)
                            shape = CardCornerShape
                            clip = false
                        } else {
                            alpha = 0f
                            shadowElevation = 0f
                        }
                    }
                    visualSlot == 1 -> {
                        val keepSettled = flushedPhotoId == currentPhoto.id && promotedRoleOffset == 0
                        val metrics = nextLayerMetricsFor(activeFrontMotion, keepSettled)
                        val settleStart = if (settlingReturnPhotoId == photo.id) settlingReturnStart else null
                        if (bloom < 1f) {
                            val localP = ((bloom - 0.08f) / 0.92f).coerceIn(0f, 1f)
                            val eased = 1f - (1f - localP) * (1f - localP)
                            val waveScale = metrics.scale * (0.86f + 0.14f * eased)
                            scaleX = waveScale
                            scaleY = waveScale
                            translationY = with(density) { (metrics.offsetYDp * (0.45f + 0.55f * eased)).dp.toPx() }
                            alpha = (localP / 0.35f).coerceIn(0f, 1f)
                        } else if (settleStart != null) {
                            val t = settlingReturnProgress.value.coerceIn(0f, 1f)
                            val targetY = with(density) { metrics.offsetYDp.dp.toPx() }
                            val blendedScale = settleStart.scale + (metrics.scale - settleStart.scale) * t
                            scaleX = blendedScale
                            scaleY = blendedScale
                            translationX = settleStart.x * (1f - t)
                            translationY = settleStart.y + (targetY - settleStart.y) * t
                            rotationZ = settleStart.rotation * (1f - t)
                            alpha = 1f
                        } else {
                            scaleX = metrics.scale
                            scaleY = metrics.scale
                            translationY = with(density) { metrics.offsetYDp.dp.toPx() }
                            alpha = 1f
                        }
                    }
                    visualSlot == 2 -> {
                        val p = if (flushedPhotoId == currentPhoto.id && promotedRoleOffset == 0) 1f else activeFrontMotion.depthProgress.value
                        val metrics = DeckDepthModel.interpolateThirdLayer(p)
                        if (bloom < 1f) {
                            val localP = ((bloom - 0.16f) / 0.84f).coerceIn(0f, 1f)
                            val eased = 1f - (1f - localP) * (1f - localP)
                            val waveScale = metrics.scale * (0.88f + 0.12f * eased)
                            scaleX = waveScale
                            scaleY = waveScale
                            translationY = with(density) { (metrics.offsetYDp * (0.45f + 0.55f * eased)).dp.toPx() }
                            alpha = (localP / 0.40f).coerceIn(0f, 1f)
                        } else {
                            scaleX = metrics.scale
                            scaleY = metrics.scale
                            translationY = with(density) { metrics.offsetYDp.dp.toPx() }
                            alpha = if (activeFrontMotion.returnStart != null) DeckReturnModel.thirdAlpha(activeFrontMotion.returnProgress.value) else 1f
                        }
                    }
                    else -> {
                        if (activeFrontMotion.returnStart != null || bloom < 0.99f || visualSlot > 3) {
                            alpha = 0f
                        } else {
                            val p = if (flushedPhotoId == currentPhoto.id && promotedRoleOffset == 0) 1f else activeFrontMotion.depthProgress.value
                            val metrics = DeckDepthModel.interpolateFourthLayer(p)
                            scaleX = metrics.scale
                            scaleY = metrics.scale
                            translationY = with(density) { metrics.offsetYDp.dp.toPx() }
                            alpha = metrics.alpha
                        }
                    }
                }
                compositingStrategy = if (flattenVortexCards && latestVortexActive &&
                    visualSlot in 1..2 && bloom < 1f && alpha < 1f
                ) {
                    CompositingStrategy.ModulateAlpha
                } else {
                    CompositingStrategy.Auto
                }
            }
            val onPhotoLoadedCallback = remember(onPhotoLoad, photo.id) {
                onPhotoLoad?.let { callback -> { succeeded: Boolean -> callback(photo.id, succeeded) } }
            }
            val onInteractiveDrawCallback = remember(onInteractiveDraw, photo.id) {
                onInteractiveDraw?.let { callback -> { callback(photo.id) } }
            }
            Box(Modifier.fillMaxWidth().zIndex(role.ordinal.toFloat()).then(layerModifier)) {
                DeckCard(
                    photo = photo,
                    showFileSize = showFileSize,
                    isFront = isFront,
                    isLivePressingExternal = livePressingPhotoId == photo.id,
                    isVortexActive = isFront && isVortexActive,
                    hideRimStroke = hideVortexRims,
                    smoothOutline = isFront && !isVortexActive,
                    cacheMovingCard = !isVortexActive && (isFront && motion.returnStart == null && motion.trashArcStart == null),
                    deferImage = role == DeckRole.FOURTH && promotedRoleOffset == 0 && (isVortexActive || !gesturesEnabled),
                    showLoadingSurface = photo.id in startupPlaceholderIds,
                    onImageLoaded = onPhotoLoadedCallback,
                    onInteractiveDraw = onInteractiveDrawCallback?.takeIf {
                        isFront && gesturesEnabled && !isVortexActive && photo.id !in startupPlaceholderIds
                    },
                    modifier = if (isVisualFront) {
                        Modifier
                            .then(
                                if (isFront) {
                                    Modifier.onGloballyPositioned { coords ->
                                        if (activeFrontMotion.returnStart == null &&
                                            activeFrontMotion.trashArcStart == null &&
                                            abs(activeFrontMotion.offsetX.value) < 0.5f &&
                                            abs(activeFrontMotion.offsetY.value) < 0.5f
                                        ) {
                                            frontRestingBoundsRef[0] = coords.boundsInRoot()
                                        }
                                    }
                                } else Modifier
                            )
                            .graphicsLayer {
                                val rightScale = if (activeFrontHasPrev && activeFrontMotion.returnStart == null && activeFrontMotion.trashArcStart == null) {
                                    DeckReturnModel.dragScale(activeFrontMotion.offsetX.value, activeFrontMotion.offsetY.value, horizontalThreshold)
                                } else 1f
                                val upScale = if (activeFrontMotion.returnStart == null && activeFrontMotion.trashArcStart == null) {
                                    DeckTrashArcModel.dragScale(currentDragTrashPull(activeFrontMotion))
                                } else 1f
                                val combined = rightScale * upScale
                                scaleX = combined
                                scaleY = combined
                            }
                    } else Modifier,
                    // 卡片主体单击/双击/长按已由外层稳定统一手势层零延迟接管；徽标继续独立隔离交互
                    enableGestures = false,
                    enableBadgeGestures = gesturesEnabled && photo.id !in startupPlaceholderIds &&
                        isFront && activeFrontMotion.returnStart == null && activeFrontMotion.trashArcStart == null,
                    trashGlowAlpha = {
                        if (!isVisualFront) {
                            0f
                        } else {
                            val trashing = activeFrontMotion.trashArcStart
                            if (trashing != null) {
                                DeckTrashArcModel.frameAt(activeFrontMotion.trashArcProgress.value, trashing, density.density).glowAlpha
                            } else {
                                val pull = currentDragTrashPull(activeFrontMotion)
                                val reached = activeFrontMotion.offsetY.value < -verticalThreshold &&
                                    abs(activeFrontMotion.offsetY.value) >= abs(activeFrontMotion.offsetX.value) * 0.65f
                                DeckTrashArcModel.dragGlowAlpha(pull, reached)
                            }
                        }
                    },
                    depthBlurRadiusDp = {
                        val bloom = vortexBloomProgress().coerceIn(0f, 1f)
                        when {
                            visualSlot >= 3 -> {
                                if (activeFrontMotion.returnStart != null || visualSlot > 3 || isVortexActive || bloom < 0.99f) 0f
                                else {
                                    val p = if (flushedPhotoId == currentPhoto.id && promotedRoleOffset == 0) 1f else activeFrontMotion.depthProgress.value
                                    if (p <= 0.08f) 0f else DeckDepthModel.interpolateThirdLayer(0f).blurDp
                                }
                            }
                            visualSlot == 2 -> {
                                // 漩涡吸入与旋出全程保持 16dp 模糊（bloom <= 0.16f 时外层 alpha=0 短路不绘，显形首帧即模糊，杜绝先清后糊）
                                DeckDepthModel.interpolateThirdLayer(0f).blurDp
                            }
                            visualSlot == 1 -> {
                                // 漩涡吸入与旋出全程保持景深模糊（bloom <= 0.08f 时外层 alpha=0 短路不绘，显形首帧即模糊，杜绝先清后糊）
                                val keepSettled = flushedPhotoId == currentPhoto.id && promotedRoleOffset == 0
                                val targetBlur = nextLayerMetricsFor(activeFrontMotion, keepSettled).blurDp
                                val settleStart = if (settlingReturnPhotoId == photo.id && bloom >= 1f) settlingReturnStart else null
                                if (settleStart != null) {
                                    val t = settlingReturnProgress.value.coerceIn(0f, 1f)
                                    settleStart.blurDp + (targetBlur - settleStart.blurDp) * t
                                } else {
                                    targetBlur
                                }
                            }
                            visualSlot == 0 -> if (activeFrontMotion.returnStart == null) 0f else DeckReturnModel.blurDp(activeFrontMotion.returnProgress.value)
                            else -> 0f
                        }
                    },
                    depthScrimAlpha = {
                        val p = if (flushedPhotoId == currentPhoto.id && promotedRoleOffset == 0) 1f else activeFrontMotion.depthProgress.value
                        when {
                            visualSlot >= 3 -> if (visualSlot > 3) 0f else DeckDepthModel.interpolateFourthLayer(p).scrimAlpha
                            visualSlot == 2 -> DeckDepthModel.interpolateThirdLayer(p).scrimAlpha
                            visualSlot == 1 -> {
                                val keepSettled = flushedPhotoId == currentPhoto.id && promotedRoleOffset == 0
                                val targetScrim = nextLayerMetricsFor(activeFrontMotion, keepSettled).scrimAlpha
                                val settleStart = if (settlingReturnPhotoId == photo.id) settlingReturnStart else null
                                if (settleStart != null) {
                                    val t = settlingReturnProgress.value.coerceIn(0f, 1f)
                                    settleStart.scrimAlpha + (targetScrim - settleStart.scrimAlpha) * t
                                } else {
                                    targetScrim
                                }
                            }
                            visualSlot == 0 -> if (activeFrontMotion.returnStart == null) 0f else DeckReturnModel.scrimAlpha(activeFrontMotion.returnProgress.value)
                            else -> 0f
                        }
                    }
                )
            }
        }
    }
}
