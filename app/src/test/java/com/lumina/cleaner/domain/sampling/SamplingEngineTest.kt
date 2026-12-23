package com.lumina.cleaner.domain.sampling

import android.net.Uri
import com.lumina.cleaner.core.model.QuarterBucket
import com.lumina.cleaner.core.model.PhotoItem
import com.lumina.cleaner.core.model.PhotoReviewState
import com.lumina.cleaner.core.model.SamplingMode
import java.time.LocalDate
import java.time.ZoneId
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito.mock

class SamplingEngineTest {
    private val day = 86_400_000L
    private val now = time("2026-01-02")
    private val engine = SamplingEngine({ now }, Random(23))
    private val uri = mock(Uri::class.java)

    private fun time(date: String) = LocalDate.parse(date).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private fun photo(id: Long, taken: Long = now - 200 * day, modified: Long = taken, album: String = "Camera") =
        PhotoItem(id, uri, "IMG_$id.jpg", modified, taken, 1000, 100, 100, album)

    private data class Review(override val lastViewedAt: Long, override val viewCount: Int) : PhotoReviewState

    private fun reviews(history: Map<Long, Long>, counts: Map<Long, Int> = emptyMap()) =
        (history.keys + counts.keys).associateWith { Review(history[it] ?: 0L, counts[it] ?: 0) }

    @Test fun `24 hour cooldown is strict and expires exactly at the boundary`() {
        val photos = (1L..4L).map { photo(it) }
        val history = mapOf(1L to now - 1, 2L to now - SamplingEngine.COOLDOWN_WINDOW_MS + 1,
            3L to now - SamplingEngine.COOLDOWN_WINDOW_MS)
        assertEquals(setOf(3L, 4L), engine.getStratifiedRandomBatch(photos, 15, reviews(history)).map { it.id }.toSet())
    }

    @Test fun `cooling items never fill a short batch`() {
        val photos = (1L..20L).map { photo(it) }
        val history = (1L..19L).associateWith { now - 1000 }
        assertEquals(listOf(20L), engine.getStratifiedRandomBatch(photos, 15, reviews(history)).map { it.id })
        assertTrue(engine.getStratifiedRandomBatch(photos, 15, reviews(photos.associate { it.id to now })).isEmpty())
    }

    @Test fun `future review timestamps remain cooling`() {
        assertTrue(engine.getStratifiedRandomBatch(listOf(photo(1)), 5, reviews(mapOf(1L to now + day))).isEmpty())
    }

    @Test fun `all modes reject nonpositive sizes and deduplicate ids`() {
        val photos = listOf(photo(1), photo(1), photo(2))
        for (size in listOf(-1, 0)) {
            assertTrue(engine.getStratifiedRandomBatch(photos, size, emptyMap()).isEmpty())
            assertTrue(engine.getTimeCapsuleBatch(photos, size).isEmpty())
            assertTrue(engine.getAlbumCleanupBatch(photos, size, "Camera").isEmpty())
            assertTrue(engine.getQuarterCleanupBatch(photos, size, null).isEmpty())
            assertTrue(engine.getLargePhotoCleanupBatch(photos, size).isEmpty())
        }
        assertEquals(2, engine.getStratifiedRandomBatch(photos, 15, emptyMap()).size)
        assertEquals(2, engine.getTimeCapsuleBatch(photos, 15).size)
        assertEquals(2, engine.getAlbumCleanupBatch(photos, 15, "Camera").size)
        assertEquals(2, engine.getQuarterCleanupBatch(photos, 15, null).size)
        assertEquals(2, engine.getLargePhotoCleanupBatch(photos, 15).size)
    }

    @Test fun `strata cover the whole timeline even when pool barely exceeds batch`() {
        val photos = (0L..15L).map { photo(it, now - (1000 - it) * day) }
        repeat(20) {
            val ids = engine.getStratifiedRandomBatch(photos, 15, emptyMap()).map { it.id }
            assertEquals(15, ids.size)
            assertEquals(3, ids.count { it in 0L..2L })
            assertEquals(3, ids.count { it in 3L..5L })
            assertEquals(3, ids.count { it in 6L..8L })
            assertEquals(3, ids.count { it in 9L..11L })
            assertEquals(3, ids.count { it in 12L..15L })
        }
    }

    @Test fun `all pool and batch sizes return exactly min of unique candidates and requested size`() {
        val photos = (1L..100L).map { photo(it, now - it * day) }
        for (poolSize in 0..100) for (batchSize in 1..30) {
            val batch = engine.getStratifiedRandomBatch(photos.take(poolSize), batchSize, emptyMap())
            assertEquals("pool=$poolSize batch=$batchSize", minOf(poolSize, batchSize), batch.size)
            assertEquals(batch.size, batch.distinctBy { it.id }.size)
        }
    }

    @Test fun `album mode respects target cooldown and newest first including missing date taken`() {
        val photos = listOf(photo(1, now - 3 * day), photo(2, 0, now - day),
            photo(3, now, album = "Screenshots"), photo(4, now))
        assertEquals(listOf(2L, 1L), engine.getAlbumCleanupBatch(photos, 15, "Camera", reviews(mapOf(4L to now))).map { it.id })
    }

    @Test fun `quarter interval includes start but excludes next quarter midnight`() {
        val zone = ZoneId.systemDefault()
        val range = quarterRange(2025, 4, zone)
        val bucket = QuarterBucket(2025, 4, formatQuarterDisplayName(2025, 4), 2, range.startMillis, range.endMillis)
        val photos = listOf(photo(1, range.startMillis - 1), photo(2, range.startMillis), photo(3, range.endMillis - 1), photo(4, range.endMillis))
        assertEquals(listOf(3L, 2L), engine.getQuarterCleanupBatch(photos, 15, bucket).map { it.id })
        assertEquals(listOf(2L), engine.getQuarterCleanupBatch(photos, 15, bucket, reviews(mapOf(3L to now))).map { it.id })
    }

    @Test fun `large photo mode ranks bytes not dimensions across all albums and quarters`() {
        val photos = listOf(
            photo(5).copy(size = 0),
            photo(4).copy(size = 64, width = 10_000, height = 10_000),
            photo(3, album = "Downloads").copy(size = 20_000_000),
            photo(2, now - day).copy(size = 20_000_000),
            photo(1).copy(size = 3_000_000_000),
            photo(6).copy(size = -1)
        )
        val batch = runBlocking {
            engine.generateBatch(SamplingMode.LARGE_PHOTO_CLEANUP, photos, 5,
                targetAlbumBucket = "Camera", targetQuarterBucket = QuarterBucket(2026, 1, "2026 年第 1 季度（1–3 月）", 1, now, now + day))
        }
        assertEquals(listOf(1L, 2L, 3L, 4L), batch.map { it.id })
    }

    @Test fun `large photo batches honor configured counts and skip recently kept photos`() {
        val photos = (1L..37L).map { photo(it).copy(size = it * 1000) }
        for (batchSize in listOf(5, 10, 15, 20, 30)) {
            val first = engine.getLargePhotoCleanupBatch(photos, batchSize)
            assertEquals((37L downTo 38L - batchSize).toList(), first.map { it.id })

            val justKept = first.associate { it.id to now - day + 1 }
            val remaining = engine.getLargePhotoCleanupBatch(photos, batchSize, reviews(justKept))
            assertEquals(((37L - batchSize) downTo maxOf(1L, 38L - 2 * batchSize)).toList(), remaining.map { it.id })
        }
        assertTrue(engine.getLargePhotoCleanupBatch(photos, 5, reviews(photos.associate { it.id to now })).isEmpty())
        assertEquals(37L, engine.getLargePhotoCleanupBatch(photos, 5, reviews(mapOf(37L to now - day))).first().id)
    }

    @Test fun `anniversary selection crosses month and year boundaries`() {
        val photos = listOf(photo(1, time("2020-06-01")), photo(2, time("2024-12-30")), photo(3, time("2024-01-07")))
        assertEquals(setOf(2L, 3L), engine.getTimeCapsuleBatch(photos, 2).map { it.id }.toSet())
    }

    @Test fun `leap anniversary works in non leap years`() {
        val leapEngine = SamplingEngine({ time("2026-02-28") }, Random(1))
        val photos = listOf(photo(1, time("2020-01-01")), photo(2, time("2024-02-29")))
        assertEquals(2L, leapEngine.getTimeCapsuleBatch(photos, 1).single().id)
    }

    @Test fun `time capsule keeps historical cutoff and does not bypass cooldown`() {
        val photos = listOf(photo(1, now - 180 * day), photo(2, now - 179 * day), photo(3, now - 400 * day))
        assertEquals(listOf(1L), engine.getTimeCapsuleBatch(photos, 15, reviews(mapOf(3L to now))).map { it.id })
        assertTrue(engine.getTimeCapsuleBatch(photos, 15, reviews(mapOf(1L to now, 3L to now))).isEmpty())
    }

    @Test fun `original thirty day fallback is retained and excludes unknown timestamps`() {
        val photos = listOf(photo(1, now - 29 * day), photo(2, now - 30 * day), photo(3, now - 90 * day), photo(4, 0, 0))
        assertEquals(listOf(3L, 2L), engine.getTimeCapsuleBatch(photos, 15).map { it.id })
    }

    @Test fun `quarter buckets use real calendar boundaries including leap February`() {
        val photos = listOf(photo(1, time("2024-02-29")), photo(2, time("2024-04-01")), photo(3, time("2024-01-15")))
        val buckets = engine.extractQuarterBuckets(photos)
        assertEquals(listOf(2, 1), buckets.map { it.quarter })
        assertEquals(2, buckets[1].count)
        assertEquals(time("2024-01-01"), buckets[1].startMillis)
        assertEquals(time("2024-04-01"), buckets[1].endMillis)
    }

    @Test fun `adaptive tiered cooldown stretches by viewCount 24h 7d 30d 90d`() {
        assertEquals(day, SamplingEngine.cooldownWindowMs(0))
        assertEquals(day, SamplingEngine.cooldownWindowMs(1))
        assertEquals(7 * day, SamplingEngine.cooldownWindowMs(2))
        assertEquals(30 * day, SamplingEngine.cooldownWindowMs(3))
        assertEquals(90 * day, SamplingEngine.cooldownWindowMs(4))
        assertEquals(90 * day, SamplingEngine.cooldownWindowMs(9))

        val photos = (1L..4L).map { photo(it) }
        val viewCounts = mapOf(1L to 1, 2L to 2, 3L to 3, 4L to 4)
        // 经过 8 天后：viewCount=1 (24h) 与 viewCount=2 (7d) 解禁，viewCount=3 (30d) 与 4 (90d) 仍在冷却
        val history = photos.associate { it.id to (now - 8 * day) }
        val batch = engine.getStratifiedRandomBatch(photos, 15, reviews(history, viewCounts))
        assertEquals(setOf(1L, 2L), batch.map { it.id }.toSet())
    }

    @Test fun `unreviewed photos are prioritized over previously reviewed photos inside strata`() {
        val photos = (1L..50L).map { photo(it, now - (100 - it) * day) }
        // 1..15 为从未看过的新照片 (viewCount = 0)，16..50 为已过期冷却的旧看图 (viewCount = 1)
        val viewCounts = (16L..50L).associateWith { 1 }
        val expiredHistory = (16L..50L).associateWith { now - 10 * day }

        val batch = engine.getStratifiedRandomBatch(
            allPhotos = photos,
            batchSize = 15,
            reviewStates = reviews(expiredHistory, viewCounts)
        )
        // 第一个分层全部由未审阅照片构成，应完整入选 1..15 中相应比例且显著偏向未审阅项
        val unreviewedCount = batch.count { it.id in 1L..15L }
        assertTrue("Expected unreviewed photos to be prioritized, got $unreviewedCount", unreviewedCount >= 6)
    }

    @Test fun `junk value radar identifies old screenshots social cache and bursts`() {
        val oldShot = photo(1, now - 45 * day, album = "Screenshots").copy(displayName = "Screenshot_2025.png")
        val freshShot = photo(2, now - 2 * day, album = "Screenshots").copy(displayName = "Screenshot_new.png")
        val oldWechat = photo(3, now - 20 * day, album = "WeChat")
        val normalCam = photo(4, now - 120 * day, album = "Camera")

        assertTrue(engine.isJunkCandidate(oldShot, emptySet(), now))
        assertFalse(engine.isJunkCandidate(freshShot, emptySet(), now))
        assertTrue(engine.isJunkCandidate(oldWechat, emptySet(), now))
        assertFalse(engine.isJunkCandidate(normalCam, emptySet(), now))
        assertTrue(engine.isJunkCandidate(normalCam, setOf(4L), now))
    }

    @Test fun `partial sampling preserves quotas and unreviewed priority across pool types`() {
        val reviewStates = (1L..21L).associateWith { Review(now - 15 * day, 2) }
        val normal = (1L..35L).map { photo(it, now - (100 - it) * day) }
        val scenarios = listOf(
            normal.map { if (it.id % 2L == 0L) it else it.copy(bucketName = "Screenshots") },
            normal,
            normal.map { it.copy(bucketName = "Screenshots") }
        )
        for (photos in scenarios) {
            val batch = SamplingEngine({ now }, Random(23)).getStratifiedRandomBatch(photos, 13, reviewStates)
            val repeated = SamplingEngine({ now }, Random(23)).getStratifiedRandomBatch(photos, 13, reviewStates)
            assertEquals(batch, repeated)
            assertEquals(13, batch.map { it.id }.toSet().size)
            val ids = batch.map { it.id }
            assertTrue(ids.count { it > 21L } in 4..6)
            for (first in 1L..29L step 7) {
                assertTrue(ids.count { it in first until first + 7 } in 2..3)
            }
        }
    }

    @Test fun `burst shots and dHash similar pairs are grouped strictly adjacent in random walk`() {
        val base = now - 60 * day
        val burst1 = photo(10, base, album = "Camera")
        val burst2 = photo(11, base + 1_500L, album = "Camera")
        val burst3 = photo(12, base + 3_000L, album = "Camera")
        val simA = photo(20, now - 120 * day, album = "Travel")
        val simB = photo(21, now - 30 * day, album = "Travel")
        val others = (1L..8L).map { photo(it, now - (it * 15) * day, album = "Misc$it") }

        val pool = others + listOf(burst1, burst2, burst3, simA, simB)
        val dHashes = mapOf(
            20L to 0x0F0F_0F0F_0F0F_0F0FL,
            21L to 0x0F0F_0F0F_0F0F_0F0EL // 汉明距离 = 1 <= 8
        )

        repeat(10) {
            val batch = engine.getStratifiedRandomBatch(pool, 15, emptyMap(), dHashMap = dHashes)
            assertEquals(pool.size, batch.size)

            val bIdx = listOf(10L, 11L, 12L).map { id -> batch.indexOfFirst { it.id == id } }
            assertEquals("Burst shots must stay strictly consecutive & chronological: $bIdx",
                listOf(bIdx[0], bIdx[0] + 1, bIdx[0] + 2), bIdx)

            val sIdxA = batch.indexOfFirst { it.id == 20L }
            val sIdxB = batch.indexOfFirst { it.id == 21L }
            assertEquals("dHash similar pair must be strictly adjacent", 1, kotlin.math.abs(sIdxA - sIdxB))
        }
    }

    @Test fun unknownDatesDoNotCreateAnEpochQuarter() {
        val quarters = engine.extractQuarterBuckets(
            listOf(photo(1L, taken = 0L, modified = 0L), photo(2L, taken = 0L, modified = now))
        )
        assertEquals(1, quarters.size)
        assertEquals(2026, quarters.single().year)
        assertEquals(1, quarters.single().quarter)
        assertEquals(1, quarters.single().count)
    }

    @Test fun unreviewedPhotosWinOverReviewedAnniversaryPhotos() {
        val anniversary = photo(1L, time("2025-01-02"))
        val unreviewed = photo(2L, time("2025-05-01"))
        val history = reviews(mapOf(1L to now - 30 * day), mapOf(1L to 1))
        assertEquals(listOf(unreviewed), engine.getTimeCapsuleBatch(listOf(anniversary, unreviewed), 1, history))
    }

    @Test fun burstCompanionDoesNotReplaceAnUnreviewedPhoto() {
        val base = time("2024-01-01")
        val burstSeed = photo(1L, base)
        val reviewedCompanion = photo(2L, base + 1_000L)
        val independent = photo(3L, base + 15_000L, album = "Travel")
        val otherStrata = (4L..15L).map { photo(it, base + it * day) }
        val history = reviews(mapOf(2L to now - 30 * day), mapOf(2L to 2))
        val stratified = engine.getStratifiedRandomBatch(
            listOf(burstSeed, reviewedCompanion, independent) + otherStrata, 10, history
        )
        assertTrue(stratified.any { it.id == burstSeed.id })
        assertTrue(stratified.any { it.id == independent.id })
        assertFalse(stratified.any { it.id == reviewedCompanion.id })
    }
}
