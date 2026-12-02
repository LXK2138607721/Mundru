package com.lumina.cleaner.core.database

import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class ActivePhotoStatesRoomTest {
    @Test
    fun projectionReflectsCommittedReviewTrashAndRestore() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, MundruDatabase::class.java).build()
        try {
            val dao = database.photoDao()
            val writes = PhotoWriteQueue(this)
            val reviews = ReviewWriteCoalescer(writes, this, dao::markViewedEvents)
            val first = photo(1L)
            val second = photo(2L)
            val initial = ActivePhotoState(first.id, 0L, 0, null, false, 0L, 0L, false)
            val untouched = initial.copy(id = second.id)

            dao.insertOrUpdateAll(listOf(first, second))
            assertEquals(listOf(initial, untouched).associateBy { it.id }, dao.getActivePhotoStates().associateBy { it.id })

            val hash = Long.MIN_VALUE + 42L
            writes.enqueue { dao.updateMotionAndHdrBatch(listOf(MotionHdrUpdate(first.id, true, 128L, 512L, true))) }
            writes.enqueue { dao.updateDHashBatch(listOf(first.id to hash)) }
            reviews.recordReview(first.id, 100L)
            reviews.flushNow()
            writes.awaitPendingWrites()

            val kept = initial.copy(
                lastViewedAt = 100L,
                viewCount = 1,
                dHash = hash,
                isLivePhoto = true,
                motionVideoOffset = 128L,
                motionVideoLength = 512L,
                isHdr = true
            )
            assertEquals(listOf(kept, untouched).associateBy { it.id }, dao.getActivePhotoStates().associateBy { it.id })

            writes.enqueue {
                database.withTransaction {
                    dao.markViewed(first.id, 200L)
                    dao.moveToTrash(LocalTrashEntity(first.id, first.uriString, first.size, 200L))
                }
            }
            writes.awaitPendingWrites()
            assertEquals(listOf(untouched), dao.getActivePhotoStates())

            writes.enqueue {
                database.withTransaction {
                    dao.restoreFromTrashBatch(listOf(first.id))
                    dao.markViewedBatch(listOf(first.id), 300L)
                }
            }
            writes.awaitPendingWrites()
            val restored = kept.copy(lastViewedAt = 300L, viewCount = 3)
            assertEquals(listOf(restored, untouched).associateBy { it.id }, dao.getActivePhotoStates().associateBy { it.id })
        } finally {
            database.close()
        }
    }

    private fun photo(id: Long) = PhotoEntity(
        id = id,
        uriString = "content://media/external/images/media/$id",
        displayName = "IMG_$id.jpg",
        dateModified = id * 1000L,
        dateTaken = id * 1000L,
        size = 1024L,
        width = 100,
        height = 100,
        bucketName = "Camera",
        relativePath = null
    )
}
