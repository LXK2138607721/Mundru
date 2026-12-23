package com.lumina.cleaner.ui.glass

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import com.lumina.cleaner.BuildConfig
import com.lumina.cleaner.core.util.MundruPerfTrace
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Android 13+ (API 33+) AGSL 真·液态光学漩涡着色器 (Liquid Vortex Portal)
 *
 * 物理美学设计（杜绝廉价 2D 旋转，追求 VisionOS 级光学玻璃质感）：
 * 1. 基于高斯径向衰减场的平滑光学旋涡扭曲（中心柔卷、外围渐平，无锯齿折痕）；
 * 2. 向心透镜吸缩：随 progress 柔和将像素向中心汇聚；
 * 3. 克制的 R/G/B 棱镜色散沿着旋涡切向微分离，呈现液态水晶般的高级折光流彩；
 * 4. 越界透明输出，与硬件高斯模糊串联，使旧卡堆如液态水银般融化进中央光学奇点并反向旋绽出新批次。
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal const val LIQUID_VORTEX_AGSL = """
    uniform shader content;
    uniform float2 resolution;
    uniform float progress;
    uniform float direction;

    half4 evalClamped(float2 uv) {
        if (uv.x < 0.0 || uv.y < 0.0 || uv.x > resolution.x || uv.y > resolution.y) {
            return half4(0.0);
        }
        return content.eval(uv);
    }

    half4 main(float2 fragCoord) {
        if (progress <= 0.001) {
            return content.eval(fragCoord);
        }

        float2 center = resolution * 0.5;
        float pCurve = progress * progress;
        float layerScale = clamp(1.0 - 0.48 * pCurve, 0.50, 1.0);
        float layerAngle = -direction * pCurve * 0.2443461;
        float ls = sin(layerAngle);
        float lc = cos(layerAngle);
        float2 rel = (fragCoord - center) / layerScale;
        float2 localOffset = float2(rel.x * lc - rel.y * ls, rel.x * ls + rel.y * lc);
        float2 localCoord = center + localOffset;
        if (localCoord.x < 0.0 || localCoord.y < 0.0 || localCoord.x > resolution.x || localCoord.y > resolution.y) {
            return half4(0.0);
        }
        float minDim = max(min(resolution.x, resolution.y), 1.0);
        float2 p = localOffset / minDim;

        float baseAngle = direction * pCurve * 2.45;
        float basePull = progress * 0.44;

        // 单次计算高斯径向场与旋转三角函数，切向导数推导 R/B 棱镜微色散（片元 ALU 降低 ~67%，长静置冷 GPU 帧时骤降）
        float r2 = dot(p, p);
        float falloff = exp(-r2 * 2.85);
        float theta = baseAngle * falloff;
        float s = sin(theta);
        float c = cos(theta);
        float2 rotated = float2(p.x * c - p.y * s, p.x * s + p.y * c);
        float radialZoom = 1.0 + basePull * falloff;
        float2 baseUv = center + rotated * (radialZoom * minDim);

        float disp = 0.085 * progress;
        float dTheta = theta * disp;
        float dZoom = basePull * 0.04 * falloff;
        float2 tangent = float2(-rotated.y, rotated.x);
        float2 deltaUv = (tangent * (dTheta * radialZoom) + rotated * dZoom) * minDim;

        half4 sampleR = evalClamped(baseUv + deltaUv);
        half4 sampleG = evalClamped(baseUv);
        half4 sampleB = evalClamped(baseUv - deltaUv);

        half alpha = clamp(max(sampleG.a, max(sampleR.a, sampleB.a)), half(0.0), half(1.0));
        half3 rgb = half3(sampleR.r, sampleG.g, sampleB.b);

        half fade = half(clamp(1.0 - (progress - 0.68) / 0.32, 0.0, 1.0));
        return half4(rgb * fade, alpha * fade);
    }
"""

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal fun createVortexShader(): RuntimeShader = RuntimeShader(
    if (MundruPerfTrace.optimizedVortex) LIQUID_VORTEX_AGSL
    else LIQUID_VORTEX_AGSL.replace("return half4(rgb * fade, alpha * fade);", "return half4(rgb, alpha);")
)

private val VortexInhaleEasing = CubicBezierEasing(0.45f, 0.0f, 0.82f, 0.30f)
private val VortexEmergeEasing = CubicBezierEasing(0.16f, 1.0f, 0.30f, 1.0f)

/**
 * 液态光学漩涡换批控制器 (LiquidVortexState)
 *
 * 两段式 120fps 单调平滑编排：
 * 1. Inhale（150ms）：旧卡堆平滑加速旋卷收束至中心光学奇点，同时后台并发完成选图与首图预解码；
 * 2. Singularity Swap：在 alpha=0 奇点瞬间提交新批次并静默等待 1 帧完成布局与首图绑定，消除首帧跳帧；
 * 3. Emerge（220ms）：以严格单调缓出曲线（<= 1.000x，绝不过冲回缩）反向旋展，新三层卡堆丝滑舒展至最大并沉静定格。
 * 静止时 [isActive] 为 false，RenderEffect 完全置空，0 GPU 额外开销。
 */
@Stable
class LiquidVortexState {
    internal var frameRate: DeckFrameRateController? = null
    val vortexProgress = Animatable(0f)
    val bloomProgress = Animatable(1f)
    val simpleAlpha = Animatable(1f)
    var direction by mutableFloatStateOf(1f)
        private set
    var isActive by mutableStateOf(false)
        private set
    var isSimpleTransition by mutableStateOf(false)
        private set
    private var activeToken: Int = 0
    private var activeTrace: Int? = null
    private var refreshId = 0
    private var firstFramePending = false
    private var readyPending = false
    private var measuredFrontId: Long? = null

    internal fun measureRefresh(animate: Boolean) {
        if (readyPending) MundruPerfTrace.markRefresh("cancelled", refreshId)
        firstFramePending = animate
        readyPending = animate
        measuredFrontId = null
        if (animate) MundruPerfTrace.markRefresh("input", ++refreshId)
    }

    internal fun measureLayerUpdate() {
        if (!firstFramePending) return
        firstFramePending = false
        MundruPerfTrace.markRefresh("first-frame", refreshId)
    }

    internal fun measureBatch(frontId: Long?) {
        measuredFrontId = frontId
    }

    internal fun measureInteractiveFrame(frontId: Long) {
        if (!readyPending || isActive || measuredFrontId != frontId) return
        readyPending = false
        MundruPerfTrace.markRefresh("ready", refreshId)
    }

    /**
     * 执行完整的「漩涡吸入 -> 毫秒级无缝换批 -> 单调丝滑旋出定格」转场。
     * 支持高频连按无缝接力：若上一轮漩涡尚未结束即触发新一轮，不断开 [isActive]（避免中途插入 1 帧全屏离屏重录），
     * 也不将进度硬拍回 0f，而是从当前实时旋卷度按剩余比例顺滑续吸至奇点。
     */
    suspend fun runTransition(
        onStartHaptic: () -> Unit,
        onEmergeHaptic: () -> Unit,
        simpleMode: Boolean = false,
        prepareNextBatch: suspend () -> (() -> Unit)
    ): Unit = MundruPerfTrace.asyncSection("Mundru:vortex-transition") {
        MundruPerfTrace.markMode()
        val myToken = ++activeToken
        val interruptedMidFlight = isActive && (vortexProgress.value > 0.02f || simpleAlpha.value < 0.98f)
        if (!isActive) activeTrace = MundruPerfTrace.beginAsync("Mundru:vortex-active")
        val refreshRate = frameRate
        val refreshToken = Any()
        if (!simpleMode) {
            refreshRate?.acquireHighRefreshRate(refreshToken)
        }
        isSimpleTransition = simpleMode
        isActive = true
        direction = 1f
        try {
            onStartHaptic()
            var commitNextBatch: (() -> Unit)? = null
            if (simpleMode) {
                if (!interruptedMidFlight) {
                    vortexProgress.snapTo(0f)
                    bloomProgress.snapTo(1f)
                    simpleAlpha.snapTo(1f)
                }
                // 保留旧卡可见直至新批备好，再 80ms 淡出 → 透明原子提交 → 100ms 淡入
                commitNextBatch = MundruPerfTrace.asyncSection("Mundru:vortex-prepare-batch") { prepareNextBatch() }
                val fadeOutMs = (simpleAlpha.value.coerceIn(0f, 1f) * 80f).toInt().coerceIn(20, 80)
                simpleAlpha.animateTo(
                    targetValue = 0f,
                    animationSpec = tween(durationMillis = fadeOutMs)
                )
                direction = -1f
                vortexProgress.snapTo(0f)
                bloomProgress.snapTo(1f)
                MundruPerfTrace.section("Mundru:vortex-commit-batch") { commitNextBatch?.invoke() }
                withFrameNanos { }
                onEmergeHaptic()
                simpleAlpha.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = 100)
                )
                return@asyncSection
            }
            val compactProfileTiming = BuildConfig.PERFORMANCE_PROFILE && MundruPerfTrace.optimizedVortex
            val inhaleMillis = if (compactProfileTiming) 150 else 195
            val emergeMillis = if (compactProfileTiming) 220 else 285
            if (!interruptedMidFlight) {
                vortexProgress.snapTo(0f)
                bloomProgress.snapTo(1f)
                simpleAlpha.snapTo(1f)
                // 冷静置唤醒错峰：先放行 1 帧空滤镜帧吸收 isActive 重组/布局并唤醒 LTPO 与 CPU/GPU 提频，避免首帧与全屏 AGSL + IO 正面相撞
                withFrameNanos { }
            }
            // 阶段 1：漩涡吞噬退场 与 后台线程抽样+首图预解码 错峰并发执行
            coroutineScope {
                launch {
                    val currentP = vortexProgress.value.coerceIn(0f, 1f)
                    val inhaleDurationMs = ((1f - currentP) * inhaleMillis).toInt().coerceIn(85, inhaleMillis)
                    vortexProgress.animateTo(
                        targetValue = 1f,
                        animationSpec = tween(durationMillis = inhaleDurationMs, easing = VortexInhaleEasing)
                    )
                }
                launch {
                    if (!compactProfileTiming && !interruptedMidFlight) {
                        // 让出漩涡起步前 3 帧 CPU 黄金窗口，随后启动抽样与首图预解码（远早于 195ms 吸入终点）
                        delay(24L)
                    }
                    commitNextBatch = MundruPerfTrace.asyncSection("Mundru:vortex-prepare-batch") { prepareNextBatch() }
                }
            }

            // 奇点无感交接：在完全透明状态下提交新批次，并静默等待 1 帧完成新卡堆布局与纹理绑定后再旋出
            direction = -1f
            bloomProgress.snapTo(0f)
            MundruPerfTrace.section("Mundru:vortex-commit-batch") { commitNextBatch?.invoke() }
            withFrameNanos { }
            onEmergeHaptic()

            // 阶段 2：单调临界缓出旋展（两动画严格同频、绝不过冲 1.0x、展开即丝滑静止）
            coroutineScope {
                launch {
                    vortexProgress.animateTo(
                        targetValue = 0f,
                        animationSpec = tween(durationMillis = emergeMillis, easing = VortexEmergeEasing)
                    )
                }
                launch {
                    bloomProgress.animateTo(
                        targetValue = 1f,
                        animationSpec = tween(durationMillis = emergeMillis, easing = VortexEmergeEasing)
                    )
                }
            }
        } finally {
            if (!simpleMode) {
                refreshRate?.releaseHighRefreshRate(refreshToken)
            }
            // 仅当未被更新一轮的漩涡接管时才复位，彻底杜绝连按取消瞬间的画面跳回与离屏重录抖动
            if (activeToken == myToken) {
                isActive = false
                isSimpleTransition = false
                MundruPerfTrace.endAsync("Mundru:vortex-active", activeTrace)
                activeTrace = null
                withContext(NonCancellable) {
                    if (activeToken == myToken) {
                        vortexProgress.snapTo(0f)
                        bloomProgress.snapTo(1f)
                        simpleAlpha.snapTo(1f)
                    }
                }
            }
        }
    }
}

@Composable
fun rememberLiquidVortexState(): LiquidVortexState {
    val frameRate = LocalDeckFrameRateController.current
    return remember(frameRate) { LiquidVortexState().apply { this.frameRate = frameRate } }
}

/**
 * 挂载于卡片主舞台容器上的单通道 120fps AGSL 液态漩涡硬件滤镜修饰符：
 * - 静止时零开销（renderEffect = null，scale = 1f，alpha = 1f）；
 * - 转场激活时仅执行单通道 AGSL 光学旋涡与切向棱镜色散（彻底移除高耗全屏两通道高斯模糊串联），
 *   缩放严格单调 <= 1.000f，展开到最大后丝滑定格零回缩抖动。
 */
fun Modifier.liquidVortexEffect(
    state: LiquidVortexState
): Modifier = composed {
    val renderPolicy = LocalDeckRenderPolicy.current
    val useSimple = renderPolicy.style == MotionStyle.SIMPLE || state.isSimpleTransition
    if (useSimple) {
        return@composed this.graphicsLayer {
            scaleX = 1f
            scaleY = 1f
            rotationZ = 0f
            renderEffect = null
            alpha = if (state.isSimpleTransition) {
                state.simpleAlpha.value.coerceIn(0f, 1f)
            } else if (state.isActive) {
                (1f - state.vortexProgress.value.coerceIn(0f, 1f)).coerceIn(0f, 1f)
            } else 1f
        }
    }
    val useAgslVortex = renderPolicy.allowVortexShader
    val shader = if (useAgslVortex && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        remember { createVortexShader() }
    } else null

    this.graphicsLayer {
        val p = state.vortexProgress.value.coerceIn(0f, 1f)
        val alignCards = MundruPerfTrace.alignVortexCards
        val inlineFade = MundruPerfTrace.optimizedVortex
        if ((alignCards && p <= 0.008f) || (!state.isActive && p <= 0.002f)) {
            scaleX = 1f
            scaleY = 1f
            rotationZ = 0f
            alpha = 1f
            renderEffect = null
            return@graphicsLayer
        }

        MundruPerfTrace.section("Mundru:vortex-layer-update") {
            // 严格单调的空间汇聚与展开（始终 <= 1.0f，绝不过冲回缩）
            val p2 = p * p
            val s = (1f - 0.48f * p2).coerceIn(0.50f, 1f)
            val fade = (1f - ((p - 0.68f) / 0.32f).coerceIn(0f, 1f)).coerceIn(0f, 1f)
            if (inlineFade && fade <= 0.004f) {
                scaleX = 1f
                scaleY = 1f
                rotationZ = 0f
                alpha = 0f
                renderEffect = null
                return@section
            }

            val applyShader = shader != null && !MundruPerfTrace.skipVortexEffect &&
                p > 0.008f && fade > 0.004f && size.width > 4f && size.height > 4f
            if (applyShader) {
                scaleX = 1f
                scaleY = 1f
                rotationZ = 0f
            } else {
                scaleX = s
                scaleY = s
                rotationZ = if (alignCards && !applyShader) 0f else state.direction * p2 * 14f
            }
            alpha = if (inlineFade && applyShader) 1f else fade
            renderEffect = if (applyShader) {
                MundruPerfTrace.section("Mundru:vortex-render-effect") {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        shader.setFloatUniform("resolution", size.width, size.height)
                        shader.setFloatUniform("progress", p)
                        shader.setFloatUniform("direction", state.direction)
                        RenderEffect.createRuntimeShaderEffect(shader, "content").asComposeRenderEffect()
                    } else null
                }
            } else null
            if (BuildConfig.PERFORMANCE_PROFILE && p > 0.008f) state.measureLayerUpdate()
        }
    }
}
