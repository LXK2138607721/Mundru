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
}
