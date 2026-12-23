package com.lumina.cleaner.ui.glass

import androidx.compose.runtime.MonotonicFrameClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class LiquidVortexStateTest {

    private class TestFrameClock : MonotonicFrameClock {
        private var nanos = 1_000_000L
        override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R {
            nanos += 8_333_333L
            yield()
            return onFrame(nanos)
        }
    }

    /** 与 LIQUID_VORTEX_AGSL 折叠逆刚体变换严格同构的纯数学镜像 */
    private fun applyInverseFoldedTransform(
        fragX: Double,
        fragY: Double,
        width: Double,
        height: Double,
        progress: Double,
        direction: Double
    ): Pair<Double, Double> {
        val cx = width * 0.5
        val cy = height * 0.5
        val pCurve = progress * progress
        val layerScale = (1.0 - 0.48 * pCurve).coerceIn(0.50, 1.0)
        val layerAngle = -direction * pCurve * 0.2443461
        val ls = sin(layerAngle)
        val lc = cos(layerAngle)
        val relX = (fragX - cx) / layerScale
        val relY = (fragY - cy) / layerScale
        val localX = cx + (relX * lc - relY * ls)
        val localY = cy + (relX * ls + relY * lc)
        return localX to localY
    }

    /** 与原 GraphicsLayer 前向 scale + rotationZ 严格同构的正变换 */
    private fun applyForwardLayerTransform(
        localX: Double,
        localY: Double,
        width: Double,
        height: Double,
        progress: Double,
        direction: Double
    ): Pair<Double, Double> {
        val cx = width * 0.5
        val cy = height * 0.5
        val pCurve = progress * progress
        val layerScale = (1.0 - 0.48 * pCurve).coerceIn(0.50, 1.0)
        val angleRad = Math.toRadians(direction * pCurve * 14.0)
        val dx = localX - cx
        val dy = localY - cy
        val rotX = dx * cos(angleRad) - dy * sin(angleRad)
        val rotY = dx * sin(angleRad) + dy * cos(angleRad)
        return (cx + rotX * layerScale) to (cy + rotY * layerScale)
    }

    @Test
    fun `AGSL shader source contains folded inverse transform and boundary fade`() {
        assertTrue(LIQUID_VORTEX_AGSL.contains("float layerScale = clamp(1.0 - 0.48 * pCurve, 0.50, 1.0);"))
        assertTrue(LIQUID_VORTEX_AGSL.contains("float layerAngle = -direction * pCurve * 0.2443461;"))
        assertTrue(LIQUID_VORTEX_AGSL.contains("localCoord.x < 0.0 || localCoord.y < 0.0 || localCoord.x > resolution.x || localCoord.y > resolution.y"))
        assertTrue(LIQUID_VORTEX_AGSL.contains("half fade = half(clamp(1.0 - (progress - 0.68) / 0.32, 0.0, 1.0));"))
    }

    @Test
    fun `folded inverse transform matches forward scale and rotationZ across key boundaries`() {
        val w = 1224.0
        val h = 2223.0
        val samples = listOf(0.0, 0.008, 0.45, 0.68, 0.99)
        val points = listOf(0.0 to 0.0, 612.0 to 1111.5, 310.0 to 480.0, 980.0 to 1760.0)
        for (dir in listOf(1.0, -1.0)) {
            for (p in samples) {
                for ((lx, ly) in points) {
                    val (fx, fy) = applyForwardLayerTransform(lx, ly, w, h, p, dir)
                    val (ix, iy) = applyInverseFoldedTransform(fx, fy, w, h, p, dir)
                    assertTrue("dir=$dir p=$p x mismatch: $lx vs $ix", abs(lx - ix) < 1e-3)
                    assertTrue("dir=$dir p=$p y mismatch: $ly vs $iy", abs(ly - iy) < 1e-3)
                }
            }
        }
    }

    @Test
    fun `cancelling runTransition releases high refresh token and resets active and progress`() = runBlocking(TestFrameClock()) {
        val changes = mutableListOf<Boolean>()
        val controller = DeckFrameRateController(this) { changes.add(it) }
        val state = LiquidVortexState().apply { frameRate = controller }
        var committed = false

        val job = launch {
            state.runTransition(
                onStartHaptic = {},
                onEmergeHaptic = {},
                prepareNextBatch = { { committed = true } }
            )
        }
        yield()
        yield()
        job.cancel(CancellationException("user cancelled"))
        job.join()

        assertFalse(state.isActive)
        assertFalse(committed)
        assertEquals(0f, state.vortexProgress.value, 0.0001f)
        assertEquals(1f, state.bloomProgress.value, 0.0001f)
        assertTrue(changes.firstOrNull() == true)
        controller.close()
        assertFalse(changes.last())
    }

    @Test
    fun `preempting runTransition keeps newer round active and completes cleanly`() = runBlocking(TestFrameClock()) {
        val changes = mutableListOf<Boolean>()
        val controller = DeckFrameRateController(this) { changes.add(it) }
        val state = LiquidVortexState().apply { frameRate = controller }
        var firstCommitted = false
        var secondCommitted = false

        val firstJob = launch {
            state.runTransition(
                onStartHaptic = {},
                onEmergeHaptic = {},
                prepareNextBatch = { { firstCommitted = true } }
            )
        }
        // 让第一轮进入吸入动画后被第二轮无缝接力抢占
        repeat(4) { yield() }
        val secondJob = launch {
            state.runTransition(
                onStartHaptic = {},
                onEmergeHaptic = {},
                prepareNextBatch = { { secondCommitted = true } }
            )
        }
        firstJob.cancel()
        firstJob.join()
        // 旧轮退出时新轮仍应保持活跃
        assertTrue(state.isActive)

        secondJob.join()
        assertFalse(firstCommitted)
        assertTrue(secondCommitted)
        assertFalse(state.isActive)
        assertEquals(0f, state.vortexProgress.value, 0.0001f)
        assertEquals(1f, state.bloomProgress.value, 0.0001f)
        controller.close()
    }

    @Test
    fun `simpleMode skips high refresh voting commits once and resets cleanly`() = runBlocking(TestFrameClock()) {
        val changes = mutableListOf<Boolean>()
        val controller = DeckFrameRateController(this) { changes.add(it) }
        val state = LiquidVortexState().apply { frameRate = controller }
        var commitCount = 0
        var emergeHapticCount = 0

        state.runTransition(
            onStartHaptic = {},
            onEmergeHaptic = { emergeHapticCount++ },
            simpleMode = true,
            prepareNextBatch = { { commitCount++ } }
        )

        assertTrue(changes.isEmpty())
        assertEquals(1, commitCount)
        assertEquals(1, emergeHapticCount)
        assertFalse(state.isActive)
        assertFalse(state.isSimpleTransition)
        assertEquals(1f, state.simpleAlpha.value, 0.0001f)
        assertEquals(0f, state.vortexProgress.value, 0.0001f)
        assertEquals(1f, state.bloomProgress.value, 0.0001f)
        controller.close()
    }

    @Test
    fun `simpleMode preemption discards stale commit and finishes only newest`() = runBlocking(TestFrameClock()) {
        val state = LiquidVortexState()
        var firstCommitted = false
        var secondCommitted = false

        val firstJob = launch {
            state.runTransition(
                onStartHaptic = {},
                onEmergeHaptic = {},
                simpleMode = true,
                prepareNextBatch = { { firstCommitted = true } }
            )
        }
        repeat(3) { yield() }
        val secondJob = launch {
            state.runTransition(
                onStartHaptic = {},
                onEmergeHaptic = {},
                simpleMode = true,
                prepareNextBatch = { { secondCommitted = true } }
            )
        }
        firstJob.cancel()
        firstJob.join()
        secondJob.join()

        assertFalse(firstCommitted)
        assertTrue(secondCommitted)
        assertFalse(state.isActive)
        assertFalse(state.isSimpleTransition)
        assertEquals(1f, state.simpleAlpha.value, 0.0001f)
    }
}
