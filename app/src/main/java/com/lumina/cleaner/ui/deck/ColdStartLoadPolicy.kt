package com.lumina.cleaner.ui.deck

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

internal object ColdStartLoadPolicy {
    /** 极速隐形门控窗口：低于该耗时直接暗房显影出图，不展示骨架占位 */
    const val SKELETON_REVEAL_DELAY_MS = 140L

    /** 玻璃骨架淡入 / 退隐与真实卡片暗房显影时长 */
    const val SKELETON_FADE_IN_MS = 180
    const val SKELETON_FADE_OUT_MS = 170
    const val DARKROOM_REVEAL_DURATION_MS = 230

    /** 暗房显影起始缩放与微幅上移（极克制、无弹跳、零布局跳变） */
    const val DARKROOM_REVEAL_INITIAL_SCALE = 0.976f
    const val DARKROOM_REVEAL_INITIAL_OFFSET_Y_DP = 6f

    /** 玻璃骨架表面柔和暗房光带扫掠周期 */
    const val SHIMMER_CYCLE_MS = 1550

    const val FRONT_REVEAL_TIMEOUT_MS = 1_800L

    enum class DecodeState { PENDING, READY, FAILED }

    /** Release the loading overlay at the deadline while retaining the same card request. */
    suspend fun awaitFrontDecode(
        states: Flow<DecodeState>,
        timeoutMs: Long = FRONT_REVEAL_TIMEOUT_MS
    ): DecodeState = withTimeoutOrNull(timeoutMs) {
        states.first { it != DecodeState.PENDING }
    } ?: DecodeState.PENDING

    /**
     * 判断当前加载是否允许走 Room 本地缓存秒起盘通道：
     * - 仅允许在冷启动首次建库（内存尚无图库快照且调用方允许快启）且 Room 已有活跃缓存时开启；
     * - 权限变化或用户点击「重新扫描」时强制走全量 MediaStore 实时扫描。
     */
    fun canUseCachedFastStart(
        allowCachedFastStart: Boolean,
        hasMemorySnapshot: Boolean,
        cachedActivePhotoCount: Int
    ): Boolean = allowCachedFastStart && !hasMemorySnapshot && cachedActivePhotoCount > 0

    /**
     * 判断 Room 快启结果是否需要无缝回退到全量 MediaStore 扫描：
     * - 缓存批次为空：可能是新拍了照片而旧照片全在冷却期，需要实时扫描发现新图；
     * - 首张照片解码失败：可能该照片在应用外已被删除或系统撤销了部分授权，必须实时扫库纠偏。
     */
    fun shouldFallbackToFullScan(
        batchSize: Int,
        frontState: DecodeState
    ): Boolean = batchSize <= 0 || frontState == DecodeState.FAILED

    /** 判断冷启快启在剔除已外删幽灵行后是否仍不足期望批次张数（不足则回退全库扫描确保满批） */
    fun isFastBatchStunted(
        verifiedCount: Int,
        requestedBatchSize: Int,
        sampledCount: Int
    ): Boolean = verifiedCount < minOf(requestedBatchSize, sampledCount)

    /** 判断冷启动耗时是否超过隐形门控阈值，应显示三层景深玻璃骨架 */
    fun shouldRevealSkeleton(isLoading: Boolean, elapsedLoadingMs: Long): Boolean =
        isLoading && elapsedLoadingMs >= SKELETON_REVEAL_DELAY_MS
}
