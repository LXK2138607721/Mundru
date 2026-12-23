package com.lumina.cleaner.domain.album

import com.lumina.cleaner.core.model.SamplingMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class ColdStartPrefetcherTest {
    private val mode = SamplingMode.RANDOM_WALK
    private val load = CachedColdStartBatch(
        LibrarySnapshot(emptyList(), emptySet(), 0),
        BatchLoadResult(emptyList(), false, emptyList(), emptyMap(), true)
    )

    @Test
    fun matchingPrefetchCanBeConsumedOnlyOnce() = runBlocking {
        val prefetcher = ColdStartPrefetcher(this, AtomicInteger())
        prefetcher.start(true, mode, 15, 1080) { _, _, _, _, publish -> publish(load) }
        assertSame(load, prefetcher.consumeIfCompatible(mode, 15, 1080, 0))
        assertNull(prefetcher.consumeIfCompatible(mode, 15, 1080, 0))
    }

    @Test
    fun incompatibleModeBatchWidthOrEpochDiscardsThePrefetch() = runBlocking {
        val prefetcher = ColdStartPrefetcher(this, AtomicInteger())
        val claims = listOf(
            suspend { prefetcher.consumeIfCompatible(SamplingMode.TIME_CAPSULE, 15, 1080, 0) },
            suspend { prefetcher.consumeIfCompatible(SamplingMode.QUARTER_CLEANUP, 15, 1080, 0) },
            suspend { prefetcher.consumeIfCompatible(mode, 30, 1080, 0) },
            suspend { prefetcher.consumeIfCompatible(mode, 15, 720, 0) },
            suspend { prefetcher.consumeIfCompatible(mode, 15, 1080, 1) }
        )
        for (claim in claims) {
            prefetcher.start(true, mode, 15, 1080) { _, _, _, _, publish -> publish(load) }
            assertNull(claim())
            assertNull(prefetcher.consumeIfCompatible(mode, 15, 1080, 0))
        }
    }

    @Test
    fun mutationDuringPrefetchDiscardsTheResult() = runBlocking {
        val epoch = AtomicInteger()
        val prefetcher = ColdStartPrefetcher(this, epoch)
        val resume = CompletableDeferred<Unit>()
        prefetcher.start(true, mode, 15, 1080) { _, _, _, isCurrent, publish ->
            resume.await()
            assertFalse(isCurrent())
            publish(load)
        }
        val claim = async { prefetcher.consumeIfCompatible(mode, 15, 1080, 0) }
        yield()
        epoch.incrementAndGet()
        assertTrue(resume.complete(Unit))
        assertNull(claim.await())
    }

    @Test
    fun cancellingAWaitingScreenStopsItsProcessPrefetch() = runBlocking {
        val prefetcher = ColdStartPrefetcher(this, AtomicInteger())
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        prefetcher.start(true, mode, 15, 1080) { _, _, _, _, _ ->
            try {
                started.complete(Unit)
                awaitCancellation()
            } finally {
                stopped.complete(Unit)
            }
        }
        started.await()
        val claim = async(start = CoroutineStart.UNDISPATCHED) {
            prefetcher.consumeIfCompatible(mode, 15, 1080, 0)
        }
        claim.cancelAndJoin()
        yield()
        try {
            assertTrue(stopped.isCompleted)
            assertNull(prefetcher.consumeIfCompatible(mode, 15, 1080, 0))
        } finally {
            prefetcher.discard()
        }
    }

    @Test
    fun cancelledClaimDoesNotDiscardAReplacementPrefetch() = runBlocking {
        val prefetcher = ColdStartPrefetcher(this, AtomicInteger())
        prefetcher.start(true, mode, 15, 1080) { _, _, _, _, _ -> awaitCancellation() }
        val claim = async(start = CoroutineStart.UNDISPATCHED) {
            prefetcher.consumeIfCompatible(mode, 15, 1080, 0)
        }
        claim.cancel()
        prefetcher.start(true, mode, 15, 720) { _, _, _, _, publish -> publish(load) }
        claim.join()
        assertSame(load, prefetcher.consumeIfCompatible(mode, 15, 720, 0))
    }

    @Test
    fun doesNotStartBeforeOnboarding() = runBlocking {
        val prefetcher = ColdStartPrefetcher(this, AtomicInteger())
        var started = false
        prefetcher.start(false, mode, 15, 1080) { _, _, _, _, _ -> started = true }
        yield()
        assertFalse(started)
        assertNull(prefetcher.consumeIfCompatible(mode, 15, 1080, 0))
    }
}
