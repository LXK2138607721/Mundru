package com.lumina.cleaner.ui.deck

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * 下拉反弹入桶上膛状态机。
 * - IDLE: 尚未进入有效下拉锥（或从 ARMED 竖直撤回原点附近，可再次垂直拉过 D 重新上膛）
 * - PULLING: 在下拉入锥内蓄力但尚未达到阈值 D（或从 ARMED 竖直回落至 <= 0.78D）
 * - ARMED: 已达 D 且仍在锥内，亮起回收站反馈与 44° 桶盖
 * - DISARMED: 在保持线外偏出保持锥，或触发明确横/上锁，本指生命周期内禁止再次上膛
 */
enum class DownArm {
    IDLE,
    PULLING,
    ARMED,
    DISARMED
}

internal enum class DownOriginCheck {
    ELIGIBLE,
    OUTSIDE,
    PENDING_BOUNDS
}

@Immutable
data class ReleaseDecision(
    val action: ReleaseAction,
    val launch: TrashLaunchMode? = null
)

@Immutable
data class ReleaseSample(
    val rawDx: Float,
    val rawDy: Float,
    val logicalDx: Float,
    val logicalDy: Float,
    val vx: Float,
    val vy: Float,
    val hThreshold: Float,
    val vThreshold: Float,
    val downThreshold: Float,
    val hasPreviousPhoto: Boolean,
    val density: Float = DeckDepthModel.REFERENCE_GESTURE_DENSITY,
    val canceled: Boolean = false,
    val downEligible: Boolean = true,
    val horizontalLocked: Boolean = false,
    val downWasEverArmed: Boolean = false,
    val downCycleAnchorX: Float = 0f
)

@Immutable
data class ReleasePose(
    val translationX: Float,
    val translationY: Float,
    val scaleX: Float,
    val scaleY: Float = scaleX,
    val rotationX: Float = 0f,
    val rotationY: Float = 0f,
    val rotationZ: Float = 0f,
    val pull: Float = 0f,
    val rawDx: Float = translationX
)

/**
 * 无形弹弓下拉入桶纯函数判定与连续阻尼模型 (DownSlingGestureModel)。
 *
 * 设计铁律：
 * 1. 只读取本次按下以来的原始位移 (rawDx, rawDy)，绝不使用首卡阻力后的逻辑 X 或阻尼后 Y；
 * 2. 无快速下甩旁路：必须拖过 D 且在上一有效 MOVE 样本已进入 ARMED 预告态，松手仍过 0.78D 保持线且未高速上推撤回；
 * 3. 一旦进入过 ARMED，即便快速上推越过原点也不得被判成上甩删除 (UP_FLICK)。
 */
object DownSlingGestureModel {

    const val ENTRY_CONE_RATIO = 0.42f
    const val HOLD_CONE_RATIO = 0.50f
    const val DISARM_DISTANCE_FRACTION = 0.78f
    const val THRESHOLD_HEIGHT_FRACTION = 0.115f
    const val THRESHOLD_MIN_DP = 80f
    const val THRESHOLD_MAX_DP = 108f
    const val HORIZONTAL_LOCK_MIN_DP = 16f
    const val HORIZONTAL_LOCK_AFTER_ARM_MIN_DP = 48f
    const val RETRACT_UP_VELOCITY_DP_PER_SEC = -450f
    const val DAMPING_MAX_MULTIPLIER = 1.45f
    const val DAMPING_DISABLE_DECAY_FRACTION = 0.35f
    const val DRAG_MAX_SCALE_DROP = 0.075f
    const val DRAG_MAX_TILT_X_DEG = -7f
    const val DRAG_MAX_ROTATION_Z_DEG = 5f

    private fun safeFinite(v: Float): Float = if (v.isFinite()) v else 0f

    private fun safeDensity(density: Float): Float =
        if (density.isFinite() && density > 0f) density else DeckDepthModel.REFERENCE_GESTURE_DENSITY

    /** 上膛阈值 D = clamp(0.115 * 舞台可用高度, 80dp, 108dp) */
    fun downThresholdPx(viewportHeightPx: Float, density: Float): Float {
        val d = safeDensity(density)
        val h = if (viewportHeightPx.isFinite() && viewportHeightPx > 0f) viewportHeightPx else 0f
        return (h * THRESHOLD_HEIGHT_FRACTION).coerceIn(THRESHOLD_MIN_DP * d, THRESHOLD_MAX_DP * d)
    }

    /**
     * 前置横向锁：
     * - 未进入过下拉上膛 ([downWasEverArmed] == false)：横向原始位移 >= 16dp 且命中既有横向锥 (|dx| >= 0.60|dy|)，
     *   严格拦截首卡斜滑与任意横向起手；
     * - 已经过有效垂直上膛 ([downWasEverArmed] == true)：原点附近复位时容忍自然拇指横偏，
     *   仅在明确横向滑动 (|dx| >= 48dp 且 |dx| >= 0.60|dy|) 时永久锁死本次手势的下拉能力。
     */
    fun isHorizontalLockTriggered(
        rawDx: Float,
        rawDy: Float,
        density: Float,
        downWasEverArmed: Boolean = false
    ): Boolean {
        val d = safeDensity(density)
        val absDx = abs(safeFinite(rawDx))
        val absDy = abs(safeFinite(rawDy))
        val minHorizontalDp = if (downWasEverArmed) HORIZONTAL_LOCK_AFTER_ARM_MIN_DP else HORIZONTAL_LOCK_MIN_DP
        return absDx >= minHorizontalDp * d && absDx >= absDy * DeckDepthModel.HORIZONTAL_DIRECTION_RATIO
    }

    /** 根据本次原始位移更新下拉上膛回滞状态 */
    fun nextDownArm(
        previous: DownArm,
        rawDx: Float,
        rawDy: Float,
        threshold: Float,
        blocked: Boolean,
        allowConeExitReset: Boolean = false
    ): DownArm {
        if (blocked || !threshold.isFinite() || threshold <= 0f || !rawDx.isFinite() || !rawDy.isFinite()) {
            return DownArm.DISARMED
        }
        if (previous == DownArm.DISARMED) return DownArm.DISARMED

        val absDx = abs(rawDx)
        val inEntryCone = rawDy > 0f && absDx <= ENTRY_CONE_RATIO * rawDy
        val inHoldCone = rawDy > 0f && absDx <= HOLD_CONE_RATIO * rawDy

        return when (previous) {
            DownArm.ARMED -> {
                when {
                    // 先判定是否已竖直撤回至 0.78D 保持线以内（含快速推回原点跨过 dy <= 0），允许后续重新拉过 D 上膛
                    rawDy <= DISARM_DISTANCE_FRACTION * threshold -> {
                        if (inEntryCone) DownArm.PULLING else DownArm.IDLE
                    }
                    // 仍停留在保持线外却离开 0.50 保持锥：
                    // 若正在从深拉高点竖直回撤复位（allowConeExitReset=true），仅退膛回 IDLE 允许下轮重上膛；
                    // 否则视为横向侧滑取消，本指永久禁用
                    !inHoldCone -> {
                        if (allowConeExitReset) DownArm.IDLE else DownArm.DISARMED
                    }
                    else -> DownArm.ARMED
                }
            }
            DownArm.IDLE, DownArm.PULLING -> {
                when {
                    rawDy >= threshold && inEntryCone -> DownArm.ARMED
                    inEntryCone -> DownArm.PULLING
                    else -> DownArm.IDLE
                }
            }
            DownArm.DISARMED -> DownArm.DISARMED
        }
    }

    /** 原点导数为 1 的渐近下拉阻尼位移：visualY = M * (1 - exp(-max(dy, 0) / M)), M = 1.45 * D */
    fun dampedDownY(rawDy: Float, threshold: Float): Float {
        if (!rawDy.isFinite() || rawDy <= 0f || !threshold.isFinite() || threshold <= 0f) return 0f
        val m = DAMPING_MAX_MULTIPLIER * threshold
        return (m * (1.0 - exp((-rawDy / m).toDouble()))).toFloat()
    }

    /** 在入锥边沿 (0.42..0.60) 以 smoothstep 柔和混入/退出下拉阻尼，避免跨锥一帧跳变 */
    fun downConeBlendWeight(rawDx: Float, rawDy: Float): Float {
        if (!rawDx.isFinite() || !rawDy.isFinite() || rawDy <= 0f) return 0f
        val ratio = abs(rawDx) / rawDy
        return 1f - DeckTrashArcModel.smoothRange(ENTRY_CONE_RATIO, DeckDepthModel.HORIZONTAL_DIRECTION_RATIO, ratio)
    }

    /**
     * 禁用态单调递减阻尼上限：
     * - 未禁用时维持原上限（通常为 1f）；
     * - 进入横向锁或 DISARMED 后先截断至当前平滑锥权（0.60 边界与原点上方本就为 0，零跳变），
     *   再随后续拖拽行程在 0.35D 内平滑衰减至 0 且本指内永不回升，消除“已锁死却仍带橡皮筋阻尼”的错觉。
     */
    fun nextDownDampingCap(
        previousCap: Float,
        rawDx: Float,
        rawDy: Float,
        stepDistancePx: Float,
        threshold: Float,
        downDisabled: Boolean
    ): Float {
        val prev = if (previousCap.isFinite()) previousCap.coerceIn(0f, 1f) else 1f
        if (!downDisabled) return prev
        val capped = minOf(prev, downConeBlendWeight(rawDx, rawDy))
        if (capped <= 0f) return 0f
        val decaySpan = if (threshold.isFinite() && threshold > 0f) {
            threshold * DAMPING_DISABLE_DECAY_FRACTION
        } else {
            1f
        }
        val step = if (stepDistancePx.isFinite() && stepDistancePx > 0f) {
            stepDistancePx / decaySpan
        } else {
            0f
        }
        return (capped - step).coerceIn(0f, 1f)
    }

    /**
     * 连续无跳变的下拉视觉纵位移：
     * 结合平滑锥权 [downConeBlendWeight] 与禁用态单调上限 [dampingCap] 在 0.42..0.60 及禁用退场阶段
     * C0/C1 连续过渡至原始 newY，既避免边界单帧跳变，也在横向锁/侧滑禁用后关闭虚假下拉阻尼。
     */
    fun visualDownY(
        newY: Float,
        rawDx: Float,
        rawDy: Float,
        threshold: Float,
        downEligible: Boolean,
        upLocked: Boolean,
        dampingCap: Float = 1f
    ): Float {
        if (!newY.isFinite() || newY <= 0f || !downEligible || upLocked) return safeFinite(newY)
        val cap = if (dampingCap.isFinite()) dampingCap.coerceIn(0f, 1f) else 0f
        if (cap <= 0f) return newY
        val blend = minOf(downConeBlendWeight(rawDx, rawDy), cap)
        if (blend <= 0f) return newY
        val damped = dampedDownY(newY, threshold)
        return newY + (damped - newY) * blend
    }

    /**
     * 按当前新首卡 ID/批次精确核验下拉起手点是否位于新卡纸面内：
     * - 稳态直接命中实测 [matchedRestingBounds]；
     * - 抢滑交接尚未落位 [matchedRestingBounds] 时，按当前新卡自身已知比例调用 [measurePaper] 计算舞台局部纸框，
     *   绝不沿用上一张卡矩形；
     * - 舞台尺寸或照片比例均未知时返回 [DownOriginCheck.PENDING_BOUNDS]（fail-closed，等待实测就绪后再放行）。
     */
    internal fun checkDownOriginAgainstCard(
        downPosInStage: Offset,
        downRootPos: Offset?,
        matchedRestingBounds: DeckFrontCardBounds?,
        stageWidthPx: Int,
        stageHeightPx: Int,
        horizontalPadPx: Float,
        knownAspectRatio: Float?,
        density: Float,
        inflatePx: Float = 16f
    ): DownOriginCheck {
        if (matchedRestingBounds != null && downRootPos != null) {
            return if (matchedRestingBounds.outerInRoot.inflate(inflatePx).contains(downRootPos)) {
                DownOriginCheck.ELIGIBLE
            } else {
                DownOriginCheck.OUTSIDE
            }
        }
        val pad = if (horizontalPadPx.isFinite() && horizontalPadPx >= 0f) horizontalPadPx else 0f
        val validRatio = knownAspectRatio?.takeIf { it.isFinite() && it > 0f }
        if (stageWidthPx > 0 && stageHeightPx > 0 && validRatio != null) {
            val availW = (stageWidthPx - (pad * 2f).roundToInt()).coerceAtLeast(1)
            val geom = measurePaper(availW, stageHeightPx, validRatio, density)
            val outerInStage = geom.outer.translate(pad, 0f)
            return if (outerInStage.inflate(inflatePx).contains(downPosInStage)) {
                DownOriginCheck.ELIGIBLE
            } else {
                DownOriginCheck.OUTSIDE
            }
        }
        return DownOriginCheck.PENDING_BOUNDS
    }

    /** 计算下拉方向连续蓄力拉力 q ∈ [0, 1] */
    fun downDragPull(rawDx: Float, rawDy: Float, threshold: Float, activeDown: Boolean): Float {
        if (!activeDown || !rawDy.isFinite() || rawDy <= 0f || !threshold.isFinite() || threshold <= 0f) return 0f
        val q = (rawDy / threshold).coerceIn(0f, 1f)
        return (q * downConeBlendWeight(rawDx, rawDy)).coerceIn(0f, 1f)
    }

    /** 下拉蓄力微缩 (1.0 -> 0.925) */
    fun downDragScale(pull: Float): Float =
        1f - DRAG_MAX_SCALE_DROP * DeckTrashArcModel.smooth(pull)

    /** 下拉蓄力 X 轴后倾 (0° -> -7°) */
    fun downDragTiltXDegrees(pull: Float): Float =
        DRAG_MAX_TILT_X_DEG * DeckTrashArcModel.smooth(pull)

    /** 下拉蓄力 Z 轴轻偏 (±5°) */
    fun downDragRotationZDegrees(rawDx: Float, threshold: Float, pull: Float): Float {
        if (!rawDx.isFinite() || !threshold.isFinite() || threshold <= 0f) return 0f
        val norm = (rawDx / (threshold * ENTRY_CONE_RATIO)).coerceIn(-1f, 1f)
        return norm * DRAG_MAX_ROTATION_Z_DEG * DeckTrashArcModel.smooth(pull)
    }

    /**
     * 释放裁决：
     * 1. 取消一律回弹；
     * 2. 既有右/左/上优先级保持不变，但若本指曾进入过下拉上膛，则否决上甩删除；
     * 3. 只有上一有效 MOVE 样本已上膛、终位仍在保持锥与 0.78D 线外、且无高速上推撤回时提交 DOWN_SLINGSHOT。
     */
    fun resolveRelease(sample: ReleaseSample, arm: DownArm): ReleaseDecision {
        if (sample.canceled) return ReleaseDecision(ReleaseAction.BOUNCE)

        val base = DeckDepthModel.resolveReleaseAction(
            dx = sample.logicalDx,
            dy = sample.logicalDy,
            vx = sample.vx,
            vy = sample.vy,
            hThreshold = sample.hThreshold,
            vThreshold = sample.vThreshold,
            hasPreviousPhoto = sample.hasPreviousPhoto,
            density = sample.density
        )
        when (base) {
            ReleaseAction.COMMIT_RIGHT,
            ReleaseAction.BOUNCE_RIGHT_FIRST,
            ReleaseAction.COMMIT_LEFT -> return ReleaseDecision(base)
            ReleaseAction.COMMIT_UP -> {
                return if (sample.downWasEverArmed) {
                    ReleaseDecision(ReleaseAction.BOUNCE)
                } else {
                    ReleaseDecision(ReleaseAction.COMMIT_UP, TrashLaunchMode.UP_FLICK)
                }
            }
            ReleaseAction.BOUNCE -> Unit
        }

        val d = safeDensity(sample.density)
        val vyD = safeFinite(sample.vy) / d
        val rawDx = safeFinite(sample.rawDx)
        val rawDy = safeFinite(sample.rawDy)
        val evalDx = if (sample.downWasEverArmed) rawDx - safeFinite(sample.downCycleAnchorX) else rawDx
        val validThreshold = sample.downThreshold.isFinite() && sample.downThreshold > 0f
        val pastHoldLine = validThreshold && rawDy > DISARM_DISTANCE_FRACTION * sample.downThreshold
        val insideHoldCone = rawDy > 0f && abs(evalDx) <= HOLD_CONE_RATIO * rawDy
        val notRetractingUp = vyD > RETRACT_UP_VELOCITY_DP_PER_SEC

        return if (sample.downEligible &&
            !sample.horizontalLocked &&
            arm == DownArm.ARMED &&
            pastHoldLine &&
            insideHoldCone &&
            notRetractingUp
        ) {
            ReleaseDecision(ReleaseAction.COMMIT_UP, TrashLaunchMode.DOWN_SLINGSHOT)
        } else {
            ReleaseDecision(ReleaseAction.BOUNCE)
        }
    }
}

/**
 * 单指下拉周期跟踪器（主舞台与手势教学共用）：
 * - 首轮未上膛前严格使用初始起手点原始位移 (cycleAnchorX = 0)，零放宽首卡斜滑与前置 16dp 横向锁；
 * - 一旦完成过有效垂直上膛，记录本轮深拉峰值点，精准区分「竖直回撤复位」与「横向侧滑取消 / 原点横滑」：
 *   1. 从深拉高点沿竖直回撤通道上推时，经过 0.78D..D 窄锥口仅退膛回 IDLE/PULLING，绝不误锁永久 DISARMED 或横向锁；
 *   2. 竖直回撤至保持线以内且纵位移持续回落时平滑更新本轮基准 cycleAnchorX（横滑或重新下拉即冻结），消除多轮往复累计横偏；
 *   3. 保持线外侧滑取消、或复位后明确横向滑动 (>= 48dp 且命中 0.60 横向锥) 仍立即永久锁死并平滑退出阻尼。
 */
internal class DownPullCycleTracker {
    var downArm: DownArm = DownArm.IDLE
        private set
    var downWasEverArmed: Boolean = false
        private set
    var horizontalLocked: Boolean = false
        private set
    var upLocked: Boolean = false
        private set
    var downDampingCap: Float = 1f
        private set
    var cycleAnchorX: Float = 0f
        private set
    var visualAnchorX: Float = 0f
        private set

    private var armedInCurrentCycle: Boolean = false
    private var armedPeakDx: Float = 0f
    private var armedPeakDy: Float = 0f
    private var seenRetractBelowHoldLine: Boolean = false
    private var retractMinDx: Float = 0f
    private var retractMinDy: Float = Float.POSITIVE_INFINITY

    fun update(
        rawDx: Float,
        rawDy: Float,
        stepDx: Float,
        stepDy: Float,
        threshold: Float,
        touchSlop: Float,
        density: Float,
        downEligible: Boolean,
        hasPreviousPhoto: Boolean
    ): DownArm {
        val d = if (density.isFinite() && density > 0f) density else DeckDepthModel.REFERENCE_GESTURE_DENSITY
        val safeDx = if (rawDx.isFinite()) rawDx else 0f
        val safeDy = if (rawDy.isFinite()) rawDy else 0f
        val safeStepDx = if (stepDx.isFinite()) stepDx else 0f
        val safeStepDy = if (stepDy.isFinite()) stepDy else 0f
        val stepDist = kotlin.math.hypot(safeStepDx, safeStepDy)
        val validThreshold = threshold.isFinite() && threshold > 0f

        val isVerticalRetractFromPeak = if (armedInCurrentCycle && armedPeakDy > 0f) {
            val retractDy = armedPeakDy - safeDy
            val lateralFromPeak = abs(safeDx - armedPeakDx)
            val withinPeakRetractCone = retractDy >= 4f * d &&
                lateralFromPeak <= maxOf(
                    DownSlingGestureModel.HORIZONTAL_LOCK_MIN_DP * d,
                    DownSlingGestureModel.HOLD_CONE_RATIO * retractDy
                )
            if (!seenRetractBelowHoldLine) {
                withinPeakRetractCone
            } else {
                // 已撤回至保持线以内：仅当仍继续竖直向上回撤、或停在回撤最低点附近未发生横向逃逸时视为回撤中
                val lateralFromMin = abs(safeDx - retractMinDx)
                val movingUpVertically = safeDy < retractMinDy &&
                    lateralFromMin <= maxOf(
                        DownSlingGestureModel.HORIZONTAL_LOCK_MIN_DP * d,
                        DeckDepthModel.HORIZONTAL_DIRECTION_RATIO * (retractMinDy - safeDy)
                    )
                val lingeringNearMin = lateralFromMin < DownSlingGestureModel.HORIZONTAL_LOCK_AFTER_ARM_MIN_DP * d &&
                    safeDy < retractMinDy + 12f * d
                withinPeakRetractCone && (movingUpVertically || lingeringNearMin)
            }
        } else {
            false
        }

        if (armedInCurrentCycle && !horizontalLocked && downArm != DownArm.DISARMED && validThreshold) {
            val holdLine = DownSlingGestureModel.DISARM_DISTANCE_FRACTION * threshold
            if (!seenRetractBelowHoldLine) {
                if (safeDy <= holdLine && isVerticalRetractFromPeak) {
                    seenRetractBelowHoldLine = true
                    retractMinDy = safeDy
                    retractMinDx = safeDx
                    cycleAnchorX = safeDx
                }
            } else {
                val lateralFromMin = abs(safeDx - retractMinDx)
                if (safeDy < retractMinDy &&
                    lateralFromMin <= maxOf(
                        DownSlingGestureModel.HORIZONTAL_LOCK_MIN_DP * d,
                        DeckDepthModel.HORIZONTAL_DIRECTION_RATIO * (retractMinDy - safeDy)
                    )
                ) {
                    // 持续竖直向上复位：跟踪真实复位起点
                    retractMinDy = safeDy
                    retractMinDx = safeDx
                    cycleAnchorX = safeDx
                } else if (safeDy >= retractMinDy + 12f * d ||
                    lateralFromMin >= DownSlingGestureModel.HORIZONTAL_LOCK_AFTER_ARM_MIN_DP * d
                ) {
                    // 开始重新下拉或出现明确横向移动：立刻冻结本轮横向基准
                    armedInCurrentCycle = false
                    armedPeakDy = 0f
                    seenRetractBelowHoldLine = false
                    retractMinDy = Float.POSITIVE_INFINITY
                }
            }
        }

        val effDx = if (downWasEverArmed) safeDx - cycleAnchorX else safeDx

        if (!horizontalLocked) {
            val triggered = if (!downWasEverArmed) {
                DownSlingGestureModel.isHorizontalLockTriggered(safeDx, safeDy, d, downWasEverArmed = false)
            } else if (isVerticalRetractFromPeak) {
                false
            } else {
                val cycleHorizontal = DownSlingGestureModel.isHorizontalLockTriggered(
                    rawDx = effDx,
                    rawDy = safeDy,
                    density = d,
                    downWasEverArmed = true
                )
                val visibleDx = if (!hasPreviousPhoto && safeDx > 0f) safeDx * 0.28f else abs(safeDx)
                val visibleHorizontal = visibleDx >= DownSlingGestureModel.HORIZONTAL_LOCK_AFTER_ARM_MIN_DP * d &&
                    abs(safeDx) >= abs(safeDy) * DeckDepthModel.HORIZONTAL_DIRECTION_RATIO
                cycleHorizontal || visibleHorizontal
            }
            if (triggered) {
                horizontalLocked = true
            }
        }

        if (!upLocked && !downWasEverArmed && safeDy < -touchSlop &&
            abs(safeDy) >= abs(safeDx) * DeckDepthModel.VERTICAL_UP_DIRECTION_RATIO
        ) {
            upLocked = true
        }

        val downBlocked = !downEligible || horizontalLocked || upLocked
        val prevArm = downArm
        val nextArm = DownSlingGestureModel.nextDownArm(
            previous = prevArm,
            rawDx = effDx,
            rawDy = safeDy,
            threshold = threshold,
            blocked = downBlocked,
            allowConeExitReset = isVerticalRetractFromPeak
        )
        downArm = nextArm

        if (nextArm == DownArm.ARMED) {
            downWasEverArmed = true
            if (prevArm != DownArm.ARMED) {
                armedInCurrentCycle = true
                armedPeakDx = safeDx
                armedPeakDy = safeDy
                seenRetractBelowHoldLine = false
                retractMinDy = Float.POSITIVE_INFINITY
            } else if (safeDy >= armedPeakDy) {
                armedPeakDx = safeDx
                armedPeakDy = safeDy
            }
        } else if (nextArm == DownArm.DISARMED) {
            armedInCurrentCycle = false
            armedPeakDy = 0f
            seenRetractBelowHoldLine = false
            retractMinDy = Float.POSITIVE_INFINITY
        }

        downDampingCap = DownSlingGestureModel.nextDownDampingCap(
            previousCap = downDampingCap,
            rawDx = effDx,
            rawDy = safeDy,
            stepDistancePx = stepDist,
            threshold = threshold,
            downDisabled = downBlocked || nextArm == DownArm.DISARMED
        )

        if (safeDy <= 0f) {
            visualAnchorX = cycleAnchorX
        } else {
            val delta = cycleAnchorX - visualAnchorX
            val maxStep = maxOf(stepDist * 1.5f, 2f * d)
            visualAnchorX = if (abs(delta) <= maxStep) {
                cycleAnchorX
            } else {
                visualAnchorX + if (delta > 0f) maxStep else -maxStep
            }
        }

        return nextArm
    }

    fun effectiveDx(rawDx: Float): Float {
        val safeDx = if (rawDx.isFinite()) rawDx else 0f
        return if (downWasEverArmed) safeDx - cycleAnchorX else safeDx
    }

    fun visualEffectiveDx(rawDx: Float): Float {
        val safeDx = if (rawDx.isFinite()) rawDx else 0f
        return if (downWasEverArmed) safeDx - visualAnchorX else safeDx
    }
}
