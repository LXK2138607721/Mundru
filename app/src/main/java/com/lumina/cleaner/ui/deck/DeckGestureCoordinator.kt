package com.lumina.cleaner.ui.deck

import com.lumina.cleaner.ui.glass.DeckFrameRateController
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs

data class CommitHandoffResult(
    val direction: ReleaseAction?,
    val fromPhotoId: Long,
    val targetPhotoId: Long?,
    val targetHasPrev: Boolean
)

/**
 * 卡片舞台手势与景深连续过渡协同器 (DeckGestureCoordinator)
 *
 * 核心架构规范：
 * 1. 【回弹中途重新拖拽平滑接管与景深落差消化】（解决 H1 & I1）：
 *    当在回弹途中重新触控拖拽时，以接管瞬间的实际显示位置作为逻辑位移基准，
 *    以接管瞬间的实际景深值作为过渡起点。若接管瞬间实际显示景深与位移目标景深存在落差（如景深尚未追上位置），
 *    自动启动平滑过渡渐进消化落差，绝不直接 snapTo 造成景深暴涨闪变；对已对齐的正常拖动保持 1:1 跟手零延迟。
 *
 * 2. 【同步手势逻辑坐标与确定性松手裁决】（解决 G1）：
 *    在输入事件回调中同步维护当前手势逻辑位移 (dragLogicalX, dragLogicalY)，松手裁决绝对
 *    采用最后一次有效输入坐标，视觉动画与景深更新异步解耦，杜绝协程排队导致过期判定或晚到污染。
 *
 * 3. 【活跃过渡中的即时重定向与反向消除】（解决 G2）：
 *    跟踪过渡动画的目标 animatingTargetDepthP。当用户在同一操作意图内部反向收回手指，
 *    或目标发生大幅变更时，立即从当前显示进度重定向至新目标，坚决杜绝跑完旧目标导致的逆向运动与滞后。
 *
 * 4. 【照片身份与代次双重隔离】（解决 F1）：
 *    照片切换时立即取消所有任务并递增代次 (gestureEpoch)，严禁过期回调分发到新照片。
 *
 * 5. 【双动画结构化并发终验】（解决 R3/F3/H2）：
 *    提交飞出时支持双动画规格或不同物理沉降时间，并发等待位移动画与景深动画均到达终点，保证回调幂等且仅触发一次。
 */
internal class DeckGestureCoordinator(
    private val scope: CoroutineScope,
    private val frameRate: DeckFrameRateController? = null
) {
    // 当前绑定的照片身份
    var currentPhotoId: Long = -1L
        private set

    // 操作代次（每次绑定新照片、提交或重置手势时自增，用于阻断过期协程）
    var gestureEpoch: Long = 0L
        private set

    // 正在运行的手势提交/回弹任务
    var activeSwipeJob: Job? = null
        private set

    // 正在运行的景深过渡任务
    var depthTransitionJob: Job? = null
        private set

    // 正在运行的视觉位移更新任务
    var dragVisualJob: Job? = null
        private set

    // 同方向直接跟手更新也必须参与取消，不能在松手或接管后写回旧值。
    private var dragDepthJob: Job? = null
    private var targetOffsetX = 0f
    private var targetOffsetY = 0f

    // 上一次拖拽确立的意图方向
    var lastDragIntent: SwipeIntent = SwipeIntent.NONE
        private set

    // 最新待达到的景深目标（由手势位移实时刷新）
    @Volatile
    var pendingTargetDepthP: Float = 0f
        private set

    // 正在执行过渡动画的目标景深进度
    var animatingTargetDepthP: Float = 0f
        private set

    // 是否正在提交切图飞出
    var isCommittingSwipe: Boolean = false
        private set

    // 进行中的提交回调与方向（支持用户在新照片出现瞬间无缝打断收尾并立刻接管点击/滑动，彻底消除顿感与断触）
    private var pendingCommitAction: (() -> Unit)? = null
    private var pendingImpactAction: (() -> Unit)? = null
    var committingDirection: ReleaseAction? = null
        private set
    var committingTargetPhotoId: Long? = null
        private set
    var committingTargetHasPrev: Boolean = false
        private set

    // 提交完成或被打断后、Compose 重组追平前的跨帧交接目标（防止第二次快滑落回旧卡）
    var pendingHandoffFromPhotoId: Long? = null
        private set
    var pendingHandoffPhotoId: Long? = null
        private set
    var pendingHandoffHasPrev: Boolean = false
        private set
    var pendingHandoffDirection: ReleaseAction? = null
        private set

    // G1: 同步手势逻辑坐标与状态（与 UI 线程/输入事件严格同序）
    var dragLogicalX: Float = 0f
        private set
    var dragLogicalY: Float = 0f
        private set
    var isDragging: Boolean = false
        private set

    // H1: 保存当前正在进行回弹动画的 Animatable 引用，以便无显式传参时也能自动感知并接管
    var activeBounceX: Animatable<Float, *>? = null
        private set
    var activeBounceY: Animatable<Float, *>? = null
        private set
    var activeBounceDepth: Animatable<Float, *>? = null
        private set

    // I1: 接管瞬间是否存在实际景深与位移目标景深的未消化落差
    var hasUnsettledDepth: Boolean = false
        private set

    // 缓存上一次使用的手势阈值
    var lastHThreshold: Float = 0f
        private set
    var lastVThreshold: Float = 0f
        private set
    var lastDownActive: Boolean = false
        private set
    var lastDownPull: Float = 0f
        private set

    /**
     * 清空尚未消化的重组交接目标
     */
    fun clearPendingHandoff() {
        pendingHandoffFromPhotoId = null
        pendingHandoffPhotoId = null
        pendingHandoffHasPrev = false
        pendingHandoffDirection = null
    }

    /**
     * Compose 顶卡身份同步守卫：
     * 1. 若刚完成交接的照片已落帧，清理 pendingHandoff 状态；
     * 2. 若连续抢滑已提前进入后续卡片，滞后的中间卡重组到达时保持当前活跃手势不被重置；
     * 3. 常规切批/刷新导致目标脱离牌堆时安全清空交接态并重新绑定顶卡。
     * @return true 表示绑定发生了切换并应重置 UI 拖拽附属态；false 表示保留当前接管状态。
     */
    fun onCompositionSynced(
        composedPhotoId: Long,
        isPhotoInDeck: (Long) -> Boolean = { true }
    ): Boolean {
        val pendingTarget = pendingHandoffPhotoId
        if (pendingTarget == composedPhotoId) {
            clearPendingHandoff()
        } else if (pendingTarget != null && !isPhotoInDeck(pendingTarget)) {
            clearPendingHandoff()
        }
        if (!isCommittingSwipe && pendingHandoffPhotoId == null && currentPhotoId != composedPhotoId) {
            bindPhoto(composedPhotoId)
            return true
        }
        return false
    }

    /**
     * 绑定当前顶层照片身份。当照片切换时调用，彻底终结旧任务。
     */
    fun bindPhoto(photoId: Long) {
        if (currentPhotoId == photoId) return
        cancelAllJobs()
        currentPhotoId = photoId
        gestureEpoch++
        isCommittingSwipe = false
        pendingCommitAction = null
        pendingImpactAction = null
        committingDirection = null
        committingTargetPhotoId = null
        committingTargetHasPrev = false
        if (photoId != pendingHandoffPhotoId) {
            clearPendingHandoff()
        }
        isDragging = false
        dragLogicalX = 0f
        dragLogicalY = 0f
        lastDragIntent = SwipeIntent.NONE
        lastDownActive = false
        lastDownPull = 0f
        pendingTargetDepthP = 0f
        animatingTargetDepthP = 0f
        hasUnsettledDepth = false
        activeBounceX = null
        activeBounceY = null
        activeBounceDepth = null
    }

    /**
     * 取消所有活跃任务
     */
    fun cancelAllJobs() {
        activeSwipeJob?.cancel()
        activeSwipeJob = null
        depthTransitionJob?.cancel()
        depthTransitionJob = null
        dragVisualJob?.cancel()
        dragVisualJob = null
        dragDepthJob?.cancel()
        dragDepthJob = null
    }

    /**
     * 手势开始拖拽时初始化状态（解决 H1 & I1：接管回弹中途的显示位置与景深，消化落差，杜绝瞬移突跳）
     */
    fun onDragStart(
        initialX: Float? = null,
        initialY: Float? = null,
        hThreshold: Float = 0f,
        vThreshold: Float = 0f,
        initialDepth: Float? = null
    ) {
        if (isCommittingSwipe) return

        if (hThreshold > 0f) lastHThreshold = hThreshold
        if (vThreshold > 0f) lastVThreshold = vThreshold
        val ht = if (hThreshold > 0f) hThreshold else lastHThreshold
        val vt = if (vThreshold > 0f) vThreshold else lastVThreshold

        // 判断是否正在打断一个活跃的回弹动画
        val isInterruptingBounce = activeSwipeJob != null && activeSwipeJob!!.isActive

        val resolvedX = when {
            initialX != null -> initialX
            isInterruptingBounce && activeBounceX != null -> activeBounceX!!.value
            else -> 0f
        }

        val resolvedY = when {
            initialY != null -> initialY
            isInterruptingBounce && activeBounceY != null -> activeBounceY!!.value
            else -> 0f
        }

        // 读取接管瞬间的实际景深值
        val currentDepth = when {
            initialDepth != null -> initialDepth
            isInterruptingBounce && activeBounceDepth != null -> activeBounceDepth!!.value
            activeBounceDepth != null -> activeBounceDepth!!.value
            else -> 0f
        }

        cancelAllJobs()
        gestureEpoch++
        isDragging = true

        dragLogicalX = resolvedX
        dragLogicalY = resolvedY

        if (resolvedX != 0f || resolvedY != 0f) {
            lastDragIntent = DeckDepthModel.resolveDragIntent(resolvedX, resolvedY, ht, vt)
            val targetP = DeckDepthModel.computeTargetProgress(resolvedX, resolvedY, ht, vt)

            // 解决 I1：若接管瞬间实际显示景深与位移目标景深存在落差（> 0.05f），
            // 标记存在未消化的落差，后续更新必须启动平滑过渡逐渐追平，严禁直接 snapTo
            val depthDiff = abs(targetP - currentDepth)
            hasUnsettledDepth = depthDiff > 0.05f

            pendingTargetDepthP = targetP
            animatingTargetDepthP = currentDepth
        } else {
            lastDragIntent = SwipeIntent.NONE
            pendingTargetDepthP = 0f
            animatingTargetDepthP = 0f
            hasUnsettledDepth = currentDepth > 0.05f
        }
    }

    /**
     * 手势拖拽结束时标记
     */
    fun onDragEnd() {
        isDragging = false
        dragVisualJob?.cancel()
        dragVisualJob = null
        dragDepthJob?.cancel()
        dragDepthJob = null
    }

    /**
     * 拖拽位移更新（解决 G1: 同步更新逻辑坐标；解决 G2: 即时重定向与反向消除；解决 I1: 渐进消化接管景深落差）
     */
    fun onDragUpdate(
        newX: Float,
        newY: Float,
        hThreshold: Float,
        vThreshold: Float,
        animDepthProgress: Animatable<Float, *>,
        updateJobScope: CoroutineScope = scope,
        directMotion: DeckCardMotionState? = null,
        isDownActive: Boolean = false,
        downPull: Float = 0f
    ) {
        if (isCommittingSwipe) return

        lastHThreshold = hThreshold
        lastVThreshold = vThreshold
        lastDownActive = isDownActive
        lastDownPull = if (isDownActive) downPull.coerceIn(0f, 1f) else 0f

        // 1. 同步更新手势逻辑坐标与状态
        dragLogicalX = newX
        dragLogicalY = newY
        isDragging = true

        val targetDepthP = DeckDepthModel.computeTargetProgress(
            dx = newX,
            dy = newY,
            hThreshold = hThreshold,
            vThreshold = vThreshold,
            isDownActive = isDownActive,
            downPull = lastDownPull
        )
        val currentIntent = DeckDepthModel.resolveDragIntent(
            dx = newX,
            dy = newY,
            hThreshold = hThreshold,
            vThreshold = vThreshold,
            isDownActive = isDownActive
        )
        val isIntentChanged = lastDragIntent != SwipeIntent.NONE && currentIntent != lastDragIntent
        lastDragIntent = currentIntent
        pendingTargetDepthP = targetDepthP

        val currentP = directMotion?.currentDepthProgress ?: animDepthProgress.value
        val diff = abs(targetDepthP - currentP)

        val isTransitionActive = depthTransitionJob != null && depthTransitionJob!!.isActive

        // G2: 识别过渡中的目标反向变化（动画向一个方向推进，但新目标位于反方向）
        val isReversed = isTransitionActive && (
            (animatingTargetDepthP - currentP) * (targetDepthP - currentP) < -0.0001f
        )

        // G2: 识别过渡中的目标跨度大幅更新（如 0.2 -> 0.9）
        val isDrasticTargetChange = isTransitionActive && (
            abs(targetDepthP - animatingTargetDepthP) > 0.05f
        )

        // I1: 接管瞬间若存在未消化落差，必须从当前显示值平滑过渡至新目标
        val shouldStartTransition = (isIntentChanged && diff > 0.05f) ||
                isReversed ||
                isDrasticTargetChange ||
                hasUnsettledDepth

        if (shouldStartTransition) {
            hasUnsettledDepth = false
            dragDepthJob?.cancel()
            dragDepthJob = null
            val handoffFromDirect = directMotion != null && directMotion.useDirectDepth
            // 意图切换、反向、大幅更新或接管未消化落差：立即取消旧动画，从当前进度平滑重定向至最新目标
            depthTransitionJob?.cancel()
            depthTransitionJob = updateJobScope.launch(start = CoroutineStart.UNDISPATCHED) {
                if (handoffFromDirect) {
                    animDepthProgress.snapTo(currentP)
                    directMotion!!.useDirectDepth = false
                }
                animatingTargetDepthP = targetDepthP
                while (isActive) {
                    val target = pendingTargetDepthP
                    animatingTargetDepthP = target
                    val current = animDepthProgress.value
                    if (abs(target - current) < 0.005f) {
                        animDepthProgress.snapTo(target)
                        break
                    }
                    animDepthProgress.animateTo(
                        targetValue = target,
                        animationSpec = tween(durationMillis = 120, easing = FastOutSlowInEasing)
                    )
                    // 循环检测：若在动画执行期间 pendingTarget 又被更新，循环继续追赶；否则退出
                    if (pendingTargetDepthP == target) break
                }
            }
        } else {
            // 若当前无活跃过渡动画，1:1 直接跟手
            if (!isTransitionActive) {
                if (directMotion != null) {
                    dragDepthJob?.cancel()
                    dragDepthJob = null
                    directMotion.directDepthProgress.floatValue = targetDepthP
                    if (!directMotion.useDirectDepth) directMotion.useDirectDepth = true
                } else if (targetDepthP != currentP || dragDepthJob?.isActive == true) {
                    if (dragDepthJob?.isActive != true) {
                        val capturedPhotoId = currentPhotoId
                        val capturedEpoch = gestureEpoch
                        dragDepthJob = updateJobScope.launch {
                            while (isDragging && currentPhotoId == capturedPhotoId && gestureEpoch == capturedEpoch) {
                                val target = pendingTargetDepthP
                                animDepthProgress.snapTo(target)
                                if (target == pendingTargetDepthP) break
                            }
                        }
                    }
                }
            }
            // 若过渡正在进行且属于同向小幅位移，由收敛循环自动吸纳最新 pendingTargetDepthP
        }
    }

    /**
     * 更新视觉位移（带代次与拖拽状态保护）
     */
    fun updateVisualOffset(
        targetX: Float,
        targetY: Float,
        animOffsetX: Animatable<Float, *>,
        animOffsetY: Animatable<Float, *>,
        updateJobScope: CoroutineScope = scope,
        directMotion: DeckCardMotionState? = null
    ) {
        if (isCommittingSwipe || !isDragging) return
        targetOffsetX = targetX
        targetOffsetY = targetY
        if (directMotion != null) {
            dragVisualJob?.cancel()
            dragVisualJob = null
            directMotion.directOffsetX.floatValue = targetX
            directMotion.directOffsetY.floatValue = targetY
            if (!directMotion.useDirectOffset) directMotion.useDirectOffset = true
            return
        }
        if (animOffsetX.value == targetX && animOffsetY.value == targetY) {
            dragVisualJob?.cancel()
            dragVisualJob = null
        } else if (dragVisualJob?.isActive != true) {
            val capturedPhotoId = currentPhotoId
            val capturedEpoch = gestureEpoch
            dragVisualJob = updateJobScope.launch {
                while (isDragging && currentPhotoId == capturedPhotoId && gestureEpoch == capturedEpoch) {
                    val x = targetOffsetX
                    val y = targetOffsetY
                    if (animOffsetX.value != x) animOffsetX.snapTo(x)
                    if (animOffsetY.value != y) animOffsetY.snapTo(y)
                    if (targetOffsetX == x && targetOffsetY == y) break
                }
            }
        }
    }

    /**
     * 同步裁决松手动作（基于最新逻辑坐标，杜绝读取排队中过期动画值）
     */
    fun resolveReleaseAction(
        vx: Float,
        vy: Float,
        hThreshold: Float,
        vThreshold: Float,
        hasPreviousPhoto: Boolean,
        density: Float = DeckDepthModel.REFERENCE_GESTURE_DENSITY
    ): ReleaseAction {
        lastHThreshold = hThreshold
        lastVThreshold = vThreshold
        return DeckDepthModel.resolveReleaseAction(
            dx = dragLogicalX,
            dy = dragLogicalY,
            vx = vx,
            vy = vy,
            hThreshold = hThreshold,
            vThreshold = vThreshold,
            hasPreviousPhoto = hasPreviousPhoto,
            density = density
        )
    }

    private fun transitionToPendingHandoff(
        fromPhotoId: Long,
        direction: ReleaseAction?,
        targetPhotoId: Long?,
        targetHasPrev: Boolean
    ) {
        committingDirection = null
        committingTargetPhotoId = null
        committingTargetHasPrev = false
        isCommittingSwipe = false
        if (targetPhotoId != null && targetPhotoId != fromPhotoId) {
            pendingHandoffFromPhotoId = fromPhotoId
            pendingHandoffPhotoId = targetPhotoId
            pendingHandoffHasPrev = targetHasPrev
            pendingHandoffDirection = direction
        } else {
            clearPendingHandoff()
        }
    }

    private fun beginCommit(
        direction: ReleaseAction,
        targetPhotoId: Long?,
        targetHasPrev: Boolean,
        onArcImpact: (() -> Unit)?,
        onCommitSuccess: () -> Unit
    ): Pair<Long, Long> {
        isCommittingSwipe = true
        isDragging = false
        cancelAllJobs()
        gestureEpoch++
        clearPendingHandoff()
        committingDirection = direction
        committingTargetPhotoId = targetPhotoId
        committingTargetHasPrev = targetHasPrev
        pendingImpactAction = onArcImpact
        pendingCommitAction = onCommitSuccess
        return currentPhotoId to gestureEpoch
    }

    private fun finishCommitIfCurrent(capturedPhotoId: Long, capturedEpoch: Long) {
        if (currentPhotoId == capturedPhotoId && gestureEpoch == capturedEpoch) {
            val dir = committingDirection
            val targetId = committingTargetPhotoId
            val targetPrev = committingTargetHasPrev
            val commit = pendingCommitAction
            pendingCommitAction = null
            transitionToPendingHandoff(
                fromPhotoId = capturedPhotoId,
                direction = dir,
                targetPhotoId = targetId,
                targetHasPrev = targetPrev
            )
            commit?.invoke()
        }
    }

    /**
     * 系统级无缝可打断提交（返回精确的目标照片信息）：
     * 当上一张卡片已经起飞/收尾、用户立刻再次触控屏幕（打算立刻点击大图或连续快滑下一张）时，
     * 立即同步落定上一张的待提交回调（保证幂等仅触发一次），记录重组完成前的交接目标并瞬间释放手势锁。
     */
    fun flushCommitWithTarget(): CommitHandoffResult? {
        if (!isCommittingSwipe) return null
        val fromPhotoId = currentPhotoId
        val dir = committingDirection
        val targetId = committingTargetPhotoId
        val targetPrev = committingTargetHasPrev
        val impact = pendingImpactAction
        val commit = pendingCommitAction
        pendingImpactAction = null
        pendingCommitAction = null
        transitionToPendingHandoff(
            fromPhotoId = fromPhotoId,
            direction = dir,
            targetPhotoId = targetId,
            targetHasPrev = targetPrev
        )
        cancelAllJobs()
        gestureEpoch++
        impact?.invoke()
        commit?.invoke()
        return CommitHandoffResult(
            direction = dir,
            fromPhotoId = fromPhotoId,
            targetPhotoId = targetId,
            targetHasPrev = targetPrev
        )
    }

    /**
     * 系统级无缝可打断提交：
     * @return 若成功刷新并落定了一个进行中的提交，返回其方向；否则返回 null。
     */
    fun flushCommitIfInFlight(): ReleaseAction? = flushCommitWithTarget()?.direction

    /**
     * 执行切图提交并发等待（解决 G1: 从逻辑位移起飞；解决 R3/F1/H2: 身份守卫与双动画并发同步）
     */
    fun commitSwipe(
        commitSpring: AnimationSpec<Float>,
        animDepthProgress: Animatable<Float, *>,
        animOffset: Animatable<Float, *>,
        targetOffset: Float,
        targetDepthP: Float,
        startOffset: Float = animOffset.value,
        depthSpring: AnimationSpec<Float> = commitSpring,
        initialVelocity: Float = 0f,
        direction: ReleaseAction = ReleaseAction.COMMIT_LEFT,
        targetPhotoId: Long? = null,
        targetHasPrev: Boolean = false,
        directMotion: DeckCardMotionState? = null,
        onCommitSuccess: () -> Unit
    ) {
        if (isCommittingSwipe) return
        val (capturedPhotoId, capturedEpoch) = beginCommit(
            direction = direction,
            targetPhotoId = targetPhotoId,
            targetHasPrev = targetHasPrev,
            onArcImpact = null,
            onCommitSuccess = onCommitSuccess
        )

        val handoffDirectOffset = directMotion != null && directMotion.useDirectOffset
        val handoffDirectDepth = directMotion != null && directMotion.useDirectDepth
        val startY = directMotion?.currentOffsetY ?: 0f
        val startDepth = directMotion?.currentDepthProgress ?: animDepthProgress.value

        activeSwipeJob = scope.launch {
            try {
                // 确保动画从逻辑位移处连续起飞，并继承真实甩出初速度
                animOffset.snapTo(startOffset)
                if (handoffDirectOffset) {
                    directMotion!!.offsetY.snapTo(startY)
                    directMotion.useDirectOffset = false
                }
                if (handoffDirectDepth) {
                    animDepthProgress.snapTo(startDepth)
                    directMotion!!.useDirectDepth = false
                }
                coroutineScope {
                    launch { animDepthProgress.animateTo(targetDepthP, depthSpring) }
                    launch {
                        animOffset.animateTo(
                            targetValue = targetOffset,
                            animationSpec = commitSpring,
                            initialVelocity = initialVelocity
                        )
                    }
                }
                finishCommitIfCurrent(capturedPhotoId, capturedEpoch)
            } catch (_: CancellationException) {}
        }.also { frameRate?.track(it) }
    }

    /**
     * 执行上滑回收三段式神灯吸入弧线提交：
     * - 并发驱动弧线飞行 (arcProgress: 0f -> 1f) 与底层景深升格 (animDepthProgress -> 1f)；
     * - 在弧线恰好命中右上角垃圾桶锚点 (arcProgress == 1f) 的同一帧立刻触发 [onArcImpact]（重触感+掀盖合拢+果冻撞击）；
     * - 支持连续快滑无缝打断落定，保证 [onArcImpact] 与 [onCommitSuccess] 严格幂等且只触发一次。
     */
    fun commitTrashArc(
        arcProgress: Animatable<Float, *>,
        animDepthProgress: Animatable<Float, *>,
        depthSpring: AnimationSpec<Float>,
        durationMillis: Int,
        targetPhotoId: Long? = null,
        targetHasPrev: Boolean = false,
        directMotion: DeckCardMotionState? = null,
        onArcImpact: () -> Unit,
        onCommitSuccess: () -> Unit
    ) {
        if (isCommittingSwipe) return
        val (capturedPhotoId, capturedEpoch) = beginCommit(
            direction = ReleaseAction.COMMIT_UP,
            targetPhotoId = targetPhotoId,
            targetHasPrev = targetHasPrev,
            onArcImpact = onArcImpact,
            onCommitSuccess = onCommitSuccess
        )

        val handoffDirectDepth = directMotion != null && directMotion.useDirectDepth
        val startDepth = directMotion?.currentDepthProgress ?: animDepthProgress.value

        activeSwipeJob = scope.launch {
            try {
                if (handoffDirectDepth) {
                    animDepthProgress.snapTo(startDepth)
                    directMotion!!.useDirectDepth = false
                }
                if (directMotion != null && directMotion.useDirectOffset) {
                    directMotion.useDirectOffset = false
                }
                arcProgress.snapTo(0f)
                coroutineScope {
                    launch { animDepthProgress.animateTo(1f, depthSpring) }
                    launch {
                        arcProgress.animateTo(
                            targetValue = 1f,
                            animationSpec = tween(durationMillis = durationMillis, easing = LinearEasing)
                        )
                        if (currentPhotoId == capturedPhotoId && gestureEpoch == capturedEpoch) {
                            val impact = pendingImpactAction
                            pendingImpactAction = null
                            impact?.invoke()
                        }
                    }
                }
                finishCommitIfCurrent(capturedPhotoId, capturedEpoch)
            } catch (_: CancellationException) {}
        }.also { frameRate?.track(it) }
    }

    /** 右滑回看共用一条时间轴；所有图层就位后才撤回索引。 */
    fun commitReturn(
        progress: Animatable<Float, *>,
        targetPhotoId: Long? = null,
        targetHasPrev: Boolean = false,
        directMotion: DeckCardMotionState? = null,
        onCommitSuccess: () -> Unit
    ) {
        if (isCommittingSwipe) return
        val (capturedPhotoId, capturedEpoch) = beginCommit(
            direction = ReleaseAction.COMMIT_RIGHT,
            targetPhotoId = targetPhotoId,
            targetHasPrev = targetHasPrev,
            onArcImpact = null,
            onCommitSuccess = onCommitSuccess
        )

        activeSwipeJob = scope.launch {
            try {
                if (directMotion != null) {
                    if (directMotion.useDirectOffset) directMotion.useDirectOffset = false
                    if (directMotion.useDirectDepth) directMotion.useDirectDepth = false
                }
                progress.snapTo(0f)
                progress.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(DeckReturnModel.DURATION_MILLIS, easing = LinearEasing)
                )
                finishCommitIfCurrent(capturedPhotoId, capturedEpoch)
            } catch (_: CancellationException) {}
        }.also { frameRate?.track(it) }
    }

    /**
     * 执行手势未达阈值或取消时的协同回弹
     */
    fun bounceBack(
        softSpring: AnimationSpec<Float>,
        animDepthProgress: Animatable<Float, *>,
        animOffsetX: Animatable<Float, *>,
        animOffsetY: Animatable<Float, *>,
        startOffsetX: Float = dragLogicalX,
        startOffsetY: Float = dragLogicalY,
        directMotion: DeckCardMotionState? = null,
        onBounceComplete: (() -> Unit)? = null
    ) {
        if (isCommittingSwipe) return
        isDragging = false
        cancelAllJobs()
        gestureEpoch++

        val capturedPhotoId = currentPhotoId
        val capturedEpoch = gestureEpoch

        activeBounceX = animOffsetX
        activeBounceY = animOffsetY
        activeBounceDepth = animDepthProgress

        val handoffDirectOffset = directMotion != null && directMotion.useDirectOffset
        val handoffDirectDepth = directMotion != null && directMotion.useDirectDepth
        val startDepth = directMotion?.currentDepthProgress ?: animDepthProgress.value

        activeSwipeJob = scope.launch {
            try {
                animOffsetX.snapTo(startOffsetX)
                animOffsetY.snapTo(startOffsetY)
                if (handoffDirectOffset) {
                    directMotion!!.useDirectOffset = false
                }
                if (handoffDirectDepth) {
                    animDepthProgress.snapTo(startDepth)
                    directMotion!!.useDirectDepth = false
                }
                coroutineScope {
                    launch { animDepthProgress.animateTo(0f, softSpring) }
                    launch { animOffsetX.animateTo(0f, softSpring) }
                    launch { animOffsetY.animateTo(0f, softSpring) }
                }
                if (currentPhotoId == capturedPhotoId && gestureEpoch == capturedEpoch) {
                    activeBounceX = null
                    activeBounceY = null
                    activeBounceDepth = null
                    onBounceComplete?.invoke()
                }
            } catch (_: CancellationException) {}
        }.also { frameRate?.track(it) }
    }
}
