package com.lumina.cleaner.ui.deck

import android.net.Uri
import com.lumina.cleaner.core.model.PhotoItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock

class DeckSessionStateTest {

    private val uri = mock(Uri::class.java)

    private fun photo(id: Long, size: Long = 1024L * id) = PhotoItem(
        id = id,
        uri = uri,
        displayName = "IMG_$id.jpg",
        dateModified = id * 1000L,
        dateTaken = id * 1000L,
        size = size,
        width = 1200,
        height = 1600,
        bucketName = "Camera"
    )

    @Test
    fun `right swipe returns strictly to previous kept photo and never resurrects trashed photo`() {
        val a = photo(1)
        val b = photo(2)
        val c = photo(3)
        val d = photo(4)

        var state = DeckSessionState.startBatch(listOf(a, b, c, d))
        assertEquals(a, state.currentPhoto)
        assertFalse(state.hasPrevious)

        // 左滑保留 A -> 来到 B
        state = state.keepCurrent()
        assertEquals(b, state.currentPhoto)
        assertEquals(a, state.previousPhoto)

        // 上滑回收 B -> B 立即从可见牌堆移除，当前来到 C，上一张为保留照片 A
        state = state.trashPhoto(b)
        assertEquals(c, state.currentPhoto)
        assertEquals(a, state.previousPhoto)
        assertEquals(listOf(a, c, d), state.visibleDeck)
        assertEquals(1, state.trashedInBatchCount)
        assertEquals(b.size, state.trashedBytesInBatch)

        // 右滑返回上一张 -> 精准回到 A，B 绝对不会复活
        state = state.returnToPrevious()
        assertEquals(a, state.currentPhoto)
        assertFalse(state.visibleDeck.any { it.id == b.id })
        assertFalse(state.hasPrevious)
    }

    @Test
    fun `trashing first photo leaves no previous photo and advances cleanly`() {
        val a = photo(1)
        val b = photo(2)

        var state = DeckSessionState.startBatch(listOf(a, b))
        state = state.trashPhoto(a)

        assertEquals(b, state.currentPhoto)
        assertNull(state.previousPhoto)
        assertFalse(state.hasPrevious)
        assertEquals(1, state.reviewedCount)
        assertFalse(state.isBatchComplete)
    }

    @Test
    fun `trashing last remaining photo completes batch cleanly`() {
        val a = photo(1)
        val b = photo(2)

        var state = DeckSessionState.startBatch(listOf(a, b))
        state = state.keepCurrent() // 保留 A，来到 B
        state = state.trashPhoto(b) // 回收 B

        assertTrue(state.isBatchComplete)
        assertNull(state.currentPhoto)
        assertEquals(2, state.reviewedCount)
    }

    @Test
    fun `trashing every photo in batch reaches batch complete without index out of bounds`() {
        val batch = (1L..3L).map { photo(it) }
        var state = DeckSessionState.startBatch(batch)

        for (item in batch) {
            state = state.trashPhoto(item)
        }

        assertTrue(state.visibleDeck.isEmpty())
        assertTrue(state.isBatchComplete)
        assertEquals(3, state.trashedInBatchCount)
        assertEquals(3, state.reviewedCount)
        // 再次调用右滑与保留保持幂等安全
        assertEquals(state, state.returnToPrevious())
        assertEquals(state, state.keepCurrent())
    }

    @Test
    fun `updatePhotoMetadata enriches Live and HDR flags in place without shifting currentIndex`() {
        val a = photo(1)
        val b = photo(2)
        val c = photo(3)

        var state = DeckSessionState.startBatch(listOf(a, b, c)).keepCurrent() // 当前停在 B
        val enrichedB = b.copy(isLivePhoto = true, motionVideoOffset = 100L, motionVideoLength = 2048L, isHdr = true)
        state = state.updatePhotoMetadata(enrichedB)

        assertEquals(1, state.currentIndex)
        assertEquals(enrichedB, state.currentPhoto)
        assertTrue(state.currentPhoto!!.isLivePhoto)
        assertTrue(state.currentPhoto!!.isHdr)

        // 对不在队列中的照片保持幂等无副作用
        val unrelated = photo(999).copy(isHdr = true)
        assertEquals(state, state.updatePhotoMetadata(unrelated))
    }

    @Test
    fun `keepPhoto advances only when currentPhoto matches id and ignores duplicate or stale calls`() {
        val a = photo(1)
        val b = photo(2)
        val c = photo(3)

        var state = DeckSessionState.startBatch(listOf(a, b, c))
        // 过期回调不应推进
        assertEquals(state, state.keepPhoto(b.id))
        assertEquals(a, state.currentPhoto)

        // 匹配当前顶卡推进到 B
        state = state.keepPhoto(a.id)
        assertEquals(b, state.currentPhoto)

        // 重复触发 A 的回调必须幂等，绝不能跳过 B 直接到 C
        state = state.keepPhoto(a.id)
        assertEquals(b, state.currentPhoto)
        assertEquals(1, state.currentIndex)
    }

    @Test
    fun `returnToPreviousFrom rewinds only when currentPhoto matches id`() {
        val a = photo(1)
        val b = photo(2)
        val c = photo(3)

        var state = DeckSessionState.startBatch(listOf(a, b, c))
            .keepPhoto(a.id)
            .keepPhoto(b.id)
        assertEquals(c, state.currentPhoto)

        // 过期 ID 不回退
        assertEquals(state, state.returnToPreviousFrom(a.id))
        assertEquals(c, state.currentPhoto)

        // 匹配当前 ID 回退到 B，重复调用 C 不会二次回退到 A
        state = state.returnToPreviousFrom(c.id)
        assertEquals(b, state.currentPhoto)
        state = state.returnToPreviousFrom(c.id)
        assertEquals(b, state.currentPhoto)
    }

    @Test
    fun `batchGeneration increments on startBatch and stays stable across swipe actions`() {
        val a = photo(1)
        val b = photo(2)
        val c = photo(3)

        val gen0 = DeckSessionState.startBatch(listOf(a, b, c))
        assertEquals(0, gen0.batchGeneration)

        var gen1 = DeckSessionState.startBatch(listOf(a, b, c), batchGeneration = gen0.batchGeneration + 1)
        assertEquals(1, gen1.batchGeneration)

        gen1 = gen1.keepPhoto(a.id)
        assertEquals(1, gen1.batchGeneration)
        gen1 = gen1.trashPhoto(b)
        assertEquals(1, gen1.batchGeneration)
        gen1 = gen1.returnToPrevious()
        assertEquals(1, gen1.batchGeneration)

        val gen2 = DeckSessionState.startBatch(listOf(a), batchGeneration = gen1.batchGeneration + 1)
        assertEquals(2, gen2.batchGeneration)
    }

    @Test
    fun `mixed up, down, left and right sequence stays accurate and trashPhoto is idempotent`() {
        val p1 = photo(1, 100L)
        val p2 = photo(2, 200L)
        val p3 = photo(3, 300L)
        val p4 = photo(4, 400L)
        var state = DeckSessionState.startBatch(listOf(p1, p2, p3, p4))

        // up trash p1
        state = state.trashPhoto(p1)
        // duplicate callback for p1 must be no-op
        assertEquals(state, state.trashPhoto(p1))
        assertEquals(p2, state.currentPhoto)
        assertEquals(100L, state.trashedBytesInBatch)

        // down trash p2
        state = state.trashPhoto(p2)
        assertEquals(p3, state.currentPhoto)
        assertEquals(2, state.trashedInBatchCount)
        assertEquals(300L, state.trashedBytesInBatch)

        // left keep p3 -> p4
        state = state.keepPhoto(p3.id)
        assertEquals(p4, state.currentPhoto)

        // right return -> p3 (never p1/p2)
        state = state.returnToPrevious()
        assertEquals(p3, state.currentPhoto)
        assertEquals(listOf(p3, p4), state.visibleDeck)
    }

    @Test
    fun `restoreFailedTrash rolls back cleanly on same batch and preserves subsequent swipes`() {
        val p1 = photo(1, 100L)
        val p2 = photo(2, 200L)
        val p3 = photo(3, 300L)
        val p4 = photo(4, 400L)

        // 场景1：原地回滚当前项
        var state = DeckSessionState.startBatch(listOf(p1, p2, p3, p4), batchGeneration = 7)
        state = state.keepPhoto(p1.id) // currentIndex = 1 (p2)
        val origIdx = state.visibleDeck.indexOfFirst { it.id == p2.id }
        state = state.trashPhoto(p2) // visibleDeck = [p1, p3, p4], currentIndex = 1 (p3)
        assertEquals(1, state.trashedInBatchCount)
        assertEquals(200L, state.trashedBytesInBatch)

        val restoredSame = state.restoreFailedTrash(p2, expectedBatchGeneration = 7, originalIndex = origIdx)
        assertEquals(listOf(p1, p2, p3, p4), restoredSame.visibleDeck)
        assertEquals(1, restoredSame.currentIndex)
        assertEquals(p2, restoredSame.currentPhoto)
        assertEquals(0, restoredSame.trashedInBatchCount)
        assertEquals(0L, restoredSame.trashedBytesInBatch)
        // 幂等性：重复恢复同一张照片无副作用
        assertEquals(restoredSame, restoredSame.restoreFailedTrash(p2, expectedBatchGeneration = 7, originalIndex = origIdx))

        // 场景2：失败回调到达前用户已经继续左滑到 p4，恢复 p2 到原位不应打断当前卡片 p4
        val advanced = state.keepPhoto(p3.id) // visibleDeck = [p1, p3, p4], currentIndex = 2 (p4)
        val restoredAfterAdvance = advanced.restoreFailedTrash(p2, expectedBatchGeneration = 7, originalIndex = origIdx)
        assertEquals(listOf(p1, p2, p3, p4), restoredAfterAdvance.visibleDeck)
        assertEquals(3, restoredAfterAdvance.currentIndex)
        assertEquals(p4, restoredAfterAdvance.currentPhoto)
        assertEquals(0, restoredAfterAdvance.trashedInBatchCount)
        assertEquals(0L, restoredAfterAdvance.trashedBytesInBatch)

        // 场景3：已切换至新批次（batchGeneration 变化），过期回滚必须忽略
        val nextBatch = DeckSessionState.startBatch(listOf(p3, p4), batchGeneration = 8)
        assertEquals(nextBatch, nextBatch.restoreFailedTrash(p2, expectedBatchGeneration = 7, originalIndex = origIdx))
    }

    @Test
    fun `restoreFailedTrash preserves original batch order across consecutive, interleaved and out-of-order failures`() {
        val p1 = photo(1, 100L)
        val p2 = photo(2, 200L)
        val p3 = photo(3, 300L)
        val p4 = photo(4, 400L)

        // 1. 连续两笔入桶均失败（FIFO 顺序 1、2 回调）：两笔抢滑前 originalIndex 均为 0，恢复后必须保持 [1, 2, 3, 4] 且当前卡为 1
        var twoFail = DeckSessionState.startBatch(listOf(p1, p2, p3, p4), batchGeneration = 21)
        val idx1 = twoFail.visibleDeck.indexOfFirst { it.id == p1.id }
        twoFail = twoFail.trashPhoto(p1)
        val idx2 = twoFail.visibleDeck.indexOfFirst { it.id == p2.id }
        assertEquals(0, idx1)
        assertEquals(0, idx2)
        twoFail = twoFail.trashPhoto(p2)
        twoFail = twoFail.restoreFailedTrash(p1, expectedBatchGeneration = 21, originalIndex = idx1)
        twoFail = twoFail.restoreFailedTrash(p2, expectedBatchGeneration = 21, originalIndex = idx2)
        assertEquals(listOf(p1, p2, p3, p4), twoFail.visibleDeck)
        assertEquals(p1, twoFail.currentPhoto)
        assertEquals(0, twoFail.currentIndex)
        assertEquals(0, twoFail.trashedInBatchCount)
        assertEquals(0L, twoFail.trashedBytesInBatch)

        // 2. 两笔失败前用户又继续保留了第 3 张（当前停在第 4 张）：当前卡保持为 4，且右滑回看顺序严格为 4 -> 3 -> 2 -> 1
        var twoFailKeep = DeckSessionState.startBatch(listOf(p1, p2, p3, p4), batchGeneration = 21)
            .trashPhoto(p1)
            .trashPhoto(p2)
            .keepCurrent()
        assertEquals(p4, twoFailKeep.currentPhoto)
        twoFailKeep = twoFailKeep.restoreFailedTrash(p1, expectedBatchGeneration = 21, originalIndex = 0)
        twoFailKeep = twoFailKeep.restoreFailedTrash(p2, expectedBatchGeneration = 21, originalIndex = 0)
        assertEquals(listOf(p1, p2, p3, p4), twoFailKeep.visibleDeck)
        assertEquals(p4, twoFailKeep.currentPhoto)
        assertEquals(p3, twoFailKeep.returnToPrevious().currentPhoto)
        assertEquals(p2, twoFailKeep.returnToPrevious().returnToPrevious().currentPhoto)
        assertEquals(p1, twoFailKeep.returnToPrevious().returnToPrevious().returnToPrevious().currentPhoto)

        // 3. 先失败后成功：1 失败恢复，2 留在回收站
        var failThenOk = DeckSessionState.startBatch(listOf(p1, p2, p3, p4), batchGeneration = 21)
            .trashPhoto(p1)
            .trashPhoto(p2)
        failThenOk = failThenOk.restoreFailedTrash(p1, expectedBatchGeneration = 21, originalIndex = 0)
        assertEquals(listOf(p1, p3, p4), failThenOk.visibleDeck)
        assertEquals(p1, failThenOk.currentPhoto)
        assertEquals(1, failThenOk.trashedInBatchCount)
        assertEquals(200L, failThenOk.trashedBytesInBatch)

        // 4. 先成功后失败：1 留在回收站，2 失败恢复至 [2, 3, 4] 且当前卡为 2
        var okThenFail = DeckSessionState.startBatch(listOf(p1, p2, p3, p4), batchGeneration = 21)
            .trashPhoto(p1)
            .trashPhoto(p2)
        okThenFail = okThenFail.restoreFailedTrash(p2, expectedBatchGeneration = 21, originalIndex = 0)
        assertEquals(listOf(p2, p3, p4), okThenFail.visibleDeck)
        assertEquals(p2, okThenFail.currentPhoto)
        assertEquals(1, okThenFail.trashedInBatchCount)
        assertEquals(100L, okThenFail.trashedBytesInBatch)

        // 5. 乱序失败回调（2 先回调，1 后回调）：依然严格恢复为 [1, 2, 3, 4] 且当前卡为 1
        var outOfOrder = DeckSessionState.startBatch(listOf(p1, p2, p3, p4), batchGeneration = 21)
            .trashPhoto(p1)
            .trashPhoto(p2)
        outOfOrder = outOfOrder.restoreFailedTrash(p2, expectedBatchGeneration = 21, originalIndex = 0)
        outOfOrder = outOfOrder.restoreFailedTrash(p1, expectedBatchGeneration = 21, originalIndex = 0)
        assertEquals(listOf(p1, p2, p3, p4), outOfOrder.visibleDeck)
        assertEquals(p1, outOfOrder.currentPhoto)

        // 6. 跨批次切新队列：两笔过期回调均被忽略
        val switched = DeckSessionState.startBatch(listOf(p4, p3, p2, p1), batchGeneration = 22)
        assertEquals(
            switched,
            switched.restoreFailedTrash(p1, expectedBatchGeneration = 21, originalIndex = 0)
                .restoreFailedTrash(p2, expectedBatchGeneration = 21, originalIndex = 0)
        )
    }
}
