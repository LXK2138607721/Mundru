package com.lumina.cleaner.ui.deck

import android.content.Context
import android.os.Build
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import coil.Coil
import coil.request.CachePolicy
import com.lumina.cleaner.ActiveScreen
import com.lumina.cleaner.core.database.MotionHdrUpdate
import com.lumina.cleaner.core.database.PhotoDao
import com.lumina.cleaner.core.database.PhotoWriteQueue
import com.lumina.cleaner.core.model.PhotoItem
import com.lumina.cleaner.core.model.SamplingMode
import com.lumina.cleaner.core.util.MundruPerfTrace
import com.lumina.cleaner.domain.album.ColdStartDeckLoad
import com.lumina.cleaner.domain.album.LibrarySnapshot
import com.lumina.cleaner.domain.album.LibrarySyncRepository
import com.lumina.cleaner.domain.motion.MotionPhotoParser
import com.lumina.cleaner.domain.sampling.PerceptualHash
import com.lumina.cleaner.domain.sampling.SamplingEngine
import com.lumina.cleaner.domain.sampling.hasKnownFileSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * 后台空闲门控补齐与菜单大图预热控制器：
 * - 连滑、漩涡转场或切出主界面时自动退让，彻底消除 FUSE IO 与滑卡争抢；
 * - 统一管理实况/HDR 两阶段解析、时间邻居 dHash 计算与大图专清候选预热任务句柄。
 */
@Stable
internal class DeckEnrichmentController(
    private val context: Context,
    private val photoDaoProvider: () -> PhotoDao,
    private val photoWrites: PhotoWriteQueue,
    private val photoMutationEpoch: AtomicInteger,
    private val failedHashVersions: ConcurrentHashMap<Long, Long>,
    private val lastDeckInteractionMsRef: LongArray,
    private val isVortexActiveProvider: () -> Boolean,
    private val isMainScreenActiveProvider: () -> Boolean,
    private val currentFrontPhotoProvider: () -> PhotoItem?,
    private val onApplyPhotoMetadata: (PhotoItem) -> Unit
) {
    private val contentResolver get() = context.contentResolver

    var enrichBatchJob: Job? = null
        private set
    var dHashIndexJob: Job? = null
        private set
    var prewarmLargePhotoJob: Job? = null
        private set
    var prewarmLargePhotoIds by mutableStateOf<Set<Long>>(emptySet())
        private set

    fun cancelEnrichmentJobs() {
        enrichBatchJob?.cancel()
        enrichBatchJob = null
        dHashIndexJob?.cancel()
        dHashIndexJob = null
    }

    fun cancelMenuPrewarm() {
        prewarmLargePhotoJob?.cancel()
        prewarmLargePhotoJob = null
    }

    fun startMenuPrewarm(job: Job?) {
        prewarmLargePhotoJob?.cancel()
        prewarmLargePhotoJob = job
    }

    fun updatePrewarmLargePhotoIds(ids: Set<Long>) {
        prewarmLargePhotoIds = ids
    }

    // 空闲门控等待器：快速连滑、漩涡转场或切出主界面时自动退让，彻底消除后台 IO/LOS 分配与滑卡争抢
    suspend fun waitForDeckIdle(requiredIdleMs: Long) {
        while (true) {
            if (isVortexActiveProvider() || !isMainScreenActiveProvider()) {
                delay(180L)
                continue
            }
            val remain = DeckIdleWorkPolicy.remainingIdleDelayMs(
                nowElapsedMs = SystemClock.elapsedRealtime(),
                lastInteractionElapsedMs = lastDeckInteractionMsRef[0],
                requiredIdleMs = requiredIdleMs
            )
            if (remain <= 0L) return
            delay(remain.coerceAtMost(300L))
        }
    }

    // 后台空闲门控补齐实况/HDR 角标与 dHash：
    // 1. 连滑期间零 FUSE 扫描、零 512KB LOS 分配、零单条 SQLite 事务洪峰；
    // 2. 停留在单张照片 >=450ms 时优先补齐当前顶卡；停滑 >=1.4s 后复用单块 64KB 缓冲扫描余下照片并单事务批量落库；
    // 3. 停滑 >=2.8s 后温和计算最多 8 张时间邻居 dHash 并单事务批量落库。
    fun launchBackgroundEnrichment(
        scope: CoroutineScope,
        batch: List<PhotoItem>,
        activePhotos: List<PhotoItem>,
        dHashMap: Map<Long, Long>
    ) {
        val photoDao = photoDaoProvider()
        enrichBatchJob?.cancel()
        enrichBatchJob = scope.launch(Dispatchers.IO) {
            val scratch = MotionPhotoParser.allocateScratchBuffer()
            val parsedIds = HashSet<Long>(batch.size * 2)

            // 阶段 A：用户停留在当前首图 >=450ms 时优先识别当前顶卡角标（兼顾快滑零开销与慢看即时出标）
            waitForDeckIdle(DeckIdleWorkPolicy.FRONT_METADATA_IDLE_MS)
            if (!isActive) return@launch
            val currentFront = withContext(Dispatchers.Main) { currentFrontPhotoProvider() }
            if (currentFront != null && !currentFront.isLivePhoto && currentFront.motionVideoLength == 0L) {
                val mediaMeta = MotionPhotoParser.parse(
                    context = context,
                    uri = currentFront.uri,
                    displayName = currentFront.displayName,
                    scratchBuffer = scratch
                )
                parsedIds.add(currentFront.id)
                val finalLength = if (mediaMeta.isMotionPhoto) mediaMeta.videoLength else -1L
                val isHdr = mediaMeta.isHdr || currentFront.isHdr
                val frontPatch = MotionHdrUpdate(
                    id = currentFront.id,
                    isLivePhoto = mediaMeta.isMotionPhoto,
                    offset = mediaMeta.videoOffset,
                    length = finalLength,
                    isHdr = isHdr
                )
                photoMutationEpoch.incrementAndGet()
                photoWrites.enqueue { photoDao.updateMotionAndHdrBatch(listOf(frontPatch)) }
                if (mediaMeta.isMotionPhoto || isHdr) {
                    val enriched = currentFront.copy(
                        isLivePhoto = mediaMeta.isMotionPhoto,
                        motionVideoOffset = mediaMeta.videoOffset,
                        motionVideoLength = finalLength,
                        isHdr = isHdr
                    )
                    withContext(Dispatchers.Main) {
                        onApplyPhotoMetadata(enriched)
                    }
                }
            }

            // 阶段 B：仅在完全停止连续滑卡 >=1.4s 后，逐张温和补齐本批剩余未解析照片，单事务批量落库
            val pendingPatches = ArrayList<MotionHdrUpdate>(batch.size)
            val uiEnriched = ArrayList<PhotoItem>()
            try {
                for (photo in batch) {
                    if (!isActive) break
                    if (photo.id in parsedIds || photo.isLivePhoto || photo.motionVideoLength != 0L) continue
                    waitForDeckIdle(DeckIdleWorkPolicy.BATCH_METADATA_IDLE_MS)
                    if (!isActive) break

                    val mediaMeta = MotionPhotoParser.parse(
                        context = context,
                        uri = photo.uri,
                        displayName = photo.displayName,
                        scratchBuffer = scratch
                    )
                    val finalLength = if (mediaMeta.isMotionPhoto) mediaMeta.videoLength else -1L
                    val isHdr = mediaMeta.isHdr || photo.isHdr
                    pendingPatches.add(
                        MotionHdrUpdate(
                            id = photo.id,
                            isLivePhoto = mediaMeta.isMotionPhoto,
                            offset = mediaMeta.videoOffset,
                            length = finalLength,
                            isHdr = isHdr
                        )
                    )
                    if (mediaMeta.isMotionPhoto || isHdr) {
                        uiEnriched.add(
                            photo.copy(
                                isLivePhoto = mediaMeta.isMotionPhoto,
                                motionVideoOffset = mediaMeta.videoOffset,
                                motionVideoLength = finalLength,
                                isHdr = isHdr
                            )
                        )
                    }
                }
            } finally {
                if (pendingPatches.isNotEmpty()) {
                    val snapshot = ArrayList(pendingPatches)
                    photoMutationEpoch.incrementAndGet()
                    photoWrites.enqueue { photoDao.updateMotionAndHdrBatch(snapshot) }
                }
            }
            if (isActive && uiEnriched.isNotEmpty()) {
                withContext(Dispatchers.Main) {
                    for (item in uiEnriched) {
                        onApplyPhotoMetadata(item)
                    }
                }
            }
        }

        dHashIndexJob?.cancel()
        dHashIndexJob = scope.launch(Dispatchers.IO) {
            waitForDeckIdle(DeckIdleWorkPolicy.DHASH_INDEX_IDLE_MS)
            if (!isActive) return@launch
            val candidates = PerceptualHash.findTimeNeighborCandidates(
                photos = activePhotos,
                existingDHashes = dHashMap,
                maxCandidates = DeckIdleWorkPolicy.DHASH_MAX_PER_IDLE_BURST,
                skipIds = if (failedHashVersions.isEmpty()) emptySet() else {
                    activePhotos.mapNotNullTo(HashSet()) { photo ->
                        photo.id.takeIf { failedHashVersions[it] == photo.dateModified }
                    }
                }
            )
            if (candidates.isEmpty()) return@launch
            val computed = ArrayList<Pair<Long, Long>>(candidates.size)
            try {
                for (candidate in candidates) {
                    if (!isActive) break
                    waitForDeckIdle(DeckIdleWorkPolicy.DHASH_INDEX_IDLE_MS)
                    if (!isActive) break
                    val hash = PerceptualHash.computeFromUri(contentResolver, candidate.uri)
                    if (hash != null) {
                        computed.add(candidate.id to hash)
                        failedHashVersions.remove(candidate.id)
                    } else {
                        failedHashVersions[candidate.id] = candidate.dateModified
                    }
                    delay(DeckIdleWorkPolicy.DHASH_STEP_PAUSE_MS)
                }
            } finally {
                if (computed.isNotEmpty()) {
                    val snapshot = ArrayList(computed)
                    photoMutationEpoch.incrementAndGet()
                    photoWrites.enqueue { photoDao.updateDHashBatch(snapshot) }
                }
            }
        }
    }
}

/**
 * 牌堆后台预热特效组（Shader 预热、模式菜单大图预热、滚动前瞻单并发预解码、重型 PNG 磁盘缩略缓存）。
 */
@Composable
internal fun DeckBackgroundPrewarmEffects(
    context: Context,
    coroutineScope: CoroutineScope,
    isLoading: Boolean,
    showModeSelector: Boolean,
    currentLibrarySnapshot: LibrarySnapshot?,
    allLibraryPhotos: List<PhotoItem>,
    currentMode: SamplingMode,
    activeScreen: ActiveScreen,
    sessionState: DeckSessionState,
    coldStartDeckLoad: ColdStartDeckLoad?,
    isVortexActiveProvider: () -> Boolean,
    deckImageWidthPx: Int,
    inventoryRevision: Int,
    hasPermission: Boolean,
    libraryRepository: LibrarySyncRepository,
    samplingEngine: SamplingEngine,
    deckFastThumbCache: DeckFastThumbCache,
    enrichmentController: DeckEnrichmentController
) {
    // 每进程冷启首屏落地后静默预热一次景深模糊与 AGSL 漩涡着色器管线（绝不抢占冷启前 100ms 首图解码）
    LaunchedEffect(isLoading) {
        if (!isLoading) {
            val app = context.applicationContext
            val density = context.resources.displayMetrics.density
            withContext(Dispatchers.Default) {
                delay(140L)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    DeckShaderWarmup.prepare(app, density) { isActive }
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    DeckShaderWarmup.prepareVortexShader(app)
                }
            }
        }
    }

    // 展开模式菜单期间（手指正瞄准「大图专清」的 ~300-600ms 黄金窗口），静默串联预解码前 3 张最大体积未冷却照片进显存，
    // 确保冷启动切入「大图专清」时第 1 张清晰画面与第 2、3 张模糊景深卡同屏秒出、零黑卡过渡。
    LaunchedEffect(showModeSelector, currentLibrarySnapshot, currentMode, deckImageWidthPx) {
        enrichmentController.cancelMenuPrewarm()
        val snapshot = currentLibrarySnapshot ?: return@LaunchedEffect
        if (!showModeSelector || currentMode == SamplingMode.LARGE_PHOTO_CLEANUP || snapshot.photos.isEmpty()) return@LaunchedEffect
        val imageLoader = Coil.imageLoader(context)
        val job = coroutineScope.launch(Dispatchers.IO) {
            val states = libraryRepository.loadVisiblePhotoStates(snapshot.ids)
            val activePhotos = snapshot.activePhotos(states)
            val topCandidates = samplingEngine.generateBatch(
                mode = SamplingMode.LARGE_PHOTO_CLEANUP,
                allPhotos = activePhotos,
                batchSize = DeckIdleWorkPolicy.MENU_LARGE_PREWARM_COUNT,
                reviewStates = states
            )
            if (topCandidates.isEmpty()) return@launch
            val stillVisible = withContext(Dispatchers.Main) {
                if (!hasPermission || snapshot.revision != inventoryRevision) return@withContext false
                enrichmentController.updatePrewarmLargePhotoIds(topCandidates.mapTo(HashSet(topCandidates.size)) { it.id })
                true
            }
            if (!stillVisible) return@launch
            // 先并行为第 1、2 张大卡解码（精准契合 2 路解码池），再顺手预热第 3 张
            val firstTwo = topCandidates.take(2).filter { candidate ->
                val key = coil.memory.MemoryCache.Key(deckCardMemoryCacheKey(candidate, deckImageWidthPx))
                candidate.id !in coldStartDeckLoad?.prewarmingIds.orEmpty() && imageLoader.memoryCache?.get(key) == null
            }
            if (firstTwo.isNotEmpty()) {
                coroutineScope {
                    firstTwo.forEach { candidate ->
                        launch(Dispatchers.IO) {
                            imageLoader.execute(
                                buildDeckCardImageRequest(context, candidate, deckImageWidthPx, "large-menu")
                            )
                        }
                    }
                }
            }
            val third = topCandidates.getOrNull(2)
            if (isActive && third != null && third.id !in coldStartDeckLoad?.prewarmingIds.orEmpty()) {
                val key = coil.memory.MemoryCache.Key(deckCardMemoryCacheKey(third, deckImageWidthPx))
                if (imageLoader.memoryCache?.get(key) == null) {
                    imageLoader.execute(
                        buildDeckCardImageRequest(context, third, deckImageWidthPx, "large-menu")
                    )
                }
            }
        }
        enrichmentController.startMenuPrewarm(job)
    }

    // 滚动前瞻单并发预解码（按批次常驻 + snapshotFlow.conflate）：
    // 绝不因 currentIndex 前进而中途打断正在进行的 BitmapFactory.decodeStream（彻底杜绝 InterruptedIOException 与重复解码），
    // 每次顺滑解完当前前瞻图入显存后再自动取最新索引推进，覆盖整批第 2~15 张零卡顿。
    val lookaheadBatchHeadId = sessionState.visibleDeck.firstOrNull()?.id
    LaunchedEffect(lookaheadBatchHeadId, isLoading, activeScreen, deckImageWidthPx) {
        if (isLoading || activeScreen != ActiveScreen.MAIN || lookaheadBatchHeadId == null) {
            return@LaunchedEffect
        }
        val imageLoader = Coil.imageLoader(context)
        snapshotFlow {
            if (isVortexActiveProvider() || sessionState.isBatchComplete) -1 else sessionState.currentIndex
        }
            .distinctUntilChanged()
            .conflate()
            .collect { idx ->
                if (idx < 0) return@collect
                val deck = sessionState.visibleDeck
                val targetIndices = DeckIdleWorkPolicy.selectLookaheadIndices(
                    deckSize = deck.size,
                    currentIndex = idx,
                    isCachedAt = { i ->
                        // 仅跳过仍在占位期且正由冷启卡堆自行挂载解码的卡片，首 3 张解完后立即恢复全批前瞻预解码
                        val mountedInStartupDeck = deck[i].id in coldStartDeckLoad?.placeholderIds.orEmpty()
                        val key = coil.memory.MemoryCache.Key(
                            deckCardMemoryCacheKey(deck[i], deckImageWidthPx)
                        )
                        mountedInStartupDeck || imageLoader.memoryCache?.get(key) != null
                    }
                )
                if (targetIndices.isEmpty()) return@collect
                withContext(Dispatchers.IO) {
                    for (i in targetIndices) {
                        if (!isActive) break
                        val photo = deck[i]
                        val key = coil.memory.MemoryCache.Key(
                            deckCardMemoryCacheKey(photo, deckImageWidthPx)
                        )
                        if (imageLoader.memoryCache?.get(key) == null) {
                            imageLoader.execute(
                                buildDeckCardImageRequest(context, photo, deckImageWidthPx, "deck-lookahead")
                            )
                        }
                    }
                }
            }
    }

    // 首屏静置后温和单纤程预热「大图专清」重型 PNG 进私有缩略缓存，
    // 严格受空闲门控约束：一旦用户开始快速连滑立即退让，绝不与滑卡争抢 CPU / IO。
    LaunchedEffect(allLibraryPhotos, isLoading, deckImageWidthPx) {
        if (isLoading || allLibraryPhotos.isEmpty()) return@LaunchedEffect
        delay(900L)
        val imageLoader = Coil.imageLoader(context)
        withContext(Dispatchers.IO) {
            val topHeavy = allLibraryPhotos
                .asSequence()
                .filter { it.hasKnownFileSize && it.size >= 2_500_000L && it.displayName.endsWith(".png", ignoreCase = true) }
                .sortedByDescending { it.size }
                .take(15)
                .toList()
            for (photo in topHeavy) {
                if (!isActive) break
                enrichmentController.waitForDeckIdle(DeckIdleWorkPolicy.HEAVY_PNG_PREWARM_IDLE_MS)
                if (!isActive) break
                if (isVortexActiveProvider()) continue
                if (photo.id in coldStartDeckLoad?.prewarmingIds.orEmpty()) continue
                val spec = deckCardImageSpec(photo, deckImageWidthPx)
                if (!spec.useFastThumb || deckFastThumbCache.isUnencodable(spec.cacheKey) ||
                    hasFastThumbOnDisk(context, photo, deckImageWidthPx)
                ) continue
                val request = buildDeckCardImageRequest(context, photo, deckImageWidthPx, "png-disk")
                    .newBuilder()
                    .memoryCachePolicy(CachePolicy.DISABLED)
                    .allowHardware(false)
                    .build()
                MundruPerfTrace.asyncSection("Mundru:png-disk-prewarm") {
                    // The disk writer can still be compressing this bitmap after execute returns.
                    imageLoader.execute(request)
                }
                delay(80L)
            }
        }
    }
}
