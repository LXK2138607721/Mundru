package com.lumina.cleaner.ui.deck

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 手势拖拽阶段的意图方向
 */
enum class SwipeIntent {
    NONE,
    LEFT,
    UP,
    DOWN,
    RIGHT
}

/**
 * 松手时刻的手势最终决策动作（历史命名：COMMIT_UP 统一表示「暂存入应用内回收站」，
 * 具体由 [TrashLaunchMode.UP_FLICK] 或 [TrashLaunchMode.DOWN_SLINGSHOT] 区分起飞动画）
 */
enum class ReleaseAction {
    COMMIT_RIGHT,
    BOUNCE_RIGHT_FIRST,
    COMMIT_LEFT,
    COMMIT_UP,
    BOUNCE
}

/**
 * 底层卡片在特定进度 p 下的几何尺寸与景深参数
 */
data class DeckDepthMetrics(
    val scale: Float,
    val offsetYDp: Float,
    val blurDp: Float,
    val scrimAlpha: Float,
    val softShadowLevel: Float = DeckDepthModel.SECOND_REST_SOFT_SHADOW_LEVEL
)

/**
 * 后排实体相片纸的确定性凌乱散排姿态（基于每张照片身份 + 批次内固定奇偶位生成）：
 * - 相邻后卡保证左右反向偏转，形成自然随手堆叠、上下左右错落露角的桌面照片堆视觉；
 * - 随晋升进度连续归零至 `(0, 0, 0°)`，切卡、回看与抢滑全程像素级零跳变。
 */
internal data class DeckScatterPose(
    val offsetXDp: Float,
    val offsetYDp: Float,
    val rotationZ: Float
)

/**
 * 第四层地平线预备卡片（即将进入第三层）的几何、模糊与透明度参数。
 * 用于在大图/高竖图位于第 4 张时，随第 1 张拖拽进度 1:1 丝滑显露或隐退，彻底消除切图瞬间的 1 帧突兀弹出。
 */
data class DeckFourthMetrics(
    val scale: Float,
    val offsetYDp: Float,
    val blurDp: Float,
    val scrimAlpha: Float,
    val alpha: Float,
    val softShadowLevel: Float = DeckDepthModel.FOURTH_REST_SOFT_SHADOW_LEVEL
)

/**
 * 最后一张照片背后「液态玻璃结算卡」随拖拽进度 p ∈ [0, 1] 实时浮现与对焦的几何参数：
 * - p = 0: 完全隐形待命（alpha = 0f，避免在最后一张横图背后穿帮露底）；
 * - 0 < p < 1: 随左滑/上滑丝绒般淡入、由 0.93x 推进至 1.00x、由 16dp 轻浮至 0dp 并同步对焦；
 * - p = 1: 与正式可交互的结算卡片 100% 像素级重合，实现零跳变原地交接。
 */
data class DeckCompletionMetrics(
    val scale: Float,
    val offsetYDp: Float,
    val blurDp: Float,
    val alpha: Float
)

/**
 * 卡片舞台底层景深与手势决策纯函数模型
 *
 * 统一管理拖拽预览进度、松手提交裁决、以及第二/第三层卡片的几何与模糊插值。
 */
object DeckDepthModel {

    // 默认常量参数（与 CardStack 保持一致；上滑快甩以 3.0x 旗舰密度为基准按 dp / dp/s 换算，保证各像素密度屏幕物理手感一致且不抬高门槛）
    const val REFERENCE_GESTURE_DENSITY = 3f
    const val FAST_SWIPE_MIN_VELOCITY_HORIZONTAL = 450f
    const val FAST_SWIPE_MIN_DISTANCE_HORIZONTAL = 25f
    const val FAST_SWIPE_MIN_VELOCITY_VERTICAL = -350f
    const val FAST_SWIPE_MIN_DISTANCE_VERTICAL = -18f
    const val FAST_SWIPE_MIN_VELOCITY_VERTICAL_DP = FAST_SWIPE_MIN_VELOCITY_VERTICAL / REFERENCE_GESTURE_DENSITY
    const val FAST_SWIPE_MIN_DISTANCE_VERTICAL_DP = FAST_SWIPE_MIN_DISTANCE_VERTICAL / REFERENCE_GESTURE_DENSITY

    const val HORIZONTAL_DIRECTION_RATIO = 0.6f
    const val VERTICAL_UP_DIRECTION_RATIO = 0.65f

    internal const val SECOND_LAYER_SCATTER_WEIGHT = 1.0f
    internal const val THIRD_LAYER_SCATTER_WEIGHT = 1.45f
    internal const val FOURTH_LAYER_SCATTER_WEIGHT = 1.80f

    // 全卡统一真 2D 高斯柔和外投影强度系数（乘以基准 18dp 扩散与基准透明度的连续缩放因子，槽位晋升零跳变）
    internal const val FRONT_SOFT_SHADOW_LEVEL = 1.00f
    internal const val SECOND_REST_SOFT_SHADOW_LEVEL = 0.78f
    internal const val THIRD_REST_SOFT_SHADOW_LEVEL = 0.56f
    internal const val FOURTH_REST_SOFT_SHADOW_LEVEL = 0.42f

    private fun mixHash(value: Long): Long {
        var z = value + -7046029254386353131L
        z = (z xor (z ushr 30)) * -4658895280553007687L
        z = (z xor (z ushr 27)) * -7723592293110705685L
        return z xor (z ushr 31)
    }

    /**
     * 为每张照片生成固定的第二层静息凌乱姿态：
     * - [batchRank] 为批次起始时的稳定序号，保证相邻两张卡严格左右反向倾斜（奇数右倾、偶数左倾），
     *   类似图二中第二张向右微倾、第三张向左大幅探头露出的实体照片堆层次；
     * - 角度与位移幅度由 [photoId] 确定性哈希驱动，每张照片各自保持独特凌乱角度，跨层晋升零跳变。
     */
    internal fun scatterPoseFor(photoId: Long, batchRank: Int): DeckScatterPose {
        val h = mixHash(photoId)
        val uRot = ((h and 0xFFFFL).toFloat() / 65535f)
        val uX = (((h ushr 16) and 0xFFFFL).toFloat() / 65535f)
        val uY = (((h ushr 32) and 0xFFFFL).toFloat() / 65535f)
        val side = if ((batchRank and 1) == 1) 1f else -1f
        return DeckScatterPose(
            offsetXDp = side * (8.5f + 6.5f * uX),
            offsetYDp = -26f + 16f * uY,
            rotationZ = side * (2.8f + 1.8f * uRot)
        )
    }

    internal fun secondLayerScatterWeight(progress: Float): Float =
        SECOND_LAYER_SCATTER_WEIGHT * (1f - progress.coerceIn(0f, 1f))

    internal fun thirdLayerScatterWeight(progress: Float): Float {
        val p = progress.coerceIn(0f, 1f)
        return THIRD_LAYER_SCATTER_WEIGHT + (SECOND_LAYER_SCATTER_WEIGHT - THIRD_LAYER_SCATTER_WEIGHT) * p
    }

    internal fun fourthLayerScatterWeight(progress: Float): Float {
        val p = progress.coerceIn(0f, 1f)
        return FOURTH_LAYER_SCATTER_WEIGHT + (THIRD_LAYER_SCATTER_WEIGHT - FOURTH_LAYER_SCATTER_WEIGHT) * p
    }

    /**
     * 根据拖拽位移推导当前意图方向（对齐操作阈值与松手决策优先级）
     *
     * 规则：
     * 1. 若当前位移已满足某操作的提交阈值，按操作优先级（右 -> 左 -> 上）判定，确保预览与最终操作语义 100% 一致；
     * 2. 未达阈值阶段，按方向比例与优先级（右 -> 左 -> 上）判定；
     * 3. 其他情况（包括纯下滑、斜向平局等）-> 无推进意图 (NONE)。
     */
    fun resolveDragIntent(
        dx: Float,
        dy: Float,
        hThreshold: Float = 0f,
        vThreshold: Float = 0f,
        isDownActive: Boolean = false
    ): SwipeIntent {
        val absDx = abs(dx)
        val absDy = abs(dy)

        // 阶段 1：若位移已满足某动作的提交阈值，优先使用与松手一致的操作优先级
        if (hThreshold > 0f && vThreshold > 0f) {
            val reachedRight = dx > hThreshold && absDx >= absDy * HORIZONTAL_DIRECTION_RATIO
            val reachedLeft = dx < -hThreshold && absDx >= absDy * HORIZONTAL_DIRECTION_RATIO
            val reachedUp = dy < -vThreshold && absDy >= absDx * VERTICAL_UP_DIRECTION_RATIO

            if (reachedRight) return SwipeIntent.RIGHT
            if (reachedLeft) return SwipeIntent.LEFT
            if (reachedUp) return SwipeIntent.UP
        }

        if (isDownActive && dy > 0f) return SwipeIntent.DOWN

        // 阶段 2：未达阈值阶段，按方向比例判定意图
        return when {
            dx > 0f && absDx >= absDy * HORIZONTAL_DIRECTION_RATIO -> SwipeIntent.RIGHT
            dx < 0f && absDx >= absDy * HORIZONTAL_DIRECTION_RATIO -> SwipeIntent.LEFT
            dy < 0f && absDy >= absDx * VERTICAL_UP_DIRECTION_RATIO -> SwipeIntent.UP
            else -> SwipeIntent.NONE
        }
    }

    /**
     * 根据拖拽位移与阈值计算目标揭露进度 p ∈ [0, 1]
     *
     * 规则：
     * - 左滑前进时跟随 (-dx / hThreshold)
     * - 上滑前进时跟随 (-dy / vThreshold)
     * - 有效下拉时跟随 downPull
     * - 右滑回看、非入锥下滑或无推进意图时目标为 0f
     */
    fun computeTargetProgress(
        dx: Float,
        dy: Float,
        hThreshold: Float,
        vThreshold: Float,
        isDownActive: Boolean = false,
        downPull: Float = 0f
    ): Float {
        if (hThreshold <= 0f || vThreshold <= 0f) return 0f

        return when (resolveDragIntent(dx, dy, hThreshold, vThreshold, isDownActive = isDownActive)) {
            SwipeIntent.LEFT -> (-dx / hThreshold).coerceIn(0f, 1f)
            SwipeIntent.UP -> (-dy / vThreshold).coerceIn(0f, 1f)
            SwipeIntent.DOWN -> downPull.coerceIn(0f, 1f)
            SwipeIntent.RIGHT, SwipeIntent.NONE -> 0f
        }
    }

    /**
     * 松手时的裁决函数
     *
     * 严格复用现有 CardStack 的优先级：右滑 -> 左滑 -> 上滑 -> 回弹
     */
    fun resolveReleaseAction(
        dx: Float,
        dy: Float,
        vx: Float,
        vy: Float,
        hThreshold: Float,
        vThreshold: Float,
        hasPreviousPhoto: Boolean,
        density: Float = REFERENCE_GESTURE_DENSITY
    ): ReleaseAction {
        val absDx = abs(dx)
        val absDy = abs(dy)
        val safeDensity = if (density.isFinite() && density > 0f) density else REFERENCE_GESTURE_DENSITY
        val minUpVelocityPx = FAST_SWIPE_MIN_VELOCITY_VERTICAL_DP * safeDensity
        val minUpDistancePx = FAST_SWIPE_MIN_DISTANCE_VERTICAL_DP * safeDensity

        val isFastUp = vy < minUpVelocityPx && dy < minUpDistancePx
        val isFastRight = vx > FAST_SWIPE_MIN_VELOCITY_HORIZONTAL && dx > FAST_SWIPE_MIN_DISTANCE_HORIZONTAL
        val isFastLeft = vx < -FAST_SWIPE_MIN_VELOCITY_HORIZONTAL && dx < -FAST_SWIPE_MIN_DISTANCE_HORIZONTAL

        val isRight = (dx > hThreshold || isFastRight) && absDx >= absDy * HORIZONTAL_DIRECTION_RATIO
        val isLeft = (dx < -hThreshold || isFastLeft) && absDx >= absDy * HORIZONTAL_DIRECTION_RATIO
        val isUp = (dy < -vThreshold || isFastUp) && absDy >= absDx * VERTICAL_UP_DIRECTION_RATIO

        return when {
            isRight -> if (hasPreviousPhoto) ReleaseAction.COMMIT_RIGHT else ReleaseAction.BOUNCE_RIGHT_FIRST
            isLeft -> ReleaseAction.COMMIT_LEFT
            isUp -> ReleaseAction.COMMIT_UP
            else -> ReleaseAction.BOUNCE
        }
    }

    /**
     * 连滑抢断时旧卡片左侧接力滑出的自适应退场时长：
     * 按剩余飞出距离占全程比例映射到 [50, 115]ms，避免临近离屏仍慢爬或刚起步瞬间瞬移。
     */
    fun computeInterruptedLeftExitDurationMs(
        fromOffsetX: Float,
        targetOffsetX: Float
    ): Int {
        val totalTravelPx = abs(targetOffsetX).coerceAtLeast(1f)
        val remainingPx = (fromOffsetX - targetOffsetX).coerceAtLeast(0f)
        val remainingFraction = (remainingPx / totalTravelPx).coerceIn(0f, 1f)
        return (50f + 65f * remainingFraction).roundToInt().coerceIn(50, 115)
    }

    /**
     * 第二层卡片景深插值：
     * p = 0: scale=0.95, offsetYDp=14, blurDp=12, scrimAlpha=0.18
     * p = 1: scale=1.00, offsetYDp=0,  blurDp=0,  scrimAlpha=0.00
     */
    fun interpolateSecondLayer(progress: Float): DeckDepthMetrics {
        val p = progress.coerceIn(0f, 1f)
        return DeckDepthMetrics(
            scale = 0.95f + 0.05f * p,
            offsetYDp = 14f * (1f - p),
            blurDp = 12f * (1f - p),
            scrimAlpha = 0.18f * (1f - p),
            softShadowLevel = SECOND_REST_SOFT_SHADOW_LEVEL + (FRONT_SOFT_SHADOW_LEVEL - SECOND_REST_SOFT_SHADOW_LEVEL) * p
        )
    }

    /**
     * 第三层卡片景深插值：
     * p = 0: scale=0.90, offsetYDp=28, blurDp=16, scrimAlpha=0.26
     * p = 1: scale=0.95, offsetYDp=14, blurDp=12, scrimAlpha=0.18
     */
    fun interpolateThirdLayer(progress: Float): DeckDepthMetrics {
        val p = progress.coerceIn(0f, 1f)
        return DeckDepthMetrics(
            scale = 0.90f + 0.05f * p,
            offsetYDp = 28f - 14f * p,
            blurDp = 16f - 4f * p,
            scrimAlpha = 0.26f - 0.08f * p,
            softShadowLevel = THIRD_REST_SOFT_SHADOW_LEVEL + (SECOND_REST_SOFT_SHADOW_LEVEL - THIRD_REST_SOFT_SHADOW_LEVEL) * p
        )
    }

    /**
     * 第四层地平线卡片插值（连续衔接第三层静息态，0 突变交接）：
     * - p = 0: scale=0.85, offsetYDp=42, blurDp=22, scrimAlpha=0.34, alpha=0.00（静息时完全隐形，不干扰三层视觉）
     * - p = 1: scale=0.90, offsetYDp=28, blurDp=16, scrimAlpha=0.26, alpha=1.00（与第三层 p=0 像素级 100% 严丝合缝）
     * - 透明度采用平滑 Hermite S 曲线（p <= 0.10 静默防微颤），来回拖拽不松手时可 1:1 丝滑显露与隐退。
     */
    fun interpolateFourthLayer(progress: Float): DeckFourthMetrics {
        val p = progress.coerceIn(0f, 1f)
        val alphaT = ((p - 0.10f) / 0.90f).coerceIn(0f, 1f)
        val smoothAlpha = alphaT * alphaT * (3f - 2f * alphaT)
        return DeckFourthMetrics(
            scale = 0.85f + 0.05f * p,
            offsetYDp = 42f - 14f * p,
            blurDp = 22f - 6f * p,
            scrimAlpha = 0.34f - 0.08f * p,
            alpha = smoothAlpha,
            softShadowLevel = FOURTH_REST_SOFT_SHADOW_LEVEL + (THIRD_REST_SOFT_SHADOW_LEVEL - FOURTH_REST_SOFT_SHADOW_LEVEL) * p
        )
    }

    /**
     * 最后一张照片底层结算卡的跟手显影插值：
     * - p <= 0.05f 保持完全静默防微颤；
     * - p ∈ [0.05f, 0.78f] 经 Hermite S 曲线平滑显影至 alpha = 1f；
     * - scale / offsetYDp / blurDp 随平滑曲线一路推进至 (1f, 0dp, 0dp)，与正式结算卡 1:1 原地接管。
     */
    fun interpolateCompletionLayer(progress: Float): DeckCompletionMetrics {
        val p = progress.coerceIn(0f, 1f)
        val eased = p * p * (3f - 2f * p)
        val alphaT = ((p - 0.05f) / 0.73f).coerceIn(0f, 1f)
        val smoothAlpha = alphaT * alphaT * (3f - 2f * alphaT)
        return DeckCompletionMetrics(
            scale = 0.93f + 0.07f * eased,
            offsetYDp = 16f * (1f - eased),
            blurDp = 8f * (1f - eased),
            alpha = smoothAlpha
        )
    }
}
