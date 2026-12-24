package com.lumina.cleaner.domain.sampling

import android.net.Uri
import com.lumina.cleaner.core.model.PhotoItem
import com.lumina.cleaner.core.model.PhotoReviewState
import com.lumina.cleaner.core.model.SamplingMode
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors

class QuarterBucketsTest {

    private val sgZone = ZoneId.of("Asia/Singapore")
    private val nyZone = ZoneId.of("America/New_York")
    private val utcZone = ZoneId.of("UTC")
    private val testUri = mock(Uri::class.java)

    private fun photo(id: Long, taken: Long, modified: Long = taken) = PhotoItem(
        id = id,
        uri = testUri,
        displayName = "p_$id.png",
        dateModified = modified,
        dateTaken = taken,
        size = 1024L,
        width = 1000,
        height = 1000,
        bucketName = "Test"
    )

    private fun review(lastViewedAt: Long, viewCount: Int = 1) = object : PhotoReviewState {
        override val lastViewedAt: Long = lastViewedAt
        override val viewCount: Int = viewCount
    }

    @Test
    fun quarterRangeUsesExactHalfOpenBoundariesAcrossLeapYearAndNewYear() {
        val q1Leap = quarterRange(2024, 1, utcZone)
        assertEquals(LocalDate.of(2024, 1, 1).atStartOfDay(utcZone).toInstant().toEpochMilli(), q1Leap.startMillis)
        assertEquals(LocalDate.of(2024, 4, 1).atStartOfDay(utcZone).toInstant().toEpochMilli(), q1Leap.endMillis)
        val leapDayMs = LocalDate.of(2024, 2, 29).atStartOfDay(utcZone).toInstant().toEpochMilli()
        val leapQ1Bucket = extractQuarterBuckets(listOf(photo(1, leapDayMs)), utcZone).single()
        assertEquals(2024, leapQ1Bucket.year)
        assertEquals(1, leapQ1Bucket.quarter)
        assertEquals("2024 年第 1 季度（1–3 月）", leapQ1Bucket.displayName)
        assertEquals("2024 Q1", leapQ1Bucket.compactLabel)
        assertFalse(leapQ1Bucket.containsTime(q1Leap.startMillis - 1L))
        assertTrue(leapQ1Bucket.containsTime(q1Leap.startMillis))
        assertTrue(leapQ1Bucket.containsTime(q1Leap.endMillis - 1L))
        assertFalse(leapQ1Bucket.containsTime(q1Leap.endMillis))

        val q4 = quarterRange(2025, 4, utcZone)
        assertEquals(LocalDate.of(2025, 10, 1).atStartOfDay(utcZone).toInstant().toEpochMilli(), q4.startMillis)
        assertEquals(LocalDate.of(2026, 1, 1).atStartOfDay(utcZone).toInstant().toEpochMilli(), q4.endMillis)
    }

    @Test
    fun sameInstantFallsIntoDifferentQuartersAndYearsAcrossTimeZones() {
        // 2025-12-31T20:00:00Z -> UTC: 2025 Q4, New York (-5): 2025 Q4, Singapore (+8): 2026 Q1
        val instantMs = Instant.parse("2025-12-31T20:00:00Z").toEpochMilli()
        val p = listOf(photo(1L, instantMs))

        val sgBucket = extractQuarterBuckets(p, sgZone).single()
        val nyBucket = extractQuarterBuckets(p, nyZone).single()
        val utcBucket = extractQuarterBuckets(p, utcZone).single()

        assertEquals(2026 to 1, sgBucket.year to sgBucket.quarter)
        assertEquals(2025 to 4, nyBucket.year to nyBucket.quarter)
        assertEquals(2025 to 4, utcBucket.year to utcBucket.quarter)

        // 时区切换重算：2026 Q1 在纽约时区不再包含该时间戳
        val recomputedForNy = sgBucket.recomputeForZone(nyZone)
        assertFalse(recomputedForNy.containsTime(instantMs))
        assertEquals(quarterRange(2026, 1, nyZone).startMillis, recomputedForNy.startMillis)
        assertEquals(quarterRange(2026, 1, nyZone).endMillis, recomputedForNy.endMillis)

        // 连续两次跨时区切换（SG -> NY -> UTC -> SG）回切原时区后边界与归属严格还原
        val roundTrip = recomputedForNy.recomputeForZone(utcZone).recomputeForZone(sgZone)
        assertEquals(sgBucket.startMillis, roundTrip.startMillis)
        assertEquals(sgBucket.endMillis, roundTrip.endMillis)
        assertTrue(roundTrip.containsTime(instantMs))
    }

    @Test
    fun bucketsSortDescendingHideEmptyAndIgnoreInvalidTimestamps() {
        val tQ1 = Instant.parse("2025-02-15T12:00:00Z").toEpochMilli()
        val tQ4 = Instant.parse("2025-11-20T12:00:00Z").toEpochMilli()
        val fallbackModified = Instant.parse("2026-04-01T00:00:00Z").toEpochMilli()
        val photos = listOf(
            photo(1L, 0L, 0L),
            photo(2L, -5L, 0L),
            photo(3L, tQ1),
            photo(4L, tQ4),
            photo(5L, 0L, fallbackModified)
        )
        val buckets = extractQuarterBuckets(photos, utcZone)
        assertEquals(listOf("2026 Q2", "2025 Q4", "2025 Q1"), buckets.map { it.compactLabel })
        assertEquals(3, buckets.sumOf { it.count })
    }

    @Test
    fun generateBatchRejectsNullQuarterWhileInternalHelperKeepsCompatibility() = runBlocking {
        val now = Instant.parse("2026-02-10T00:00:00Z").toEpochMilli()
        val engine = SamplingEngine({ now })
        val photos = listOf(photo(1L, now), photo(2L, now - 1000L))
        assertTrue(
            engine.generateBatch(
                mode = SamplingMode.QUARTER_CLEANUP,
                allPhotos = photos,
                batchSize = 15,
                targetQuarterBucket = null
            ).isEmpty()
        )
        assertEquals(2, engine.getQuarterCleanupBatch(photos, 15, null).size)
    }

    @Test
    fun quarterBatchOrdersDescendingByTimeThenIdAndRespectsCooldown() {
        val now = Instant.parse("2026-05-01T00:00:00Z").toEpochMilli()
        val engine = SamplingEngine({ now })
        val q1 = extractQuarterBuckets(listOf(photo(1L, Instant.parse("2026-01-10T00:00:00Z").toEpochMilli())), utcZone).single()
        val sameTime = Instant.parse("2026-02-10T00:00:00Z").toEpochMilli()
        val older = Instant.parse("2026-01-05T00:00:00Z").toEpochMilli()
        val photos = listOf(
            photo(10L, sameTime),
            photo(2L, sameTime),
            photo(3L, older),
            photo(4L, q1.endMillis) // 下季度首毫秒，必须排除
        )
        assertEquals(listOf(2L, 10L, 3L), engine.getQuarterCleanupBatch(photos, 15, q1).map { it.id })
        assertEquals(listOf(2L, 10L), engine.getQuarterCleanupBatch(photos, 2, q1).map { it.id })

        val allCooling = mapOf(
            2L to review(now),
            10L to review(now),
            3L to review(now)
        )
        assertTrue(engine.getQuarterCleanupBatch(photos, 15, q1, allCooling).isEmpty())
    }

    @Test
    fun aggregatesTenThousandPhotosOnWorkerThreadWithExactConservation() = runBlocking {
        val baseMs = Instant.parse("2024-01-01T00:00:00Z").toEpochMilli()
        val dayMs = 86_400_000L
        val photos = (1L..10_000L).map { idx ->
            photo(idx, baseMs + (idx % 900L) * dayMs)
        }
        val callerThread = Thread.currentThread().name
        val exec = Executors.newSingleThreadExecutor { r -> Thread(r, "quarter-agg-worker") }
        try {
            val worker = exec.asCoroutineDispatcher()
            val (threadName, buckets) = withContext(worker) {
                Thread.currentThread().name to extractQuarterBuckets(photos, utcZone)
            }
            assertTrue(threadName.startsWith("quarter-agg-worker"))
            assertFalse(threadName == callerThread)
            assertEquals(10_000, buckets.sumOf { it.count })
            assertEquals(buckets.size, buckets.distinctBy { it.year * 10 + it.quarter }.size)
        } finally {
            exec.shutdown()
        }
    }
}
