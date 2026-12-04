package com.lumina.cleaner.ui.deck

import android.net.Uri
import com.lumina.cleaner.core.model.PhotoItem
import com.lumina.cleaner.ui.deck.ColdStartLoadPolicy.DecodeState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock

class ColdStartLoadPolicyTest {

    private val uri = mock(Uri::class.java)

    private fun photo(id: Long) = PhotoItem(
        id = id,
        uri = uri,
        displayName = "IMG_$id.jpg",
        dateModified = id * 1000L,
        dateTaken = id * 1000L,
        size = 2048L * id,
        width = 1200,
        height = 1600,
        bucketName = "Camera"
    )

    @Test
    fun `cold start uses Room fast path only when allowed, no memory snapshot, and cache non-empty`() {
        assertTrue(
            ColdStartLoadPolicy.canUseCachedFastStart(
                allowCachedFastStart = true,
                hasMemorySnapshot = false,
                cachedActivePhotoCount = 42
            )
        )
        assertFalse(
            ColdStartLoadPolicy.canUseCachedFastStart(
                allowCachedFastStart = false,
                hasMemorySnapshot = false,
                cachedActivePhotoCount = 42
            )
        )
        assertFalse(
            ColdStartLoadPolicy.canUseCachedFastStart(
                allowCachedFastStart = true,
                hasMemorySnapshot = true,
                cachedActivePhotoCount = 42
            )
        )
        assertFalse(
            ColdStartLoadPolicy.canUseCachedFastStart(
                allowCachedFastStart = true,
                hasMemorySnapshot = false,
                cachedActivePhotoCount = 0
            )
        )
    }

    @Test
    fun `falls back for empty cache or a confirmed failure and keeps pending photos`() {
        assertTrue(ColdStartLoadPolicy.shouldFallbackToFullScan(batchSize = 0, frontState = DecodeState.PENDING))
        assertTrue(ColdStartLoadPolicy.shouldFallbackToFullScan(batchSize = 15, frontState = DecodeState.FAILED))
        assertFalse(ColdStartLoadPolicy.shouldFallbackToFullScan(batchSize = 15, frontState = DecodeState.PENDING))
        assertFalse(ColdStartLoadPolicy.shouldFallbackToFullScan(batchSize = 15, frontState = DecodeState.READY))
    }

    @Test
    fun `front decode is observed independently of the rest of the deck`() = runBlocking {
        val front = MutableStateFlow(DecodeState.READY)
        assertEquals(DecodeState.READY, ColdStartLoadPolicy.awaitFrontDecode(front))
    }

    @Test
    fun `a timed out front can still report a later confirmed failure`() = runBlocking {
        val front = MutableStateFlow(DecodeState.PENDING)
        val deadline = ColdStartLoadPolicy.awaitFrontDecode(front, timeoutMs = 1L)
        assertEquals(DecodeState.PENDING, deadline)
        assertFalse(ColdStartLoadPolicy.shouldFallbackToFullScan(batchSize = 15, frontState = deadline))

        front.value = DecodeState.FAILED
        val resolved = ColdStartLoadPolicy.awaitFrontDecode(front)
        assertTrue(ColdStartLoadPolicy.shouldFallbackToFullScan(batchSize = 15, frontState = resolved))
    }

    @Test
    fun `skeleton reveal respects 140ms invisible grace window`() {
        assertFalse(ColdStartLoadPolicy.shouldRevealSkeleton(isLoading = true, elapsedLoadingMs = 0L))
        assertFalse(
            ColdStartLoadPolicy.shouldRevealSkeleton(
                isLoading = true,
                elapsedLoadingMs = ColdStartLoadPolicy.SKELETON_REVEAL_DELAY_MS - 1L
            )
        )
        assertTrue(
            ColdStartLoadPolicy.shouldRevealSkeleton(
                isLoading = true,
                elapsedLoadingMs = ColdStartLoadPolicy.SKELETON_REVEAL_DELAY_MS
            )
        )
        assertFalse(
            ColdStartLoadPolicy.shouldRevealSkeleton(
                isLoading = false,
                elapsedLoadingMs = 500L
            )
        )
    }

    @Test
    fun `pruneMissingUpcoming removes only deleted future cards and never disturbs current or previous`() {
        val p1 = photo(1)
        val p2 = photo(2)
        val p3 = photo(3)
        val p4 = photo(4)
        val p5 = photo(5)

        // 当前停留在 p2（p1 已保留，p3、p4、p5 为未浏览后续卡）
        val state = DeckSessionState.startBatch(listOf(p1, p2, p3, p4, p5)).keepCurrent()

        // 假设系统相册外删掉了 p1、p2、p3、p5，仅剩 p4：
        // 后台静默裁剪只能移除未浏览的 p3、p5，绝不动正在看的 p2 与历史 p1
        val pruned = state.pruneMissingUpcoming(validIds = setOf(4L))

        assertEquals(listOf(p1, p2, p4), pruned.visibleDeck)
        assertEquals(1, pruned.currentIndex)
        assertEquals(p2, pruned.currentPhoto)
        assertEquals(p1, pruned.previousPhoto)
        assertEquals(3, pruned.initialBatchCount)
    }

    @Test
    fun `pruneMissingUpcoming returns identical state when all upcoming cards remain valid`() {
        val state = DeckSessionState.startBatch(listOf(photo(1), photo(2), photo(3)))
        val pruned = state.pruneMissingUpcoming(validIds = setOf(1L, 2L, 3L, 99L))
        assertEquals(state, pruned)
    }

    @Test
    fun `fast start treats partial batch shrunk by missing ghosts as stunted until refilled to requested size`() {
        // 请求 15 张，超采样 30 张后若因幽灵过多只剩 12 张，必须判定为不足并回退全库扫出满 15 张
        assertTrue(ColdStartLoadPolicy.isFastBatchStunted(verifiedCount = 12, requestedBatchSize = 15, sampledCount = 30))
        // 超采样过滤后恰好凑满 15 张则可直接秒起盘
        assertFalse(ColdStartLoadPolicy.isFastBatchStunted(verifiedCount = 15, requestedBatchSize = 15, sampledCount = 30))
        // 图库总计仅 8 张时，8 张即完整批次，不误判为缩水
        assertFalse(ColdStartLoadPolicy.isFastBatchStunted(verifiedCount = 8, requestedBatchSize = 15, sampledCount = 8))
    }
}
