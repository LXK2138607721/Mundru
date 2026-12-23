package com.lumina.cleaner.domain.sampling

import com.lumina.cleaner.core.model.PhotoItem
import com.lumina.cleaner.core.model.QuarterBucket
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * 自然季度的严格半开毫秒区间 `[startMillis, endMillis)`。
 * `endMillis` 始终为下一季度首日零点的精确毫秒值，绝不使用固定 90 天或 `23:59:59`。
 */
data class QuarterRange(
    val startMillis: Long,
    val endMillis: Long
)

/**
 * 计算指定年份与自然季度在 [zone] 时区下的半开毫秒区间 `[startMillis, endMillis)`。
 */
fun quarterRange(
    year: Int,
    quarter: Int,
    zone: ZoneId = ZoneId.systemDefault()
): QuarterRange {
    require(quarter in 1..4) { "Quarter must be in 1..4, got $quarter" }
    val firstMonth = 3 * (quarter - 1) + 1
    val firstDay = LocalDate.of(year, firstMonth, 1)
    val startMillis = firstDay.atStartOfDay(zone).toInstant().toEpochMilli()
    val endMillis = firstDay.plusMonths(3).atStartOfDay(zone).toInstant().toEpochMilli()
    return QuarterRange(startMillis = startMillis, endMillis = endMillis)
}

internal fun PhotoItem.effectiveTimestampMillis(): Long =
    dateTaken.takeIf { it > 0L } ?: dateModified

fun QuarterBucket.containsTime(timeMs: Long): Boolean =
    timeMs >= startMillis && timeMs < endMillis

fun QuarterBucket.recomputeForZone(zone: ZoneId): QuarterBucket {
    val range = quarterRange(year, quarter, zone)
    return copy(
        displayName = formatQuarterDisplayName(year, quarter),
        startMillis = range.startMillis,
        endMillis = range.endMillis
    )
}

fun formatQuarterDisplayName(year: Int, quarter: Int): String {
    val firstMonth = 3 * (quarter - 1) + 1
    return "$year 年第 $quarter 季度（$firstMonth–${firstMonth + 2} 月）"
}

fun formatQuarterCompactLabel(year: Int, quarter: Int): String = "$year Q$quarter"

/**
 * 在单一解析的 [zone] 时区下按自然季度聚合有效照片。
 * - 忽略 `effectiveTimestampMillis() <= 0L` 的无效时间戳；
 * - 不输出空季度；
 * - 按季度起点倒序排列（最新季度在前）。
 */
fun extractQuarterBuckets(
    photos: List<PhotoItem>,
    zone: ZoneId = ZoneId.systemDefault()
): List<QuarterBucket> {
    if (photos.isEmpty()) return emptyList()
    val counts = HashMap<Int, Int>(24)
    for (photo in photos) {
        val time = photo.effectiveTimestampMillis()
        if (time <= 0L) continue
        val date = Instant.ofEpochMilli(time).atZone(zone).toLocalDate()
        val quarter = (date.monthValue - 1) / 3 + 1
        val key = date.year * 10 + quarter
        counts[key] = (counts[key] ?: 0) + 1
    }
    return counts.entries.map { (key, count) ->
        val year = key / 10
        val quarter = key % 10
        val range = quarterRange(year, quarter, zone)
        QuarterBucket(
            year = year,
            quarter = quarter,
            displayName = formatQuarterDisplayName(year, quarter),
            count = count,
            startMillis = range.startMillis,
            endMillis = range.endMillis
        )
    }.sortedByDescending { it.startMillis }
}
