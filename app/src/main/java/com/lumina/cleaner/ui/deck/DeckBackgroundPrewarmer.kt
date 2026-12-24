package com.lumina.cleaner.ui.deck

import android.content.Context
import android.graphics.drawable.BitmapDrawable
import coil.request.SuccessResult
import android.os.Build
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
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
import com.lumina.cleaner.ui.glass.DeckRenderPolicy
import com.lumina.cleaner.ui.glass.MotionStyle
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull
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
    private val onApplyPhotoMetadata: (PhotoItem) -> Unit,
    private val onDHashesCommitted: (Map<Long, Long>) -> Unit = {},
    private val dHashComputer: (PhotoItem) -> Long? = { photo ->
        PerceptualHash.computeFromUri(context.contentResolver, photo.uri)
    },
    private val nowElapsedMsProvider: () -> Long = { SystemClock.elapsedRealtime() },
    private val hashStepPauseMs: Long = DeckIdleWorkPolicy.DHASH_STEP_PAUSE_MS,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main
) {
    private val contentResolver get() = context.contentResolver
    // 会话内已确认落库的 dHash 版本缓存（photoId -> (dateModified, dHash)），避免切回常规模式对未变更照片重复计算与写库
    private val persistedDHashVersions = ConcurrentHashMap<Long, Pair<Long, Long>>()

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
                nowElapsedMs = nowElapsedMsProvider(),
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
        dHashMap: Map<Long, Long>,
        allowBatchScan: Boolean = true
    ) {
        val photoDao = photoDaoProvider()
        enrichBatchJob?.cancel()
        dHashIndexJob?.cancel()
        enrichBatchJob = scope.launch(Dispatchers.IO) {
            val scratch = MotionPhotoParser.allocateScratchBuffer()
            val parsedIds = HashSet<Long>(batch.size * 2)

            // 阶段 A：用户停留在当前首图 >=450ms 时优先识别当前顶卡角标（低功耗仍保留前卡必要识别）
            waitForDeckIdle(DeckIdleWorkPolicy.FRONT_METADATA_IDLE_MS)
            if (!isActive) return@launch
            val currentFront = withContext(mainDispatcher) { currentFrontPhotoProvider() }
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
                    withContext(mainDispatcher) {
                        onApplyPhotoMetadata(enriched)
                    }
                }
            }

            if (!allowBatchScan) return@launch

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
                withContext(mainDispatcher) {
                    for (item in uiEnriched) {
                        onApplyPhotoMetadata(item)
                    }
                }
            }
        }

        if (!allowBatchScan) {
            dHashIndexJob = null
            return
        }
        dHashIndexJob?.cancel()
        dHashIndexJob = scope.launch(Dispatchers.IO) {
            waitForDeckIdle(DeckIdleWorkPolicy.DHASH_INDEX_IDLE_MS)
            if (!isActive) return@launch
            val resolvedDHashes = if (dHashMap.isNotEmpty() || persistedDHashVersions.isNotEmpty() || activePhotos.isEmpty()) {
                mergeKnownDHashes(activePhotos, dHashMap, persistedDHashVersions)
            } else {
                val loaded = HashMap<Long, Long>()
                for (row in photoDao.getActivePhotoStates()) {
                    row.dHash?.let { loaded[row.id] = it }
                }
                loaded
            }
            val initialCandidates = PerceptualHash.findTimeNeighborCandidates(
                photos = activePhotos,
                existingDHashes = resolvedDHashes,
                maxCandidates = DeckIdleWorkPolicy.DHASH_MAX_PER_IDLE_BURST,
                skipIds = if (failedHashVersions.isEmpty()) emptySet() else {
                    activePhotos.mapNotNullTo(HashSet()) { photo ->
                        photo.id.takeIf { failedHashVersions[it] == photo.dateModified }
                    }
                }
            )
            if (initialCandidates.isEmpty()) return@launch
            // 等待前置排队写库完成后，仅对本次 <=8 个候选 ID 做小范围主键核验，绝不读全库，也绝不对已入库照片重算重写
            photoWrites.awaitPendingWrites()
            if (!isActive) return@launch
            val dbExistingRows = photoDao.getDHashesByIds(initialCandidates.map { it.id })
            val dbExistingMap = HashMap<Long, Long>(dbExistingRows.size * 2)
            if (dbExistingRows.isNotEmpty()) {
                val candidateVersionById = HashMap<Long, Long>(initialCandidates.size * 2)
                for (candidate in initialCandidates) {
                    candidateVersionById[candidate.id] = candidate.dateModified
                }
                for (row in dbExistingRows) {
                    dbExistingMap[row.id] = row.dHash
                    candidateVersionById[row.id]?.let { modified ->
                        persistedDHashVersions[row.id] = modified to row.dHash
                    }
                }
                onDHashesCommitted(dbExistingMap)
            }
            val candidates = if (dbExistingMap.isEmpty()) {
                initialCandidates
            } else {
                initialCandidates.filter { it.id !in dbExistingMap }
            }
            if (candidates.isEmpty()) return@launch

            val computed = ArrayList<Triple<Long, Long, Long>>(candidates.size)
            try {
                for (candidate in candidates) {
                    if (!isActive) break
                    waitForDeckIdle(DeckIdleWorkPolicy.DHASH_INDEX_IDLE_MS)
                    if (!isActive) break
                    val hash = dHashComputer(candidate)
                    if (hash != null) {
                        computed.add(Triple(candidate.id, candidate.dateModified, hash))
                        failedHashVersions.remove(candidate.id)
                    } else {
                        failedHashVersions[candidate.id] = candidate.dateModified
                    }
                    if (hashStepPauseMs > 0L) delay(hashStepPauseMs)
                }
            } finally {
                if (computed.isNotEmpty()) {
                    val entries = ArrayList(computed)
                    val snapshot = entries.map { it.first to it.third }
                    photoMutationEpoch.incrementAndGet()
                    photoWrites.enqueue {
                        photoDao.updateDHashBatch(snapshot)
                        val committedMap = HashMap<Long, Long>(entries.size * 2)
                        for ((id, modified, hash) in entries) {
                            persistedDHashVersions[id] = modified to hash
                            committedMap[id] = hash
                        }
                        onDHashesCommitted(committedMap)
                    }
                }
            }
        }
    }
}

internal fun mergeKnownDHashes(
    activePhotos: List<PhotoItem>,
    callerDHashMap: Map<Long, Long>,
    persistedVersions: Map<Long, Pair<Long, Long>>
): Map<Long, Long> {
    if (persistedVersions.isEmpty()) return callerDHashMap
    val merged = HashMap<Long, Long>((callerDHashMap.size + persistedVersions.size).coerceAtLeast(16))
    merged.putAll(callerDHashMap)
    for (photo in activePhotos) {
        val cached = persistedVersions[photo.id] ?: continue
        if (cached.first == photo.dateModified) {
            merged[photo.id] = cached.second
        }
    }
    return merged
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
    enrichmentController: DeckEnrichmentController,
    renderPolicy: DeckRenderPolicy
) {
    // 每进程冷启首屏落地后静默预热一次景深模糊与 AGSL 漩涡着色器管线（绝不抢占冷启前 100ms 首图解码）
    LaunchedEffect(isLoading, renderPolicy.allowDepthBlur, renderPolicy.allowVortexShader) {
        if (!isLoading && (renderPolicy.allowDepthBlur || renderPolicy.allowVortexShader)) {
            val app = context.applicationContext
            val density = context.resources.displayMetrics.density
            withContext(Dispatchers.Default) {
                delay(140L)
                if (renderPolicy.allowDepthBlur && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    DeckShaderWarmup.prepare(app, density) { isActive }
                }
                if (renderPolicy.allowVortexShader && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    DeckShaderWarmup.prepareVortexShader(app)
                }
            }
        }
    }

    // 展开模式菜单期间（手指正瞄准「大图专清」的 ~300-600ms 黄金窗口），静默串联预解码前 3 张最大体积未冷却照片进显存，
    // 确保冷启动切入「大图专清」时第 1 张清晰画面与第 2、3 张模糊景深卡同屏秒出、零黑卡过渡。
    LaunchedEffect(showModeSelector, currentLibrarySnapshot, currentMode, deckImageWidthPx, renderPolicy.style) {
        enrichmentController.cancelMenuPrewarm()
        if (renderPolicy.style == MotionStyle.SIMPLE) return@LaunchedEffect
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

    // Finish the active decode, then use the latest deck even when removing
    // a card left the index unchanged.
    val latestSession by rememberUpdatedState(sessionState)
    val latestVortex by rememberUpdatedState(isVortexActiveProvider)
    // Trashing the first card changes the head ID, not the lifetime of the worker.
    val lookaheadEnabled = renderPolicy.style != MotionStyle.SIMPLE &&
        sessionState.canRunLookahead(isLoading, activeScreen)
    LaunchedEffect(lookaheadEnabled, deckImageWidthPx) {
        if (!lookaheadEnabled) return@LaunchedEffect
        val imageLoader = Coil.imageLoader(context)
        deckLookaheadSessions({ latestSession }, { latestVortex() })
            .collect { session ->
                if (session == null) return@collect
                val idx = session.currentIndex
                val deck = session.visibleDeck
                val targetIndices = unmountedLookaheadIndices(deck.size, idx) { i ->
                    val key = coil.memory.MemoryCache.Key(deckCardMemoryCacheKey(deck[i], deckImageWidthPx))
                    imageLoader.memoryCache?.get(key) != null
                }
                if (targetIndices.isEmpty()) return@collect
                withContext(Dispatchers.IO) {
                    for (i in targetIndices) {
                        if (!isActive) break
                        val photo = deck[i]
                        val key = coil.memory.MemoryCache.Key(
                            deckCardMemoryCacheKey(photo, deckImageWidthPx)
                        )
                        if (imageLoader.memoryCache?.get(key) == null) {
                            val result = imageLoader.execute(
                                buildDeckCardImageRequest(context, photo, deckImageWidthPx, "deck-lookahead")
                            )
                            prepareDeckTexture(photo, result as? SuccessResult)
                        }
                    }
                }
            }
    }

    // 首屏静置后温和单纤程预热「大图专清」重型 PNG 进私有缩略缓存，
    // 严格受空闲门控约束：一旦用户开始快速连滑立即退让，绝不与滑卡争抢 CPU / IO。
    LaunchedEffect(allLibraryPhotos, isLoading, deckImageWidthPx, renderPolicy.style) {
        if (renderPolicy.style == MotionStyle.SIMPLE || isLoading || allLibraryPhotos.isEmpty()) return@LaunchedEffect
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

/** Reserve the first decode slot for the opening photo before warming the rear cards. */
internal suspend fun warmColdStartCards(
    context: Context,
    batch: List<PhotoItem>,
    widthPx: Int,
    isCurrent: () -> Boolean,
    warmCardCount: Int = 3,
    onFrontReady: () -> Unit
) = coroutineScope {
    val loader = Coil.imageLoader(context)
    val front = batch.first()
    withTimeoutOrNull(180L) {
        val result = loader.execute(buildDeckCardImageRequest(context, front, widthPx, "cold-start-front"))
        prepareDeckTexture(front, result as? SuccessResult)
    }
    if (isCurrent()) onFrontReady()
    val rearCount = (warmCardCount - 1).coerceAtLeast(0)
    for (photo in batch.drop(1).take(rearCount)) {
        if (!isCurrent()) break
        launch {
            if (isCurrent()) {
                val result = loader.execute(buildDeckCardImageRequest(context, photo, widthPx, "cold-start-rear"))
                prepareDeckTexture(photo, result as? SuccessResult)
            }
        }
    }
}

private fun prepareDeckTexture(photo: PhotoItem, result: SuccessResult?) {
    if (!photo.isHdr && !photo.isLivePhoto && !photo.displayName.endsWith(".gif", ignoreCase = true)) {
        (result?.drawable as? BitmapDrawable)?.bitmap?.prepareToDraw()
    }
}

internal fun DeckSessionState.canRunLookahead(isLoading: Boolean, screen: ActiveScreen): Boolean =
    !isLoading && screen == ActiveScreen.MAIN && currentPhoto != null

internal fun deckLookaheadSessions(
    current: () -> DeckSessionState,
    vortexActive: () -> Boolean
) = snapshotFlow {
    current().takeUnless { it.isBatchComplete || vortexActive() }
}.conflate()

// NEXT, THIRD and FOURTH own their requests even before Coil writes the cache.
internal fun unmountedLookaheadIndices(
    deckSize: Int,
    currentIndex: Int,
    isCachedAt: (Int) -> Boolean
) = DeckIdleWorkPolicy.selectLookaheadIndices(
    deckSize = deckSize,
    currentIndex = currentIndex,
    isCachedAt = { it <= currentIndex + 3 || isCachedAt(it) }
)
