package com.lumina.cleaner.ui.deck

import com.lumina.cleaner.core.model.PhotoItem

/**
 * 卡片主舞台会话纯状态模型 (DeckSessionState)
 *
 * 核心语义铁律：
 * 1. 左滑保留 (keepCurrent)：当前照片保留在 [visibleDeck] 中，[currentIndex] 前进一步；
 * 2. 上滑回收 (trashCurrent)：当前照片立即移出 [visibleDeck]，并计入本轮回收统计，[currentIndex] 保持不变从而自然指向下一张；
 * 3. 右滑回看 (returnToPrevious)：严格返回 [visibleDeck] 中的上一张「保留照片」([currentIndex - 1])，
 *    已经进入回收站的照片绝不会因右滑而重新复活回到主界面。
 */
data class DeckSessionState(
    val visibleDeck: List<PhotoItem> = emptyList(),
    val currentIndex: Int = 0,
    val initialBatchCount: Int = 0,
    val trashedInBatchCount: Int = 0,
    val trashedBytesInBatch: Long = 0L,
    val batchGeneration: Int = 0,
    val initialBatchOrder: List<Long> = emptyList()
) {
    val currentPhoto: PhotoItem?
        get() = visibleDeck.getOrNull(currentIndex)

    val previousPhoto: PhotoItem?
        get() = if (currentIndex > 0) visibleDeck.getOrNull(currentIndex - 1) else null

    val hasPrevious: Boolean
        get() = currentIndex > 0 && previousPhoto != null

    val isBatchComplete: Boolean
        get() = initialBatchCount > 0 && (visibleDeck.isEmpty() || currentIndex >= visibleDeck.size)

    val reviewedCount: Int
        get() = (currentIndex + trashedInBatchCount).coerceIn(0, initialBatchCount)

    /** 左滑保留当前照片，前进至下一张 */
    fun keepCurrent(): DeckSessionState {
        if (currentIndex >= visibleDeck.size) return this
        return copy(currentIndex = currentIndex + 1)
    }

    /** 仅当当前顶卡严格匹配 [photoId] 时推进，防止过期回调导致连跳两张 */
    fun keepPhoto(photoId: Long): DeckSessionState {
        if (currentPhoto?.id != photoId) return this
        return keepCurrent()
    }

    /**
     * 上滑将指定照片（默认当前照片）移入本地回收站：
     * 立即从可见牌堆中移除该照片，使其彻底脱离右滑回看历史。
     */
    fun trashPhoto(photo: PhotoItem): DeckSessionState {
        val idx = visibleDeck.indexOfFirst { it.id == photo.id }
        if (idx < 0) return this
        val updated = visibleDeck.toMutableList().apply { removeAt(idx) }
        val nextIndex = when {
            idx < currentIndex -> (currentIndex - 1).coerceAtLeast(0)
            else -> currentIndex.coerceAtMost(updated.size)
        }
        return copy(
            visibleDeck = updated,
            currentIndex = nextIndex,
            trashedInBatchCount = trashedInBatchCount + 1,
            trashedBytesInBatch = trashedBytesInBatch + photo.size
        )
    }

    /**
     * 当移入回收站数据库事务失败时按批次原始稳定顺序 [initialBatchOrder] 与照片 ID 精准补偿：
     * - 若用户已切入新批次或该照片已在牌堆中，幂等跳过绝不污染新批次；
     * - 连续多笔入桶均失败、交错成功/失败或回调乱序到达时，严格按批次初始顺序插回，杜绝卡片顺序颠倒；
     * - 若用户在失败回调到达前已继续向后滑卡，在原位补回照片并同步右移 [currentIndex]，绝不覆盖或打断后续滑动；
     * - 同步回退本轮回收计数与体积统计。
     */
    fun restoreFailedTrash(
        photo: PhotoItem,
        expectedBatchGeneration: Int,
        originalIndex: Int = 0
    ): DeckSessionState {
        if (batchGeneration != expectedBatchGeneration) return this
        if (visibleDeck.any { it.id == photo.id }) return this
        val targetOrderPos = initialBatchOrder.indexOf(photo.id)
        val insertPos = if (targetOrderPos >= 0) {
            val orderRank = HashMap<Long, Int>(initialBatchOrder.size * 2)
            for (i in initialBatchOrder.indices) {
                orderRank[initialBatchOrder[i]] = i
            }
            val firstAfter = visibleDeck.indexOfFirst { existing ->
                val rank = orderRank[existing.id]
                rank != null && rank > targetOrderPos
            }
            if (firstAfter >= 0) firstAfter else visibleDeck.size
        } else {
            originalIndex.coerceIn(0, visibleDeck.size)
        }
        val updated = visibleDeck.toMutableList().apply { add(insertPos, photo) }
        val nextIndex = if (insertPos < currentIndex) {
            (currentIndex + 1).coerceAtMost(updated.size)
        } else {
            currentIndex.coerceAtMost(updated.size)
        }
        return copy(
            visibleDeck = updated,
            currentIndex = nextIndex,
            trashedInBatchCount = (trashedInBatchCount - 1).coerceAtLeast(0),
            trashedBytesInBatch = (trashedBytesInBatch - photo.size).coerceAtLeast(0L)
        )
    }

    /** 右滑返回上一张已保留的照片（绝不复活已回收照片） */
    fun returnToPrevious(): DeckSessionState {
        if (currentIndex <= 0) return this
        return copy(currentIndex = currentIndex - 1)
    }

    /** 仅当当前顶卡严格匹配 [photoId] 时返回上一张，保持幂等防重复回退 */
    fun returnToPreviousFrom(photoId: Long): DeckSessionState {
        if (currentPhoto?.id != photoId) return this
        return returnToPrevious()
    }

    /** 后台异步补齐实况/HDR 元数据时原地静默刷新对应照片，绝不干扰当前索引或活跃手势 */
    fun updatePhotoMetadata(updated: PhotoItem): DeckSessionState {
        val idx = visibleDeck.indexOfFirst { it.id == updated.id }
        if (idx < 0 || visibleDeck[idx] == updated) return this
        val copyList = visibleDeck.toMutableList()
        copyList[idx] = updated
        return copy(visibleDeck = copyList)
    }

    /**
     * 后台静默 MediaStore 对账完成后，温和剔除「尚未浏览到、但在外部相册已被删除」的后续照片：
     * 严禁触碰当前正在浏览的顶卡 (currentIndex) 与已浏览的历史卡 (< currentIndex)，
     * 同时同步校准 [initialBatchCount]，确保无闪跳、无错位且后续绝不滑到已删幽灵图。
     */
    fun pruneMissingUpcoming(validIds: Set<Long>): DeckSessionState {
        if (visibleDeck.isEmpty() || currentIndex >= visibleDeck.lastIndex) return this
        var removedCount = 0
        val filtered = ArrayList<PhotoItem>(visibleDeck.size)
        for (i in visibleDeck.indices) {
            val item = visibleDeck[i]
            if (i > currentIndex && item.id !in validIds) {
                removedCount++
            } else {
                filtered.add(item)
            }
        }
        if (removedCount == 0) return this
        val minCount = currentIndex + trashedInBatchCount + 1
        return copy(
            visibleDeck = filtered,
            initialBatchCount = (initialBatchCount - removedCount).coerceAtLeast(minCount)
        )
    }

    companion object {
        fun startBatch(batch: List<PhotoItem>, batchGeneration: Int = 0): DeckSessionState = DeckSessionState(
            visibleDeck = batch,
            currentIndex = 0,
            initialBatchCount = batch.size,
            trashedInBatchCount = 0,
            trashedBytesInBatch = 0L,
            batchGeneration = batchGeneration,
            initialBatchOrder = batch.map { it.id }
        )
    }
}
