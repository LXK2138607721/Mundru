package com.lumina.cleaner.ui.deck

import androidx.compose.runtime.Immutable
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

enum class TrashLaunchMode {
    UP_FLICK,
    DOWN_SLINGSHOT
}

/**
 * 回收站胶囊内垃圾桶图标的静息槽位锚点。
 * 将胶囊中心与图标相对偏移分离，并在释放瞬间按拉力缩放/微移解析，
 * 避免落桶果冻抖动 (impactScaleX/Y) 反向污染飞行终点。
 */
@Immutable
data class TrashTargetAnchor(
    val pillCenterX: Float,
    val pillCenterY: Float,
    val iconOffsetX: Float = 0f,
    val iconOffsetY: Float = 0f
) {
    fun resolveAtPull(pull: Float, density: Float): Pair<Float, Float> {
        val p = if (pull.isFinite()) pull.coerceIn(0f, 1f) else 0f
        val safeD = if (density.isFinite() && density > 0f) density else 1f
        val pullScale = 1f + 0.14f * p
        val tx = -3f * safeD * p
        val ty = 2f * safeD * p
        return (pillCenterX + tx + iconOffsetX * pullScale) to (pillCenterY + ty + iconOffsetY * pullScale)
    }
}

@Immutable
data class DeckTrashArcStart(
    val startX: Float,
    val startY: Float,
    val targetX: Float,
    val targetY: Float,
    val vx: Float,
    val vy: Float,
    val startScale: Float,
    val startRotationZ: Float,
    val durationMillis: Int,
    val launchMode: TrashLaunchMode = TrashLaunchMode.UP_FLICK,
    val startRotationX: Float = 0f,
    val spinDegrees: Float = 0f,
    val rawDx: Float = startX,
    val bottomMarginPx: Float = 0f
)

@Immutable
data class DeckTrashArcFrame(
    val x: Float,
    val y: Float,
    val scaleX: Float,
    val scaleY: Float,
    val rotationZ: Float,
    val alpha: Float,
    val glowAlpha: Float,
    val rotationX: Float = 0f,
    val rotationY: Float = 0f
)

/**
 * 三段式回收飞牌物理动效模型 (DeckTrashArcModel)
 *
 * 1. 拉扯蓄力期 (Pull Tension)：
 *    卡片随上推柔和微缩、抬升边缘朱红微光；右上角液态玻璃回收站桶盖同步实时掀开 (0° -> 34°，过阈值弹至 44°)。
 * 2. 速度自适应飞旋吸入弧线 (Velocity-Adaptive Spinning Card Arc)：
 *    继承松手时的真实速度向量 (vx, vy)，沿二次贝塞尔轨迹精准飞向右上角回收站图标物理锚点，
 *    叠加 260°~400° 确定旋向自旋与受控 3D 俯仰/偏航，飞行时长随上滑快慢在 235ms ~ 295ms 间自适应缩放。
 * 3. 命中瞬间的视觉基准：
 *    progress = 1f 时恰好落入桶口中心且 alpha = 0f、rotationX/Y = 0f，同步触发重触感、桶盖过冲合拢与液态玻璃果冻压扁回弹。
 */
object DeckTrashArcModel {

    const val MIN_DURATION_MS = 235
    const val MAX_DURATION_MS = 295
    const val SLING_MIN_DURATION_MS = 260
    const val SLING_MAX_DURATION_MS = 310
    const val SLING_DIP_DURATION_MS = 28f
    const val SLING_DIP_MAX_DP = 4f
    const val SPIN_VELOCITY_THRESHOLD_DP_PER_SEC = 180f
    const val SPIN_DISPLACEMENT_THRESHOLD_DP = 12f
    const val SPIN_BASE_DEGREES = 260f
    const val SPIN_SPEED_BONUS_DEGREES = 140f
    const val SLING_SPIN_BASE_DEGREES = 200f
    const val SLING_SPIN_SPEED_BONUS_DEGREES = 100f

    internal fun smooth(t: Float): Float {
        val c = if (t.isFinite()) t.coerceIn(0f, 1f) else 0f
        return c * c * (3f - 2f * c)
    }

    internal fun smoothRange(edge0: Float, edge1: Float, x: Float): Float {
        val span = edge1 - edge0
        if (!span.isFinite() || span <= 0f) return if (x >= edge1) 1f else 0f
        return smooth((x - edge0) / span)
    }

    private fun safeFinite(v: Float, fallback: Float = 0f): Float =
        if (v.isFinite()) v else fallback

    private fun safeDensity(density: Float): Float =
        if (density.isFinite() && density > 0f) density else 1f

    /**
     * 决定飞旋方向（Compose rotationZ 正角为顺时针）：
     * |vxD| >= 180dp/s 取水平速度符号；否则若 |rawDxD| >= 12dp 取位移符号；否则默认顺时针 (+1f)。
     */
    fun resolveSpinSign(vx: Float, rawDx: Float, density: Float): Float {
        val d = safeDensity(density)
        val vxD = safeFinite(vx) / d
        if (abs(vxD) >= SPIN_VELOCITY_THRESHOLD_DP_PER_SEC) {
            return if (vxD > 0f) 1f else -1f
        }
        val dxD = safeFinite(rawDx) / d
        if (abs(dxD) >= SPIN_DISPLACEMENT_THRESHOLD_DP) {
            return if (dxD > 0f) 1f else -1f
        }
        return 1f
    }

    /**
     * 计算当前拖拽处于「上滑回收蓄力」的归一化进度 [0f, 1f]。
     * 仅当向上位移明显占优时递增，绝不干扰左滑保留与右滑回看。
     */
    fun dragTrashPull(
        dx: Float,
        dy: Float,
        vThreshold: Float
    ): Float {
        if (dy >= 0f || vThreshold <= 0f) return 0f
        val up = -dy
        val absX = abs(dx)
        // 与 DeckDepthModel 上滑裁决方向角保持一致，带平滑方向权重避免斜滑突跳
        val directionRatio = up / (up + absX * 0.85f + 1f)
        val directionWeight = ((directionRatio - 0.35f) / 0.30f).coerceIn(0f, 1f)
        val distProgress = (up / (vThreshold * 1.35f)).coerceIn(0f, 1f)
        return (distProgress * directionWeight).coerceIn(0f, 1f)
    }

    /** 上推拖拽时的卡片自然蓄力微缩 (1.0f -> 0.86f) */
    fun dragScale(pull: Float): Float {
        val p = pull.coerceIn(0f, 1f)
        val eased = p * (2f - p)
        return 1f - 0.14f * eased
    }

    /** 上推拖拽时的轻微 3D 向后仰角 (0° -> 9.5°)，增强"向上抛入"的空间立体感 */
    fun dragTiltXDegrees(pull: Float): Float {
        val p = pull.coerceIn(0f, 1f)
        return 9.5f * p * (2f - p)
    }

    /** 上推拖拽时朱红微光边框透明度 (0f -> 0.85f) */
    fun dragGlowAlpha(pull: Float, thresholdReached: Boolean): Float {
        val p = pull.coerceIn(0f, 1f)
        val base = (p * 0.72f).coerceIn(0f, 0.72f)
        return if (thresholdReached) (base + 0.18f).coerceAtMost(0.92f) else base
    }

    /** 拖拽阶段回收站桶盖掀开角度：平滑掀开 0° -> 34°，过阈值立刻弹至 44° */
    fun lidOpenDegrees(pull: Float, thresholdReached: Boolean): Float {
        val p = pull.coerceIn(0f, 1f)
        return if (thresholdReached) 44f else 34f * (p * (2f - p))
    }

    /** 根据松手瞬间向上速度自适应计算飞行耗时 (235ms ~ 295ms) */
    fun durationForVelocity(vy: Float, density: Float): Int {
        val d = safeDensity(density)
        val upSpeedDpPerSec = (-safeFinite(vy)).coerceAtLeast(0f) / d
        // s = sat(-vyD / 1500); duration = round(295 - 60 * s)
        val fastFactor = (upSpeedDpPerSec / 1500f).coerceIn(0f, 1f)
        return (MAX_DURATION_MS - (MAX_DURATION_MS - MIN_DURATION_MS) * fastFactor).roundToInt()
            .coerceIn(MIN_DURATION_MS, MAX_DURATION_MS)
    }

    /** 根据松手瞬间向下速度自适应计算无形弹弓反弹耗时 (260ms ~ 310ms) */
    fun slingshotDurationForVelocity(vy: Float, density: Float): Int {
        val d = safeDensity(density)
        val downSpeedDpPerSec = safeFinite(vy).coerceAtLeast(0f) / d
        val fastFactor = (downSpeedDpPerSec / 1600f).coerceIn(0f, 1f)
        return (SLING_MAX_DURATION_MS - (SLING_MAX_DURATION_MS - SLING_MIN_DURATION_MS) * fastFactor).roundToInt()
            .coerceIn(SLING_MIN_DURATION_MS, SLING_MAX_DURATION_MS)
    }

    /** 捕获上滑飞牌或下拉弹弓反弹起飞瞬间的全部物理初值 */
    fun captureTrashFlight(
        pose: ReleasePose,
        targetX: Float,
        targetY: Float,
        vx: Float,
        vy: Float,
        mode: TrashLaunchMode,
        density: Float,
        bottomMarginPx: Float = 0f
    ): DeckTrashArcStart {
        if (mode == TrashLaunchMode.UP_FLICK) {
            return capture(
                startX = pose.translationX,
                startY = pose.translationY,
                targetX = targetX,
                targetY = targetY,
                vx = vx,
                vy = vy,
                startScale = pose.scaleX,
                startRotationZ = pose.rotationZ,
                density = density,
                rawDx = pose.rawDx,
                startRotationX = pose.rotationX,
                launchMode = TrashLaunchMode.UP_FLICK,
                bottomMarginPx = bottomMarginPx
            )
        }
        val d = safeDensity(density)
        val safeVx = safeFinite(vx)
        val safeVy = safeFinite(vy)
        val safeRawDx = safeFinite(pose.rawDx)
        val s = (safeVy.coerceAtLeast(0f) / d / 1600f).coerceIn(0f, 1f)
        val spinSign = resolveSpinSign(safeVx, safeRawDx, d)
        val spinDeg = spinSign * (SLING_SPIN_BASE_DEGREES + SLING_SPIN_SPEED_BONUS_DEGREES * s)
        return DeckTrashArcStart(
            startX = safeFinite(pose.translationX),
            startY = safeFinite(pose.translationY),
            targetX = safeFinite(targetX),
            targetY = safeFinite(targetY),
            vx = safeVx,
            vy = safeVy,
            startScale = safeFinite(pose.scaleX, 1f).coerceIn(0.6f, 1f),
            startRotationZ = safeFinite(pose.rotationZ),
            durationMillis = slingshotDurationForVelocity(safeVy, d),
            launchMode = TrashLaunchMode.DOWN_SLINGSHOT,
            startRotationX = safeFinite(pose.rotationX).coerceIn(-10f, 10f),
            spinDegrees = spinDeg,
            rawDx = safeRawDx,
            bottomMarginPx = safeFinite(bottomMarginPx).coerceAtLeast(0f)
        )
    }

    /** 捕获上滑起飞瞬间的全部物理初值 */
    fun capture(
        startX: Float,
        startY: Float,
        targetX: Float,
        targetY: Float,
        vx: Float,
        vy: Float,
        startScale: Float,
        startRotationZ: Float,
        density: Float,
        rawDx: Float = startX,
        startRotationX: Float = 0f,
        launchMode: TrashLaunchMode = TrashLaunchMode.UP_FLICK,
        bottomMarginPx: Float = 0f
    ): DeckTrashArcStart {
        val d = safeDensity(density)
        val safeVx = safeFinite(vx)
        val safeVy = safeFinite(vy)
        val safeRawDx = safeFinite(rawDx)
        val speedFactor = ((-safeVy).coerceAtLeast(0f) / d / 1500f).coerceIn(0f, 1f)
        val spinSign = resolveSpinSign(safeVx, safeRawDx, d)
        val spinDeg = spinSign * (SPIN_BASE_DEGREES + SPIN_SPEED_BONUS_DEGREES * speedFactor)
        return DeckTrashArcStart(
            startX = safeFinite(startX),
            startY = safeFinite(startY),
            targetX = safeFinite(targetX),
            targetY = safeFinite(targetY),
            vx = safeVx,
            vy = safeVy,
            startScale = safeFinite(startScale, 1f).coerceIn(0.6f, 1f),
            startRotationZ = safeFinite(startRotationZ),
            durationMillis = durationForVelocity(safeVy, d),
            launchMode = launchMode,
            startRotationX = safeFinite(startRotationX).coerceIn(-12f, 12f),
            spinDegrees = spinDeg,
            rawDx = safeRawDx,
            bottomMarginPx = safeFinite(bottomMarginPx).coerceAtLeast(0f)
        )
    }

    /**
     * 采样飞旋吸入弧线的第 [progress] 帧 ([0f, 1f])。
     * - 轨迹：继承初速度的二次贝塞尔曲线，丝滑兜弧冲向右上角回收站图标中心；
     * - 旋转：沿释放瞬间锁定旋向完成 260°~400° smooth(rawT) 自旋，中段叠加受控 3D 弧峰 (rotX<=12°, rotY<=6°)；
     * - 缩放：前段自然缩小，中尾段叠加方向性微挤压拉伸（Genie 吸入张力）；
     * - 透明：前 76% 保持晶莹清晰，末段 24% 优雅沉入桶口。
     */
    fun frameAt(
        progress: Float,
        start: DeckTrashArcStart,
        density: Float
    ): DeckTrashArcFrame {
        val d = safeDensity(density)
        val rawT = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
        if (start.launchMode == TrashLaunchMode.DOWN_SLINGSHOT) {
            return slingshotFrameAt(rawT, start, d)
        }
        // 先快后收紧的吸入缓动：起飞继承手指速度、尾段高速吸进桶口
        val t = easeInOutBackless(rawT)
        val invT = 1f - t

        // 根据松手速度计算控制点偏移（带安全限幅，防止甩飞出屏过远）
        val maxBoostX = 110f * d
        val maxBoostY = 140f * d
        val velBoostX = (start.vx * 0.085f).coerceIn(-maxBoostX, maxBoostX)
        val velBoostY = (start.vy * 0.095f).coerceIn(-maxBoostY, 0f)

        val controlX = start.startX + (start.targetX - start.startX) * 0.32f + velBoostX
        val controlY = minOf(start.startY, start.targetY) - 48f * d + velBoostY * 0.55f

        val x = invT * invT * start.startX + 2f * invT * t * controlX + t * t * start.targetX
        val y = invT * invT * start.startY + 2f * invT * t * controlY + t * t * start.targetY

        // 基础缩放：从 startScale 指数收敛至 0.13f（恰好缩进垃圾桶口）
        val endScale = 0.13f
        val shrinkCurve = t.pow(1.18f)
        val baseScale = start.startScale + (endScale - start.startScale) * shrinkCurve

        // Genie 尾段挤压拉伸：在 rawT = 0.25..0.98 之间呈现轻微瘦长吸入感
        val geniePulse = if (rawT in 0.25f..0.98f) {
            val u = ((rawT - 0.25f) / 0.73f).coerceIn(0f, 1f)
            4f * u * (1f - u) // 钟形脉冲 [0..1..0]
        } else 0f
        val scaleX = (baseScale * (1f - 0.24f * geniePulse)).coerceAtLeast(0.08f)
        val scaleY = (baseScale * (1f + 0.18f * geniePulse)).coerceAtLeast(0.10f)

        // 自旋：锁定旋向后按线性时间 smooth(rawT) 单调转满 spinDegrees，两端导数为 0
        val spinProgress = smooth(rawT)
        val rotationZ = start.startRotationZ + start.spinDegrees * spinProgress
        val arcBell = 4f * rawT * (1f - rawT)
        val spinSign = if (start.spinDegrees < 0f) -1f else 1f
        val rotationX = (start.startRotationX * (1f - spinProgress) + 8f * arcBell).coerceIn(-12f, 12f)
        val rotationY = (spinSign * 6f * arcBell).coerceIn(-6f, 6f)

        val alpha = if (rawT <= 0.76f) {
            1f
        } else {
            (1f - (rawT - 0.76f) / 0.24f).coerceIn(0f, 1f)
        }

        val glowAlpha = (0.90f * (1f - rawT * 0.55f)).coerceIn(0f, 0.90f)

        return DeckTrashArcFrame(
            x = x,
            y = y,
            scaleX = scaleX,
            scaleY = scaleY,
            rotationZ = rotationZ,
            alpha = alpha,
            glowAlpha = glowAlpha,
            rotationX = rotationX,
            rotationY = rotationY
        )
    }

    /**
     * 下拉无形弹弓反弹帧采样：
     * - 前 28ms 向下微沉 <=4dp，纵向压缩 3%、横向展宽 1.5%，速度平滑归零至最低点 B；
     * - 余下时间沿三次贝塞尔 (P0=B, P1 向上弹出, P2 朝桶口收口, P3=T) 飞入回收站（目标在左时水平项自动镜像），
     *   前 10% 使用 C1 连续短缓入衔接静止最低点，自旋 200°~300°，rotX<=10° / rotY<=5°。
     */
    private fun slingshotFrameAt(
        rawT: Float,
        start: DeckTrashArcStart,
        d: Float
    ): DeckTrashArcFrame {
        val totalMs = start.durationMillis.coerceAtLeast(SLING_MIN_DURATION_MS).toFloat()
        val elapsedMs = rawT * totalMs
        val maxDipPx = SLING_DIP_MAX_DP * d
        val dipPx = if (start.bottomMarginPx > 0f) minOf(maxDipPx, start.bottomMarginPx * 0.35f) else maxDipPx
        val dipEndY = start.startY + dipPx
        val clampedStartRotX = start.startRotationX.coerceIn(-10f, 10f)

        if (elapsedMs <= SLING_DIP_DURATION_MS) {
            val p = (elapsedMs / SLING_DIP_DURATION_MS).coerceIn(0f, 1f)
            val dipEase = sin(p * PI * 0.5).toFloat()
            return DeckTrashArcFrame(
                x = start.startX,
                y = start.startY + dipPx * dipEase,
                scaleX = (start.startScale * (1f + 0.015f * dipEase)).coerceAtLeast(0.08f),
                scaleY = (start.startScale * (1f - 0.030f * dipEase)).coerceAtLeast(0.08f),
                rotationZ = start.startRotationZ,
                alpha = 1f,
                glowAlpha = 0.90f,
                rotationX = clampedStartRotX,
                rotationY = 0f
            )
        }

        val flightSpanMs = (totalMs - SLING_DIP_DURATION_MS).coerceAtLeast(1f)
        val u = ((elapsedMs - SLING_DIP_DURATION_MS) / flightSpanMs).coerceIn(0f, 1f)
        val bT = if (u < 0.1f) {
            val z = u / 0.1f
            0.1f * (2f * z * z - z * z * z)
        } else {
            u
        }
        val inv = 1f - bT
        val bx = start.startX
        val by = dipEndY
        val tx = start.targetX
        val ty = start.targetY
        val sideSign = if (tx >= bx) 1f else -1f
        val absDx = abs(tx - bx)
        val absDy = abs(ty - by)

        val p1x = bx + (start.vx * 0.035f).coerceIn(-24f * d, 24f * d)
        val p1y = by - minOf(0.52f * absDy, 260f * d)
        val p2x = tx - sideSign * minOf(0.32f * absDx, 112f * d)
        val p2y = ty + minOf(0.12f * absDy, 70f * d)

        val x = inv * inv * inv * bx + 3f * inv * inv * bT * p1x + 3f * inv * bT * bT * p2x + bT * bT * bT * tx
        val y = inv * inv * inv * by + 3f * inv * inv * bT * p1y + 3f * inv * bT * bT * p2y + bT * bT * bT * ty

        val dipScaleX = start.startScale * 1.015f
        val dipScaleY = start.startScale * 0.970f
        val endScale = 0.13f
        val shrink = bT.pow(1.18f)
        val baseScaleX = dipScaleX + (endScale - dipScaleX) * shrink
        val baseScaleY = dipScaleY + (endScale - dipScaleY) * shrink
        val geniePulse = if (u in 0.25f..0.98f) {
            val g = ((u - 0.25f) / 0.73f).coerceIn(0f, 1f)
            4f * g * (1f - g)
        } else 0f
        val scaleX = (baseScaleX * (1f - 0.18f * geniePulse)).coerceAtLeast(0.08f)
        val scaleY = (baseScaleY * (1f + 0.14f * geniePulse)).coerceAtLeast(0.08f)

        val spinProgress = smooth(u)
        val rotationZ = start.startRotationZ + start.spinDegrees * spinProgress
        val arcBell = 4f * u * (1f - u)
        val spinSign = if (start.spinDegrees < 0f) -1f else 1f
        val rotationX = (clampedStartRotX * (1f - spinProgress) + 6f * arcBell).coerceIn(-10f, 10f)
        val rotationY = (spinSign * 5f * arcBell).coerceIn(-5f, 5f)
        val alpha = if (u <= 0.76f) 1f else (1f - (u - 0.76f) / 0.24f).coerceIn(0f, 1f)
        val glowAlpha = (0.90f * (1f - u * 0.55f)).coerceIn(0f, 0.90f)

        return DeckTrashArcFrame(
            x = x,
            y = y,
            scaleX = scaleX,
            scaleY = scaleY,
            rotationZ = rotationZ,
            alpha = alpha,
            glowAlpha = glowAlpha,
            rotationX = rotationX,
            rotationY = rotationY
        )
    }

    /** 兼顾跟手初速与末段吸入加速的三次混合曲线 */
    private fun easeInOutBackless(t: Float): Float {
        val clamped = t.coerceIn(0f, 1f)
        // Cubic Bezier近似 (0.28, 0.05, 0.72, 1.0) -> 起步顺滑承接手指速度，尾段强劲吸入
        val p1 = 0.15f
        val p2 = 0.92f
        val u = 1f - clamped
        return 3f * u * u * clamped * p1 + 3f * u * clamped * clamped * p2 + clamped * clamped * clamped
    }
}
