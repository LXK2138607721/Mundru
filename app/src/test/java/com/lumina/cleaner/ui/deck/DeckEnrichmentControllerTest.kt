package com.lumina.cleaner.ui.deck

import android.content.Context
import android.net.Uri
import com.lumina.cleaner.core.database.PhotoDao
import com.lumina.cleaner.core.database.PhotoDHashRow
import com.lumina.cleaner.core.database.PhotoWriteQueue
import com.lumina.cleaner.core.model.PhotoItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class DeckEnrichmentControllerTest {

    private val uri = mock(Uri::class.java)
    private val context = mock(Context::class.java)

    private fun photo(id: Long, modified: Long = 1000L, taken: Long = 1000L + id * 1000L) = PhotoItem(
        id = id,
        uri = uri,
        displayName = "IMG_$id.jpg",
        dateModified = modified,
        dateTaken = taken,
        size = 2048L,
        width = 1080,
        height = 1440,
        bucketName = "Camera",
        motionVideoLength = -1L
    )

    @Test
    fun `returning to normal mode twice with stale dHashMap performs zero recomputes and zero DB writes`() = runBlocking {
        val photos = (1L..6L).map { photo(it) }
        val dbDHashes = ConcurrentHashMap<Long, Long>().apply { put(1L, 17L) }
        val dbWrites = mutableListOf<List<Pair<Long, Long>>>()
        val getByIdsCalls = AtomicInteger(0)
        val computeCalls = mutableListOf<Long>()
        val committedCallbacks = mutableListOf<Map<Long, Long>>()

        val dao = mock(PhotoDao::class.java)
        `when`(dao.getDHashesByIds(org.mockito.ArgumentMatchers.anyList())).thenAnswer { inv ->
            getByIdsCalls.incrementAndGet()
            @Suppress("UNCHECKED_CAST")
            val ids = inv.getArgument<List<Long>>(0)
            ids.mapNotNull { id -> dbDHashes[id]?.let { PhotoDHashRow(id, it) } }
        }
        `when`(dao.updateDHashBatch(org.mockito.ArgumentMatchers.anyList())).thenAnswer { inv ->
            @Suppress("UNCHECKED_CAST")
            val batch = inv.getArgument<List<Pair<Long, Long>>>(0)
            dbWrites.add(batch)
            for ((id, h) in batch) {
                dbDHashes[id] = h
            }
            Unit
        }

        val epoch = AtomicInteger(0)
        val queue = PhotoWriteQueue(this)
        val controller = DeckEnrichmentController(
            context = context,
            photoDaoProvider = { dao },
            photoWrites = queue,
            photoMutationEpoch = epoch,
            failedHashVersions = ConcurrentHashMap(),
            lastDeckInteractionMsRef = longArrayOf(0L),
            isVortexActiveProvider = { false },
            isMainScreenActiveProvider = { true },
            currentFrontPhotoProvider = { photos[0] },
            onApplyPhotoMetadata = {},
            onDHashesCommitted = { committedCallbacks.add(it) },
            dHashComputer = { item ->
                computeCalls.add(item.id)
                1000L + item.id
            },
            nowElapsedMsProvider = { 10_000L },
            hashStepPauseMs = 0L,
            mainDispatcher = Dispatchers.Unconfined
        )

        val staleInitialMap = mapOf(1L to 17L)

        // 1. 首次普通模式：计算并写入 2..6
        controller.launchBackgroundEnrichment(this, photos, photos, staleInitialMap, allowBatchScan = true)
        controller.dHashIndexJob?.join()
        controller.enrichBatchJob?.join()
        queue.awaitPendingWrites()
        assertEquals(setOf(2L, 3L, 4L, 5L, 6L), computeCalls.toSet())
        assertEquals(1, dbWrites.size)
        assertEquals(setOf(2L, 3L, 4L, 5L, 6L), dbWrites[0].map { it.first }.toSet())
        assertEquals(5, committedCallbacks.last().size)
        val epochAfterFirst = epoch.get()
        val getByIdsAfterFirst = getByIdsCalls.get()

        // 2. 低功耗模式：严格禁扫，无新增计算与写入
        computeCalls.clear()
        dbWrites.clear()
        controller.launchBackgroundEnrichment(this, photos, photos, staleInitialMap, allowBatchScan = false)
        controller.dHashIndexJob?.join()
        controller.enrichBatchJob?.join()
        queue.awaitPendingWrites()
        assertTrue(computeCalls.isEmpty())
        assertTrue(dbWrites.isEmpty())
        assertEquals(epochAfterFirst, epoch.get())

        // 3. 连续两次切回普通模式（即便调用方仍传旧 staleInitialMap）：新增计算、DB 查询与写入全为 0
        repeat(2) {
            controller.launchBackgroundEnrichment(this, photos, photos, staleInitialMap, allowBatchScan = true)
            controller.dHashIndexJob?.join()
            controller.enrichBatchJob?.join()
            queue.awaitPendingWrites()
            assertTrue("Expected zero recomputes on return #${it + 1}", computeCalls.isEmpty())
            assertTrue("Expected zero DB writes on return #${it + 1}", dbWrites.isEmpty())
            assertEquals("Expected zero extra DB queries on return #${it + 1}", getByIdsAfterFirst, getByIdsCalls.get())
            assertEquals("Expected photoMutationEpoch unchanged", epochAfterFirst, epoch.get())
        }

        // 4. 即使重建控制器（内存缓存清空）且沿用旧 staleInitialMap，仅主键核验 <=8 候选后仍 0 重算、0 写入
        val freshController = DeckEnrichmentController(
            context = context,
            photoDaoProvider = { dao },
            photoWrites = queue,
            photoMutationEpoch = epoch,
            failedHashVersions = ConcurrentHashMap(),
            lastDeckInteractionMsRef = longArrayOf(0L),
            isVortexActiveProvider = { false },
            isMainScreenActiveProvider = { true },
            currentFrontPhotoProvider = { photos[0] },
            onApplyPhotoMetadata = {},
            dHashComputer = { item ->
                computeCalls.add(item.id)
                2000L + item.id
            },
            nowElapsedMsProvider = { 10_000L },
            hashStepPauseMs = 0L,
            mainDispatcher = Dispatchers.Unconfined
        )
        freshController.launchBackgroundEnrichment(this, photos, photos, staleInitialMap, allowBatchScan = true)
        freshController.dHashIndexJob?.join()
        freshController.enrichBatchJob?.join()
        queue.awaitPendingWrites()
        assertTrue("Expected zero recomputes after controller recreation", computeCalls.isEmpty())
        assertTrue("Expected zero DB writes after controller recreation", dbWrites.isEmpty())
        assertEquals(epochAfterFirst, epoch.get())

        // 5. 若照片 3 被编辑（dateModified 变更且库内指纹失效），版本缓存不误屏蔽，精准只重算 3
        dbDHashes.remove(3L)
        val editedPhotos = photos.map { if (it.id == 3L) it.copy(dateModified = 2000L) else it }
        controller.launchBackgroundEnrichment(this, editedPhotos, editedPhotos, staleInitialMap, allowBatchScan = true)
        controller.dHashIndexJob?.join()
        controller.enrichBatchJob?.join()
        queue.awaitPendingWrites()
        assertEquals(listOf(3L), computeCalls)
        assertEquals(1, dbWrites.size)
        assertEquals(listOf(3L), dbWrites[0].map { it.first })
    }

    @Test
    fun `failed dHash DB write does not poison in-memory persisted version cache`() = runBlocking {
        val photos = (1L..3L).map { photo(it) }
        val dbDHashes = ConcurrentHashMap<Long, Long>().apply { put(1L, 17L) }
        var shouldFail = true
        val computeCalls = mutableListOf<Long>()

        val dao = mock(PhotoDao::class.java)
        `when`(dao.getDHashesByIds(org.mockito.ArgumentMatchers.anyList())).thenAnswer { inv ->
            @Suppress("UNCHECKED_CAST")
            val ids = inv.getArgument<List<Long>>(0)
            ids.mapNotNull { id -> dbDHashes[id]?.let { PhotoDHashRow(id, it) } }
        }
        `when`(dao.updateDHashBatch(org.mockito.ArgumentMatchers.anyList())).thenAnswer { inv ->
            if (shouldFail) throw IllegalStateException("synthetic write fail")
            @Suppress("UNCHECKED_CAST")
            val batch = inv.getArgument<List<Pair<Long, Long>>>(0)
            for ((id, h) in batch) dbDHashes[id] = h
            Unit
        }

        val failures = AtomicInteger(0)
        val queue = PhotoWriteQueue(this, onWriteFailure = { failures.incrementAndGet() })
        val controller = DeckEnrichmentController(
            context = context,
            photoDaoProvider = { dao },
            photoWrites = queue,
            photoMutationEpoch = AtomicInteger(0),
            failedHashVersions = ConcurrentHashMap(),
            lastDeckInteractionMsRef = longArrayOf(0L),
            isVortexActiveProvider = { false },
            isMainScreenActiveProvider = { true },
            currentFrontPhotoProvider = { photos[0] },
            onApplyPhotoMetadata = {},
            dHashComputer = { item ->
                computeCalls.add(item.id)
                3000L + item.id
            },
            nowElapsedMsProvider = { 10_000L },
            hashStepPauseMs = 0L,
            mainDispatcher = Dispatchers.Unconfined
        )

        val initial = mapOf(1L to 17L)
        controller.launchBackgroundEnrichment(this, photos, photos, initial, allowBatchScan = true)
        controller.dHashIndexJob?.join()
        queue.awaitPendingWrites()
        assertEquals(1, failures.get())
        assertEquals(setOf(2L, 3L), computeCalls.toSet())

        // 写库恢复后再次进入普通模式应能正常补齐并落库
        shouldFail = false
        computeCalls.clear()
        controller.launchBackgroundEnrichment(this, photos, photos, initial, allowBatchScan = true)
        controller.dHashIndexJob?.join()
        queue.awaitPendingWrites()
        assertEquals(setOf(2L, 3L), computeCalls.toSet())
        assertEquals(3, dbDHashes.size)
    }
}
