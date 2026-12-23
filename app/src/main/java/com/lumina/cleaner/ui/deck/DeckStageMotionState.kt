package com.lumina.cleaner.ui.deck

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.lumina.cleaner.core.model.PhotoItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

internal enum class DeckRole { FOURTH, THIRD, NEXT, FRONT, PREVIOUS, PREVIOUS_2 }

@Stable
internal class DeckCardMotionState(val photoId: Long) {
    val offsetX = Animatable(0f)
    val offsetY = Animatable(0f)
    val depthProgress = Animatable(0f)
    internal val directOffsetX = mutableFloatStateOf(0f)
    internal val directOffsetY = mutableFloatStateOf(0f)
    internal val directDepthProgress = mutableFloatStateOf(0f)
    internal var useDirectOffset by mutableStateOf(false)
    internal var useDirectDepth by mutableStateOf(false)
    val currentOffsetX: Float
        get() = if (useDirectOffset) directOffsetX.floatValue else offsetX.value
    val currentOffsetY: Float
        get() = if (useDirectOffset) directOffsetY.floatValue else offsetY.value
    val currentDepthProgress: Float
        get() = if (useDirectDepth) directDepthProgress.floatValue else depthProgress.value
    val returnProgress = Animatable(0f)
    val trashArcProgress = Animatable(0f)
    var returnStart by mutableStateOf<DeckReturnStart?>(null)
    var trashArcStart by mutableStateOf<DeckTrashArcStart?>(null)
    var hasTriggeredThresholdHaptic: Boolean = false
    val downPull = mutableFloatStateOf(0f)
    val downArm = mutableStateOf(DownArm.IDLE)
    var downWasEverArmed: Boolean = false
    var downHorizontalLocked: Boolean = false
    var downUpLocked: Boolean = false
    var downEligible: Boolean = false
    var downRawDx: Float = 0f
    var downRawDy: Float = 0f
    val curlAmount = mutableFloatStateOf(0f)
    var curlDirectionWeight: Float = 0f
    var curlActiveLocked: Boolean = false
    var curlReleaseState by mutableStateOf<PaperCurlReleaseState?>(null)

    fun resetDownGestureState() {
        downPull.floatValue = 0f
        downArm.value = DownArm.IDLE
        downWasEverArmed = false
        downHorizontalLocked = false
        downUpLocked = false
        downEligible = false
        downRawDx = 0f
        downRawDy = 0f
    }

    fun resetCurlState() {
        curlAmount.floatValue = 0f
        curlDirectionWeight = 0f
        curlActiveLocked = false
        curlReleaseState = null
    }
}

/**
 * 卡片主舞台动效池与跨帧抢滑视觉收尾控制器：
 * - 管理活动卡片动效实例复用池，杜绝切图闪断或状态串扰；
 * - 管理连续左滑与连续右滑即时抢断时的短时平滑退场/沉降收尾动画；
 * - 统一调度水平纯滑期间的顶栏玻璃暂停/恢复，避免无效全屏重录。
 */
@Stable
internal class DeckStageMotionController(
    private val scope: CoroutineScope,
    private val horizontalOnlySwipeState: MutableState<Boolean>?
) {
    val motionPool = HashMap<Long, DeckCardMotionState>()
    var flushedPhotoId by mutableStateOf<Long?>(null)
    var promotedPhotoId by mutableStateOf<Long?>(null)
    var livePressingPhotoId by mutableStateOf<Long?>(null)

    var exitingLeftPhotoId by mutableStateOf<Long?>(null)
        private set
    val exitingLeftOffsetX = Animatable(0f)
    val exitingLeftSnappedRef = booleanArrayOf(true)
    val exitingLeftFallbackXRef = floatArrayOf(0f)
    var exitingLeftStartY: Float = 0f
        private set
    var exitingLeftStartRotZ: Float = 0f
        private set
    var exitingLeftRelease: PaperCurlReleaseState? = null
        private set
    private var exitingLeftJob: Job? = null

    var settlingReturnPhotoId by mutableStateOf<Long?>(null)
        private set
    var settlingReturnStart by mutableStateOf<DeckReturnCardMetrics?>(null)
        private set
    val settlingReturnProgress = Animatable(1f)
    private var settlingReturnJob: Job? = null

    var incomingReturnPhotoId by mutableStateOf<Long?>(null)
        private set
    val incomingReturnOffsetX = Animatable(0f)
    private var incomingReturnJob: Job? = null

    private var horizontalPauseSettleJob: Job? = null

    fun acquireFreshMotion(photoId: Long): DeckCardMotionState =
        DeckCardMotionState(photoId).also { motionPool[photoId] = it }

    fun motionFor(photoId: Long): DeckCardMotionState =
        motionPool[photoId] ?: DeckCardMotionState(photoId).also { motionPool[photoId] = it }

    fun cancelExitingLeftGlide() {
        exitingLeftJob?.cancel()
        exitingLeftJob = null
        exitingLeftPhotoId = null
        exitingLeftSnappedRef[0] = true
        exitingLeftStartY = 0f
        exitingLeftStartRotZ = 0f
        exitingLeftRelease = null
    }

    fun startExitingLeftGlide(
        photoId: Long,
        fromOffsetX: Float,
        hiddenBaseOffset: Float,
        fromOffsetY: Float = 0f,
        fromRotZ: Float = fromOffsetX * 0.035f,
        curlRelease: PaperCurlReleaseState? = null
    ) {
        exitingLeftJob?.cancel()
        exitingLeftPhotoId = photoId
        exitingLeftFallbackXRef[0] = fromOffsetX
        exitingLeftSnappedRef[0] = false
        exitingLeftStartY = fromOffsetY
        exitingLeftStartRotZ = fromRotZ
        exitingLeftRelease = curlRelease
        val targetOff = hiddenBaseOffset - 24f
        val durationMs = DeckDepthModel.computeInterruptedLeftExitDurationMs(fromOffsetX, targetOff)
        exitingLeftJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                exitingLeftOffsetX.snapTo(fromOffsetX)
                exitingLeftSnappedRef[0] = true
                exitingLeftOffsetX.animateTo(
                    targetValue = targetOff,
                    animationSpec = tween(durationMillis = durationMs, easing = FastOutLinearInEasing)
                )
                if (exitingLeftPhotoId == photoId) {
                    exitingLeftPhotoId = null
                    exitingLeftRelease = null
                    exitingLeftStartY = 0f
                    exitingLeftStartRotZ = 0f
                }
            } catch (_: CancellationException) {
            }
        }
    }

    fun cancelSettlingReturn() {
        settlingReturnJob?.cancel()
        settlingReturnJob = null
        settlingReturnPhotoId = null
        settlingReturnStart = null
    }

    fun startSettlingReturn(photoId: Long, fromFrame: DeckReturnCardMetrics, returnProgress: Float) {
        settlingReturnJob?.cancel()
        settlingReturnPhotoId = photoId
        settlingReturnStart = fromFrame
        val durationMs = DeckReturnModel.computeInterruptedReturnSettleDurationMs(returnProgress)
        settlingReturnJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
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
        incomingReturnJob?.cancel()
        incomingReturnJob = null
        incomingReturnPhotoId = null
    }

    fun startIncomingReturnSettle(photoId: Long, fromOffsetX: Float, returnProgress: Float) {
        incomingReturnJob?.cancel()
        if (abs(fromOffsetX) < 1f) {
            incomingReturnPhotoId = null
            return
        }
        incomingReturnPhotoId = photoId
        val durationMs = DeckReturnModel.computeInterruptedReturnSettleDurationMs(returnProgress)
        incomingReturnJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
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
    fun setHorizontalSwipePause(
        coordinator: DeckGestureCoordinator,
        active: Boolean,
        immediate: Boolean = false
    ) {
        val state = horizontalOnlySwipeState ?: return
        horizontalPauseSettleJob?.cancel()
        horizontalPauseSettleJob = null
        if (active) {
            if (!state.value) state.value = true
        } else if (immediate) {
            if (state.value) state.value = false
        } else if (state.value) {
            // 连续极速左滑期间（间隔 <260ms）保持状态稳定不翻动，彻底消除每张切卡帧切换 drawLayer/drawContent 造成的 2.7ms Draw 尖峰；
            // 停手 260ms 后静默恢复一次底图录制即归零静息。
            horizontalPauseSettleJob = scope.launch {
                delay(260L)
                if (!coordinator.isDragging && !coordinator.isCommittingSwipe) {
                    state.value = false
                }
            }
        }
    }

    fun onVortexActivated(coordinator: DeckGestureCoordinator) {
        promotedPhotoId = null
        flushedPhotoId = null
        cancelExitingLeftGlide()
        cancelSettlingReturn()
        cancelIncomingReturnSettle()
        coordinator.clearPendingHandoff()
        motionPool.values.forEach {
            it.resetDownGestureState()
            it.resetCurlState()
        }
    }

    fun onBatchHeadChanged() {
        cancelSettlingReturn()
        cancelIncomingReturnSettle()
    }

    fun onBatchChanged(coordinator: DeckGestureCoordinator, currentPhotoId: Long) {
        promotedPhotoId = null
        flushedPhotoId = null
        cancelExitingLeftGlide()
        cancelSettlingReturn()
        cancelIncomingReturnSettle()
        coordinator.clearPendingHandoff()
        motionPool.keys.retainAll { id -> id == currentPhotoId }
        motionPool[currentPhotoId]?.let {
            it.resetDownGestureState()
            it.resetCurlState()
        }
    }

    fun syncWithDeck(
        currentPhotoId: Long,
        photos: List<PhotoItem>,
        coordinator: DeckGestureCoordinator,
        motion: DeckCardMotionState,
        trashPullState: MutableFloatState?,
        trashThresholdState: MutableState<Boolean>?
    ) {
        val resetNeeded = coordinator.onCompositionSynced(currentPhotoId) { id ->
            photos.any { it.id == id }
        }
        val promoted = promotedPhotoId
        if (promoted == currentPhotoId || (promoted != null && photos.none { it.id == promoted })) {
            promotedPhotoId = null
        }
        if (promotedPhotoId == null && flushedPhotoId != null && flushedPhotoId != currentPhotoId) {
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
            id == currentPhotoId || id == promotedPhotoId || id == coordinator.currentPhotoId
        }
        if (resetNeeded) {
            motion.hasTriggeredThresholdHaptic = false
            motion.resetDownGestureState()
            motion.resetCurlState()
            trashPullState?.floatValue = 0f
            trashThresholdState?.value = false
            setHorizontalSwipePause(coordinator, active = false, immediate = false)
        }
    }

    fun dispose() {
        horizontalPauseSettleJob?.cancel()
        horizontalPauseSettleJob = null
        exitingLeftJob?.cancel()
        exitingLeftJob = null
        exitingLeftRelease = null
        exitingLeftStartY = 0f
        exitingLeftStartRotZ = 0f
        settlingReturnJob?.cancel()
        settlingReturnJob = null
        incomingReturnJob?.cancel()
        incomingReturnJob = null
        horizontalOnlySwipeState?.value = false
    }
}

@Composable
internal fun rememberDeckStageMotionController(
    coroutineScope: CoroutineScope,
    horizontalOnlySwipeState: MutableState<Boolean>?
): DeckStageMotionController {
    val controller = remember(coroutineScope, horizontalOnlySwipeState) {
        DeckStageMotionController(coroutineScope, horizontalOnlySwipeState)
    }
    DisposableEffect(controller) {
        onDispose { controller.dispose() }
    }
    return controller
}

@Composable
internal fun DeckStageLifecycleEffects(
    controller: DeckStageMotionController,
    coordinator: DeckGestureCoordinator,
    currentPhotoId: Long,
    photos: List<PhotoItem>,
    motion: DeckCardMotionState,
    isVortexActive: Boolean,
    trashPullState: MutableFloatState?,
    trashThresholdState: MutableState<Boolean>?,
    batchGeneration: Int = 0
) {
    LaunchedEffect(isVortexActive) {
        if (isVortexActive) {
            controller.onVortexActivated(coordinator)
        }
    }
    val batchHeadId = photos.firstOrNull()?.id
    LaunchedEffect(batchGeneration, batchHeadId) {
        if (batchGeneration > 0) {
            controller.onBatchChanged(coordinator, currentPhotoId)
        } else {
            controller.onBatchHeadChanged()
        }
    }
    // 照片身份与跨帧抢滑同步守卫：仅当协调器交接已追平且无进行中抢滑时绑定新顶卡，绝不打断已抢先启动的新手势
    LaunchedEffect(currentPhotoId, photos) {
        controller.syncWithDeck(
            currentPhotoId = currentPhotoId,
            photos = photos,
            coordinator = coordinator,
            motion = motion,
            trashPullState = trashPullState,
            trashThresholdState = trashThresholdState
        )
    }
}
