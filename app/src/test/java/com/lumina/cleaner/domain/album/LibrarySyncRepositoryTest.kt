package com.lumina.cleaner.domain.album

import com.lumina.cleaner.core.database.ActivePhotoState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class LibrarySyncRepositoryTest {

    private fun stateOf(id: Long, viewCount: Int) = ActivePhotoState(
        id = id,
        lastViewedAt = 1000L * id,
        viewCount = viewCount,
        dHash = null,
        isLivePhoto = false,
        motionVideoOffset = 0L,
        motionVideoLength = 0L,
        isHdr = false
    )

    @Test
    fun `loadStatesWithCache reuses snapshot when epoch and visibleIds match, and invalidates on epoch bump`() = runBlocking {
        val cacheSlot = arrayOfNulls<Triple<Int, Set<Long>, Map<Long, ActivePhotoState>>>(1)
        val epoch = AtomicInteger(1)
        val visibleIds = setOf(10L, 20L)
        var dbFetchCount = 0
        var viewCount = 1

        val first = LibrarySyncRepository.loadStatesWithCache(
            visibleIds = visibleIds,
            cacheSlot = cacheSlot,
            photoMutationEpoch = epoch,
            flushAndAwait = {},
            fetchActiveStates = {
                dbFetchCount++
                listOf(stateOf(10L, viewCount), stateOf(20L, viewCount), stateOf(99L, 5))
            }
        )
        assertEquals(1, dbFetchCount)
        assertEquals(setOf(10L, 20L), first.keys)

        // 相同 Epoch 且同一个 Set 引用：直接命中缓存，0 次数据库读取
        val second = LibrarySyncRepository.loadStatesWithCache(
            visibleIds = visibleIds,
            cacheSlot = cacheSlot,
            photoMutationEpoch = epoch,
            flushAndAwait = {},
            fetchActiveStates = {
                dbFetchCount++
                emptyList()
            }
        )
        assertSame(first, second)
        assertEquals(1, dbFetchCount)

        // 共享 Epoch 递增（例如左滑保留或上滑入桶）：缓存立刻失效重查
        epoch.incrementAndGet()
        viewCount = 2
        val third = LibrarySyncRepository.loadStatesWithCache(
            visibleIds = visibleIds,
            cacheSlot = cacheSlot,
            photoMutationEpoch = epoch,
            flushAndAwait = {},
            fetchActiveStates = {
                dbFetchCount++
                listOf(stateOf(10L, viewCount), stateOf(20L, viewCount))
            }
        )
        assertEquals(2, dbFetchCount)
        assertEquals(2, third.getValue(10L).viewCount)
    }

    @Test
    fun `loadStatesWithCache skips caching when epoch mutates mid-await`() = runBlocking {
        val cacheSlot = arrayOfNulls<Triple<Int, Set<Long>, Map<Long, ActivePhotoState>>>(1)
        val epoch = AtomicInteger(1)
        val visibleIds = setOf(1L)
        var dbFetchCount = 0

        LibrarySyncRepository.loadStatesWithCache(
            visibleIds = visibleIds,
            cacheSlot = cacheSlot,
            photoMutationEpoch = epoch,
            flushAndAwait = {},
            fetchActiveStates = {
                dbFetchCount++
                epoch.incrementAndGet() // 模拟并发写操作改写了共享 Epoch
                listOf(stateOf(1L, 1))
            }
        )

        LibrarySyncRepository.loadStatesWithCache(
            visibleIds = visibleIds,
            cacheSlot = cacheSlot,
            photoMutationEpoch = epoch,
            flushAndAwait = {},
            fetchActiveStates = {
                dbFetchCount++
                listOf(stateOf(1L, 2))
            }
        )

        assertEquals(2, dbFetchCount)
    }

    @Test
    fun `loadStatesWithCache builds map on buildContext and invalidates on distinct visibleIds reference`() = runBlocking {
        val cacheSlot = arrayOfNulls<Triple<Int, Set<Long>, Map<Long, ActivePhotoState>>>(1)
        val epoch = AtomicInteger(3)
        val callerThread = Thread.currentThread().name
        val idsA = HashSet(listOf(10L, 20L))
        val idsB = HashSet(listOf(10L, 20L)) // 内容相同但引用不同，必须严格失效重查
        var dbFetchCount = 0

        val first = LibrarySyncRepository.loadStatesWithCache(
            visibleIds = idsA,
            cacheSlot = cacheSlot,
            photoMutationEpoch = epoch,
            flushAndAwait = {},
            fetchActiveStates = {
                dbFetchCount++
                listOf(stateOf(10L, 1), stateOf(20L, 2))
            },
            buildContext = Dispatchers.Default
        )
        assertEquals(1, dbFetchCount)
        assertEquals(setOf(10L, 20L), first.keys)

        val second = LibrarySyncRepository.loadStatesWithCache(
            visibleIds = idsB,
            cacheSlot = cacheSlot,
            photoMutationEpoch = epoch,
            flushAndAwait = {},
            fetchActiveStates = {
                dbFetchCount++
                listOf(stateOf(10L, 5), stateOf(20L, 6))
            },
            buildContext = Dispatchers.Default
        )
        assertEquals(2, dbFetchCount)
        assertEquals(5, second.getValue(10L).viewCount)

        // 验证 buildContext 分发器确实运行于非调用线程（使用独立单线程执行器验证线程切换）
        val builderThreadName = arrayOfNulls<String>(1)
        val testExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
            Thread(r, "test-buildmap-worker")
        }
        try {
            val workerDispatcher = testExecutor.asCoroutineDispatcher()
            LibrarySyncRepository.loadStatesWithCache(
                visibleIds = object : AbstractSet<Long>() {
                    override val size: Int get() = 1
                    override fun iterator(): Iterator<Long> = listOf(10L).iterator()
                    override fun contains(element: Long): Boolean {
                        builderThreadName[0] = Thread.currentThread().name
                        return element == 10L
                    }
                },
                cacheSlot = arrayOfNulls(1),
                photoMutationEpoch = epoch,
                flushAndAwait = {},
                fetchActiveStates = { listOf(stateOf(10L, 1)) },
                buildContext = workerDispatcher
            )
        } finally {
            testExecutor.shutdown()
        }
        assertEquals(true, builderThreadName[0]?.startsWith("test-buildmap-worker"))
        assertEquals(false, builderThreadName[0] == callerThread)
    }
}
