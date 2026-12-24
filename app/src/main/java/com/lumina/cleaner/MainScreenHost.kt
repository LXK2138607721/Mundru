package com.lumina.cleaner

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.room.withTransaction
import coil.Coil
import coil.memory.MemoryCache
import com.lumina.cleaner.core.database.LocalTrashEntity
import com.lumina.cleaner.core.database.MundruDatabase
import com.lumina.cleaner.core.database.PhotoWriteQueue
import com.lumina.cleaner.core.database.ReviewWriteCoalescer
import com.lumina.cleaner.core.database.toPhotoItem
import com.lumina.cleaner.core.model.QuarterBucket
import com.lumina.cleaner.domain.sampling.recomputeForZone
import java.time.ZoneId
import com.lumina.cleaner.core.model.PhotoItem
import com.lumina.cleaner.core.model.SamplingMode
import com.lumina.cleaner.core.util.HapticFeedback
import com.lumina.cleaner.core.util.HapticIntensity
import com.lumina.cleaner.domain.album.AlbumInfo
import com.lumina.cleaner.domain.album.AlbumManager
import com.lumina.cleaner.domain.album.ColdStartDeckLoad
import com.lumina.cleaner.domain.album.LibrarySnapshot
import com.lumina.cleaner.domain.album.LibrarySyncRepository
import com.lumina.cleaner.domain.album.MediaPermissionSnapshot
import com.lumina.cleaner.domain.album.SettingsVisibleIdsState
import com.lumina.cleaner.domain.album.shouldReconcileLibraryAfterSwap
import com.lumina.cleaner.domain.sampling.SamplingEngine
import com.lumina.cleaner.ui.deck.ColdStartLoadPolicy
import com.lumina.cleaner.ui.deck.ColdStartLoadPolicy.DecodeState
import com.lumina.cleaner.ui.deck.DeckBackgroundPrewarmEffects
import com.lumina.cleaner.ui.deck.DeckEnrichmentController
import com.lumina.cleaner.ui.deck.DeckFastThumbCache
import com.lumina.cleaner.ui.deck.DeckIdleWorkPolicy
import com.lumina.cleaner.ui.deck.DeckSessionState
import com.lumina.cleaner.ui.deck.DeckViewerSource
import com.lumina.cleaner.ui.deck.MainDeckStage
import com.lumina.cleaner.ui.deck.TrashTargetAnchor
import com.lumina.cleaner.ui.deck.deckCardMemoryCacheKey
import com.lumina.cleaner.ui.deck.deckCardTargetWidthPx
import com.lumina.cleaner.ui.glass.LocalDeckRenderPolicy
import com.lumina.cleaner.ui.glass.MotionStyle
import com.lumina.cleaner.ui.glass.rememberLiquidVortexState
import com.lumina.cleaner.ui.settings.RecycleBinSlideContainer
import com.lumina.cleaner.ui.settings.SettingsSlideContainer
import com.lumina.cleaner.ui.settings.rememberSecondaryNavigationState
import com.lumina.cleaner.ui.theme.AppThemeMode
import com.lumina.cleaner.ui.viewer.PhotoViewerOverlay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger

/**
 * 主屏幕核心业务装配宿主：
 * 协调图库仓库、后台预解码、三屏常驻视差舞台以及沉浸式大图查看器，
 * 严格保持单一可变实例传递与 120fps 绘制期零重组。
 */
@Composable
internal fun MainScreenHost(
    activity: ComponentActivity,
    deckSession: DeckSessionViewModel,
    database: MundruDatabase,
    photoWrites: PhotoWriteQueue,
    reviewCoalescer: ReviewWriteCoalescer,
    photoMutationEpoch: AtomicInteger,
    libraryDeletionGeneration: AtomicInteger,
    deckFastThumbCache: DeckFastThumbCache,
    samplingEngine: SamplingEngine,
    albumManager: AlbumManager,
    hasPermission: Boolean,
    isPartialAccess: Boolean,
    canManageMedia: Boolean,
    hasManageMediaSettingsEntry: Boolean,
    inventoryRevision: Int,
    onPermissionSecurityException: () -> Unit,
    onRequestRequiredPermissions: () -> Unit,
    onOpenManageMediaSettings: () -> Unit,
    onCanDirectDelete: () -> Boolean,
    onRequestSystemDelete: (uris: List<Uri>, deferSystemConsentMs: Long, onCompleted: ((Set<String>) -> Unit)?) -> Unit,
    onShowMessage: (String) -> Unit,
    onBackgroundBlurEnabledChanged: (Boolean) -> Unit,
    currentThemeMode: AppThemeMode,
    onThemeModeChange: (AppThemeMode) -> Unit,
    lowPowerMode: Boolean,
    onLowPowerModeChange: (Boolean) -> Unit,
    onShowTutorial: () -> Unit,
    tutorialSlideProgress: () -> Float = { 0f }
) {
    val prefs = remember(activity) { activity.getSharedPreferences("mundru_prefs", Context.MODE_PRIVATE) }
    val coroutineScope = rememberCoroutineScope()
    val coldStartPrefetcher = (activity.application as MundruApp).coldStartPrefetcher
    val photoDao = remember(database) { database.photoDao() }
    val deckImageWidthPx = deckCardTargetWidthPx(LocalConfiguration.current.screenWidthDp, LocalDensity.current.density)

    val renderPolicy = LocalDeckRenderPolicy.current
    val latestRenderPolicy by rememberUpdatedState(renderPolicy)
    val latestHasPermission by rememberUpdatedState(hasPermission)
    val latestIsPartialAccess by rememberUpdatedState(isPartialAccess)
    val latestCanManageMedia by rememberUpdatedState(canManageMedia)
    val latestInventoryRevision by rememberUpdatedState(inventoryRevision)
    val latestOnPermissionSecurityException by rememberUpdatedState(onPermissionSecurityException)
    val latestOnShowMessage by rememberUpdatedState(onShowMessage)

    var currentBatchSize by remember {
        mutableIntStateOf(prefs.getInt("batch_size", 15))
    }

    var hapticIntensityLevel by remember {
        mutableIntStateOf(prefs.getInt("haptic_intensity", HapticIntensity.MEDIUM.level))
    }
    var swipeHapticsEnabled by remember {
        mutableStateOf(prefs.getBoolean("swipe_haptics_enabled", true))
    }
    var backgroundBlurEnabled by remember {
        mutableStateOf(prefs.getBoolean("background_blur_enabled", true))
    }

    LaunchedEffect(hapticIntensityLevel, swipeHapticsEnabled) {
        HapticFeedback.updateSettings(hapticIntensityLevel, swipeHapticsEnabled)
    }

    var currentMode by deckSession::mode
    var sessionState by deckSession::session
    var librarySnapshot by remember { mutableStateOf<LibrarySnapshot?>(null) }
    val currentLibrarySnapshot = librarySnapshot?.takeIf { it.revision == inventoryRevision }
    val allLibraryPhotos = currentLibrarySnapshot?.photos.orEmpty()
    var isLoading by remember { mutableStateOf(sessionState.initialBatchCount == 0) }
    var coldStartDeckLoad by remember { mutableStateOf<ColdStartDeckLoad?>(null) }
    var coldStartRecoveryEpoch by remember { mutableIntStateOf(0) }

    // 专清模式目标
    var selectedAlbumBucket by deckSession::album
    var selectedQuarterBucket by deckSession::quarter
    var quarterZoneId by deckSession::quarterZoneId

    // 回收站与设置界面状态
    var activeScreen by deckSession::screen
    var settingsVisibleIdsState by remember { mutableStateOf(SettingsVisibleIdsState()) }
    val trashItemsFlow = remember(photoDao) { photoDao.getTrashItems() }.collectAsState(initial = emptyList())
    val trashItems = trashItemsFlow.value
    val trashPhotoIds = remember(trashItems) { trashItems.map { it.photoId } }
    val trashTotalBytes = remember(trashItems) { trashItems.sumOf { it.size } }

    // 图集专清弹层状态（点击「图集专清」时在后台线程聚合，不在主界面组合期同步遍历全库）
    var showAlbumSheet by remember { mutableStateOf(false) }
    var availableAlbums by remember { mutableStateOf<List<AlbumInfo>>(emptyList()) }

    // 模式选择液态玻璃弹层状态
    var showModeSelector by remember { mutableStateOf(false) }
    var pendingSheetJob by remember { mutableStateOf<Job?>(null) }
    var lastLibraryScanElapsedMs by remember { mutableLongStateOf(0L) }
    var libraryReconciliationPending by remember { mutableStateOf(false) }
    // 顶部柔和氛围流光状态提升至主舞台级，确保刷新/切模式奇点瞬间与第一张卡片同帧切齐，绝不慢半拍
    val stableAmbientPhotoState = remember { mutableStateOf<PhotoItem?>(null) }
    val lastAmbientSwitchMsRef = remember { longArrayOf(0L) }

    // 季度选择弹层状态（点击「季度专清」时在后台线程聚合，不在主界面组合期同步遍历全库）
    var showQuarterSheet by remember { mutableStateOf(false) }
    var showBatchEmptySheet by remember { mutableStateOf(false) }
    var availableQuarters by remember { mutableStateOf<List<QuarterBucket>>(emptyList()) }
    var availableQuartersZoneId by remember { mutableStateOf<String?>(null) }
    var latestBatchDHashMap by remember { mutableStateOf<Map<Long, Long>>(emptyMap()) }
    val quarterSheetRequestRef = remember { intArrayOf(0) }
    val latestTrashIds by rememberUpdatedState(trashPhotoIds)
    val latestActiveScreen by rememberUpdatedState(activeScreen)

    val latestQuarterSheetOpen by rememberUpdatedState(showQuarterSheet)

    fun syncQuarterZoneIfNeeded(): Boolean {
        val currentBucket = selectedQuarterBucket
        if (currentBucket == null && !latestQuarterSheetOpen) return false
        val nowZone = ZoneId.systemDefault()
        if (quarterZoneId != nowZone.id) {
            quarterZoneId = nowZone.id
            if (currentBucket != null) {
                selectedQuarterBucket = currentBucket.recomputeForZone(nowZone)
            }
            return true
        }
        return false
    }

    DisposableEffect(activity) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                syncQuarterZoneIfNeeded()
            }
        }
        activity.lifecycle.addObserver(observer)
        onDispose { activity.lifecycle.removeObserver(observer) }
    }

    // 统计数据状态
    var totalReviewedCount by remember { mutableLongStateOf(0L) }
    var isBatchInCooldown by remember { mutableStateOf(false) }

    // 沉浸大图共享几何源坐标与缩放焦点
    var viewingPhoto by remember { mutableStateOf<PhotoItem?>(null) }
    var viewingZoomFocus by remember { mutableStateOf<Offset?>(null) }
    var viewingSource by remember { mutableStateOf<DeckViewerSource?>(null) }
    val viewerTransitionProgress = remember { mutableFloatStateOf(0f) }
    var reloadBatchJob by remember { mutableStateOf<Job?>(null) }
    var backgroundLibrarySyncJob by remember { mutableStateOf<Job?>(null) }

    // AGSL 液态光学漩涡换批转场控制器
    val vortexState = rememberLiquidVortexState()

    // 三段式上滑回收与顶部液态玻璃垃圾桶实时联动状态（Draw-Phase 零重组驱动，非状态锚点引用杜绝视差平移逐帧重组）
    val trashAnchorRef = remember { arrayOfNulls<TrashTargetAnchor>(1) }
    val trashPullState = remember { mutableFloatStateOf(0f) }
    val trashThresholdState = remember { mutableStateOf(false) }
    var trashImpactTrigger by remember { mutableIntStateOf(0) }

    // 非状态高频交互时间戳：滑卡与换批瞬间刷新，零 Compose 重组，供后台 IO 任务判断是否处于空闲窗口
    val lastDeckInteractionMsRef = remember { longArrayOf(SystemClock.elapsedRealtime()) }
    fun markDeckInteraction() {
        lastDeckInteractionMsRef[0] = SystemClock.elapsedRealtime()
    }

    val libraryRepository = remember(
        activity,
        database,
        photoWrites,
        reviewCoalescer,
        samplingEngine,
        photoMutationEpoch,
        libraryDeletionGeneration
    ) {
        LibrarySyncRepository(
            context = activity,
            database = database,
            photoWrites = photoWrites,
            reviewCoalescer = reviewCoalescer,
            samplingEngine = samplingEngine,
            photoMutationEpoch = photoMutationEpoch,
            libraryDeletionGeneration = libraryDeletionGeneration,
            permissionStateProvider = {
                MediaPermissionSnapshot(
                    hasPermission = latestHasPermission,
                    isPartialAccess = latestIsPartialAccess,
                    canManageMedia = latestCanManageMedia
                )
            },
            onPermissionSecurityException = { latestOnPermissionSecurityException() },
            onShowMessage = { msg -> latestOnShowMessage(msg) }
        )
    }

    val enrichmentController = remember(activity, database, photoWrites, photoMutationEpoch) {
        DeckEnrichmentController(
            context = activity,
            photoDaoProvider = { database.photoDao() },
            photoWrites = photoWrites,
            photoMutationEpoch = photoMutationEpoch,
            failedHashVersions = deckSession.failedHashVersions,
            lastDeckInteractionMsRef = lastDeckInteractionMsRef,
            isVortexActiveProvider = { vortexState.isActive },
            isMainScreenActiveProvider = { deckSession.screen == ActiveScreen.MAIN },
            currentFrontPhotoProvider = { deckSession.session.currentPhoto },
            onApplyPhotoMetadata = { enriched ->
                deckSession.session = deckSession.session.updatePhotoMetadata(enriched)
            },
            onDHashesCommitted = { committed ->
                if (committed.isNotEmpty()) {
                    coroutineScope.launch(Dispatchers.Main) {
                        latestBatchDHashMap = latestBatchDHashMap + committed
                    }
                }
            }
        )
    }

    fun persistPhotoAction(
        failureMessage: String = "无法写入相册整理记录，请重试",
        onFailure: () -> Unit = {},
        write: suspend () -> Unit
    ) {
        libraryRepository.persistPhotoAction(
            failureMessage = failureMessage,
            onFailure = onFailure,
            write = write
        )
    }

    fun openQuarterSheet(delayBeforeShowMs: Long) {
        syncQuarterZoneIfNeeded()
        val requestId = ++quarterSheetRequestRef[0]
        val capturedRevision = latestInventoryRevision
        val capturedTrashIds = latestTrashIds.toSet()
        val capturedZone = ZoneId.systemDefault()
        val capturedSnapshot = currentLibrarySnapshot
        pendingSheetJob = coroutineScope.launch {
            val activePhotos = libraryRepository.loadActivePhotosForFilter(
                cachedSnapshot = capturedSnapshot,
                revision = capturedRevision,
                revisionProvider = { latestInventoryRevision },
                onFullScanSnapshot = { scanned ->
                    librarySnapshot = scanned
                    lastLibraryScanElapsedMs = SystemClock.elapsedRealtime()
                    libraryReconciliationPending = false
                }
            ) ?: return@launch
            if (quarterSheetRequestRef[0] != requestId ||
                !latestHasPermission ||
                latestInventoryRevision != capturedRevision ||
                latestActiveScreen != ActiveScreen.MAIN ||
                latestTrashIds.toSet() != capturedTrashIds
            ) {
                return@launch
            }
            var activeZone = capturedZone
            var quarters = withContext(Dispatchers.Default) {
                samplingEngine.extractQuarterBuckets(activePhotos, activeZone)
            }
            if (quarterSheetRequestRef[0] != requestId ||
                !latestHasPermission ||
                latestInventoryRevision != capturedRevision ||
                latestActiveScreen != ActiveScreen.MAIN ||
                latestTrashIds.toSet() != capturedTrashIds
            ) {
                return@launch
            }
            if (delayBeforeShowMs > 0L) {
                delay(delayBeforeShowMs)
                if (quarterSheetRequestRef[0] != requestId ||
                    !latestHasPermission ||
                    latestInventoryRevision != capturedRevision ||
                    latestActiveScreen != ActiveScreen.MAIN ||
                    latestTrashIds.toSet() != capturedTrashIds
                ) {
                    return@launch
                }
            }
            val publishZone = ZoneId.systemDefault()
            if (publishZone.id != activeZone.id) {
                activeZone = publishZone
                quarterZoneId = publishZone.id
                quarters = withContext(Dispatchers.Default) {
                    samplingEngine.extractQuarterBuckets(activePhotos, activeZone)
                }
                if (quarterSheetRequestRef[0] != requestId ||
                    !latestHasPermission ||
                    latestInventoryRevision != capturedRevision ||
                    latestActiveScreen != ActiveScreen.MAIN ||
                    latestTrashIds.toSet() != capturedTrashIds
                ) {
                    return@launch
                }
            }
            quarterZoneId = activeZone.id
            availableQuartersZoneId = activeZone.id
            availableQuarters = quarters
            showQuarterSheet = true
        }
    }

    LaunchedEffect(showQuarterSheet, quarterZoneId) {
        if (showQuarterSheet) {
            val nowZone = ZoneId.systemDefault()
            if (quarterZoneId != nowZone.id) {
                quarterZoneId = nowZone.id
            }
            if (availableQuartersZoneId != nowZone.id) {
                openQuarterSheet(delayBeforeShowMs = 0L)
            }
        }
    }

    LaunchedEffect(activeScreen) {
        if (activeScreen == ActiveScreen.MAIN) {
            markDeckInteraction()
        } else if (activeScreen == ActiveScreen.SETTINGS) {
            reviewCoalescer.flushNow()
            photoWrites.awaitPendingWrites()
            totalReviewedCount = withContext(Dispatchers.IO) { photoDao.getTotalReviewedCount() ?: 0L }
        }
    }

    // 系统返回拦截：设置中心、回收站全屏（大图查看由 PhotoViewerOverlay 内部平滑收拢动效接管）
    BackHandler(enabled = activeScreen != ActiveScreen.MAIN) {
        activeScreen = ActiveScreen.MAIN
    }

    // 后台静默刷新 MediaStore 增量库（点刷新换批或冷启动秒起盘后零等待，同时保持相册库存实时新鲜）
    fun syncLibrarySilentlyInBackground(pruneUpcomingDeck: Boolean = false) {
        backgroundLibrarySyncJob?.cancel()
        libraryReconciliationPending = true
        val revision = latestInventoryRevision
        backgroundLibrarySyncJob = coroutineScope.launch(Dispatchers.IO) {
            val scanned = libraryRepository.scanAndSyncLibrary(revision) ?: return@launch
            withContext(Dispatchers.Main) {
                if (!latestHasPermission || revision != latestInventoryRevision) return@withContext
                librarySnapshot = scanned
                lastLibraryScanElapsedMs = SystemClock.elapsedRealtime()
                libraryReconciliationPending = false
                if (pruneUpcomingDeck) {
                    sessionState = sessionState.pruneMissingUpcoming(scanned.ids)
                }
            }
        }
    }

    // 重新加载批次：立即取消上一批次后台 IO 任务避免争抢 CPU/锁，再启用 AGSL 液态漩涡无缝换批
    fun reloadBatch(
        mode: SamplingMode,
        refreshLibrary: Boolean = false,
        useVortex: Boolean = librarySnapshot != null && !isLoading,
        allowCachedFastStart: Boolean = false,
        excludedColdStartPhotoId: Long? = null
    ) {
        val animate = useVortex && librarySnapshot != null
        if (BuildConfig.PERFORMANCE_PROFILE) vortexState.measureRefresh(animate)
        markDeckInteraction()
        libraryReconciliationPending = shouldReconcileLibraryAfterSwap(
            refreshRequested = refreshLibrary,
            hasSuccessfulScan = lastLibraryScanElapsedMs > 0L,
            pendingReconciliation = libraryReconciliationPending
        )
        if (!allowCachedFastStart) coldStartPrefetcher.discard()
        reloadBatchJob?.cancel()
        libraryRepository.cancelBatchPrewarm()
        enrichmentController.cancelEnrichmentJobs()
        backgroundLibrarySyncJob?.cancel()
        coldStartDeckLoad?.reconciliationStarted = true
        syncQuarterZoneIfNeeded()
        val batchSize = currentBatchSize
        val albumBucket = selectedAlbumBucket
        val quarterBucket = selectedQuarterBucket

        if (animate) {
            // 零转圈极速换批：旧舞台旋卷吸入期间并发完成 ~25ms 抽样与首图独占预解码
            reloadBatchJob = coroutineScope.launch {
                var preparedActive: List<PhotoItem> = emptyList()
                var preparedHashes: Map<Long, Long> = emptyMap()
                var preparedBatch: List<PhotoItem> = emptyList()

                vortexState.runTransition(
                    onStartHaptic = { HapticFeedback.tick(activity) },
                    onEmergeHaptic = { HapticFeedback.click(activity) },
                    simpleMode = latestRenderPolicy.style == MotionStyle.SIMPLE,
                    prepareNextBatch = {
                        val result = libraryRepository.computeNextBatchFast(
                            mode = mode,
                            batchSize = batchSize,
                            albumBucket = albumBucket,
                            quarterBucket = quarterBucket,
                            forceBlockingScan = false,
                            isVortexTransition = true,
                            deckImageWidthPx = deckImageWidthPx,
                            revisionProvider = { latestInventoryRevision },
                            cachedSnapshotProvider = { librarySnapshot },
                            prewarmLargePhotoJob = enrichmentController.prewarmLargePhotoJob,
                            prewarmLargePhotoIds = enrichmentController.prewarmLargePhotoIds,
                            callerScope = coroutineScope,
                            onFastStartSnapshot = { librarySnapshot = it },
                            onFullScanSnapshot = { scanned ->
                                librarySnapshot = scanned
                                lastLibraryScanElapsedMs = SystemClock.elapsedRealtime()
                                libraryReconciliationPending = false
                            },
                            allowCachedFastStart = false,
                            warmCardCount = latestRenderPolicy.warmCardCount
                        )
                        preparedBatch = result.batch
                        preparedActive = result.activePhotos
                        preparedHashes = result.dHashMap
                        return@runTransition {
                            coldStartDeckLoad = null
                            isBatchInCooldown = result.inCooldown
                            sessionState = DeckSessionState.startBatch(result.batch, sessionState.batchGeneration + 1)
                            if (BuildConfig.PERFORMANCE_PROFILE) {
                                vortexState.measureBatch(result.batch.firstOrNull()?.id)
                            }
                            // 奇点同步切齐顶部氛围背景（此时 isAmbientAnimatingState 保持 false，零顶栏 5 枚液态玻璃 120fps 实时重绘）
                            result.batch.firstOrNull()?.let { newFront ->
                                lastAmbientSwitchMsRef[0] = 0L
                                stableAmbientPhotoState.value = newFront
                            }
                            isLoading = false
                        }
                    }
                )

                latestBatchDHashMap = preparedHashes
                enrichmentController.launchBackgroundEnrichment(
                    scope = coroutineScope,
                    batch = preparedBatch,
                    activePhotos = preparedActive,
                    dHashMap = preparedHashes,
                    allowBatchScan = latestRenderPolicy.style != MotionStyle.SIMPLE
                )
                if (libraryReconciliationPending) {
                    // 等待连按刷新停手空闲 >= 1.2s 后再静默同步 MediaStore，彻底消除连按期间向写队列灌入全表事务
                    enrichmentController.waitForDeckIdle(1_200L)
                    if (isActive && libraryReconciliationPending) {
                        syncLibrarySilentlyInBackground(pruneUpcomingDeck = true)
                    }
                }
            }
        } else {
            // 首次冷启动路径：优先走 Room 缓存秒起盘并后置 MediaStore 静默对账，shader 预热让位于首图解码
            coldStartDeckLoad = null
            isLoading = true
            reloadBatchJob = coroutineScope.launch {
                val cached = librarySnapshot
                val loadCardsInDeck = allowCachedFastStart || excludedColdStartPhotoId != null
                val revision = latestInventoryRevision
                val prefetched = if (allowCachedFastStart && latestHasPermission && !latestIsPartialAccess) {
                    coldStartPrefetcher.consumeIfCompatible(mode, batchSize, deckImageWidthPx, photoMutationEpoch.get())
                        ?.takeIf { revision == latestInventoryRevision && latestHasPermission && !latestIsPartialAccess }
                        ?.also { librarySnapshot = it.snapshot.copy(revision = revision) }
                } else {
                    coldStartPrefetcher.discard()
                    null
                }
                val result = prefetched?.result ?: libraryRepository.computeNextBatchFast(
                    mode = mode,
                    batchSize = batchSize,
                    albumBucket = albumBucket,
                    quarterBucket = quarterBucket,
                    forceBlockingScan = refreshLibrary || cached == null,
                    isVortexTransition = false,
                    deckImageWidthPx = deckImageWidthPx,
                    revisionProvider = { latestInventoryRevision },
                    cachedSnapshotProvider = { librarySnapshot },
                    prewarmLargePhotoJob = enrichmentController.prewarmLargePhotoJob,
                    prewarmLargePhotoIds = enrichmentController.prewarmLargePhotoIds,
                    callerScope = coroutineScope,
                    onFastStartSnapshot = { librarySnapshot = it },
                    onFullScanSnapshot = { scanned ->
                        librarySnapshot = scanned
                        lastLibraryScanElapsedMs = SystemClock.elapsedRealtime()
                        libraryReconciliationPending = false
                    },
                    allowCachedFastStart = allowCachedFastStart,
                    loadCardsInDeck = loadCardsInDeck,
                    excludedColdStartPhotoId = excludedColdStartPhotoId,
                    warmCardCount = latestRenderPolicy.warmCardCount
                )
                val deckLoad = if (loadCardsInDeck && result.batch.isNotEmpty()) {
                    ColdStartDeckLoad(result.batch, result.usedCachedFastStart, latestRenderPolicy.warmCardCount).also { load ->
                        if (prefetched != null) {
                            val memoryCache = Coil.imageLoader(activity).memoryCache
                            result.batch.take(latestRenderPolicy.warmCardCount).forEach { photo ->
                                val key = MemoryCache.Key(deckCardMemoryCacheKey(photo, deckImageWidthPx))
                                if (memoryCache?.get(key) != null) load.recordResult(photo.id, succeeded = true)
                            }
                        }
                    }
                } else null
                coldStartDeckLoad = deckLoad
                isBatchInCooldown = result.inCooldown
                sessionState = DeckSessionState.startBatch(result.batch, sessionState.batchGeneration + 1)
                if (deckLoad != null) {
                    stableAmbientPhotoState.value = null
                    val frontState = ColdStartLoadPolicy.awaitFrontDecode(snapshotFlow { deckLoad.frontState })
                    if (result.usedCachedFastStart && ColdStartLoadPolicy.shouldFallbackToFullScan(
                            result.batch.size, frontState
                        )
                    ) return@launch
                }
                result.batch.firstOrNull()?.takeUnless { it.id in deckLoad?.placeholderIds.orEmpty() }?.let { newFront ->
                    lastAmbientSwitchMsRef[0] = 0L
                    stableAmbientPhotoState.value = newFront
                }
                isLoading = false

                latestBatchDHashMap = result.dHashMap
                enrichmentController.launchBackgroundEnrichment(
                    scope = coroutineScope,
                    batch = result.batch,
                    activePhotos = result.activePhotos,
                    dHashMap = result.dHashMap,
                    allowBatchScan = latestRenderPolicy.style != MotionStyle.SIMPLE
                )
            }
        }
    }

    val startupLoad = coldStartDeckLoad
    val showingStartupFront = startupLoad != null && !startupLoad.advancedPastFront &&
        sessionState.currentPhoto?.id == startupLoad.frontId
    LaunchedEffect(startupLoad, startupLoad?.frontState, showingStartupFront, isLoading) {
        if (startupLoad == null || !startupLoad.usedCachedFastStart || startupLoad.reconciliationStarted) {
            return@LaunchedEffect
        }
        if (showingStartupFront && startupLoad.frontState == DecodeState.FAILED) {
            coldStartRecoveryEpoch++
            reloadBatch(
                currentMode, refreshLibrary = true, useVortex = false,
                excludedColdStartPhotoId = startupLoad.frontId
            )
        } else if (!isLoading && (!showingStartupFront || startupLoad.frontState == DecodeState.READY)) {
            withTimeoutOrNull(600L) {
                snapshotFlow { startupLoad.placeholderIds.isEmpty() }.first { it }
            }
            enrichmentController.waitForDeckIdle(2_500L)
            if (isActive && coldStartDeckLoad === startupLoad && !startupLoad.reconciliationStarted) {
                startupLoad.reconciliationStarted = true
                syncLibrarySilentlyInBackground(pruneUpcomingDeck = true)
            }
        }
    }

    var hasCompletedInitialLoad by remember { mutableStateOf(false) }
    LaunchedEffect(inventoryRevision) {
        enrichmentController.cancelMenuPrewarm()
        if (!hasCompletedInitialLoad) {
            hasCompletedInitialLoad = true
            if (sessionState.initialBatchCount > 0) {
                syncLibrarySilentlyInBackground(pruneUpcomingDeck = true)
            } else {
                reloadBatch(currentMode, refreshLibrary = true, allowCachedFastStart = true)
            }
        } else if (activeScreen == ActiveScreen.RECYCLE_BIN) {
            // 在回收站彻底删除后，绝不在底层主舞台触发全屏 AGSL 漩涡或强制重组导致回收站页面闪动；
            // 等待网格补位动效丝滑落定后，静默在 IO 线程刷新图库快照即可。
            delay(460L)
            syncLibrarySilentlyInBackground(pruneUpcomingDeck = true)
        } else if (activeScreen == ActiveScreen.MAIN && sessionState.isBatchComplete) {
            syncLibrarySilentlyInBackground()
        } else {
            reloadBatch(currentMode, refreshLibrary = true, useVortex = false, allowCachedFastStart = false)
        }
    }

    LaunchedEffect(renderPolicy.warmCardCount) {
        coldStartDeckLoad?.shrinkPlaceholdersTo(sessionState.visibleDeck, renderPolicy.warmCardCount)
    }

    val prevEnrichStyleRef = remember { arrayOf(renderPolicy.style) }
    LaunchedEffect(sessionState.currentPhoto?.id, sessionState.batchGeneration, renderPolicy.style, isLoading) {
        val prevStyle = prevEnrichStyleRef[0]
        prevEnrichStyleRef[0] = renderPolicy.style
        if (isLoading || sessionState.currentPhoto == null) return@LaunchedEffect
        if (renderPolicy.style == MotionStyle.SIMPLE) {
            enrichmentController.launchBackgroundEnrichment(
                scope = coroutineScope,
                batch = sessionState.visibleDeck,
                activePhotos = allLibraryPhotos,
                dHashMap = latestBatchDHashMap,
                allowBatchScan = false
            )
        } else if (prevStyle == MotionStyle.SIMPLE) {
            markDeckInteraction()
            enrichmentController.launchBackgroundEnrichment(
                scope = coroutineScope,
                batch = sessionState.visibleDeck,
                activePhotos = allLibraryPhotos,
                dHashMap = latestBatchDHashMap,
                allowBatchScan = true
            )
        }
    }

    DeckBackgroundPrewarmEffects(
        context = activity,
        coroutineScope = coroutineScope,
        isLoading = isLoading,
        showModeSelector = showModeSelector,
        currentLibrarySnapshot = currentLibrarySnapshot,
        allLibraryPhotos = allLibraryPhotos,
        currentMode = currentMode,
        activeScreen = activeScreen,
        sessionState = sessionState,
        coldStartDeckLoad = coldStartDeckLoad,
        isVortexActiveProvider = { vortexState.isActive },
        deckImageWidthPx = deckImageWidthPx,
        inventoryRevision = inventoryRevision,
        hasPermission = hasPermission,
        libraryRepository = libraryRepository,
        samplingEngine = samplingEngine,
        deckFastThumbCache = deckFastThumbCache,
        enrichmentController = enrichmentController,
        renderPolicy = renderPolicy
    )

    val navState = rememberSecondaryNavigationState(activeScreen)
    val isDarkTheme = when (currentThemeMode) {
        AppThemeMode.DARK -> true
        AppThemeMode.LIGHT -> false
        AppThemeMode.FOLLOW_SYSTEM -> isSystemInDarkTheme()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(
                if (activeScreen == ActiveScreen.MAIN && !navState.isPageTransitioning && !navState.isMainCovered) Modifier
                else Modifier.background(MaterialTheme.colorScheme.background)
            )
    ) {
        // 常驻底层：主舞台（保持挂载不卸载、进出全程纯 GPU 位移零重组；被全屏覆盖时在绘制层置 alpha=0 跳过后台空绘并屏蔽读屏语义）
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val covered = navState.isMainCovered
                    translationX = size.width * navState.mainParallaxState.value
                    alpha = if (covered) 0f else 1f
                }
                .then(
                    if (activeScreen != ActiveScreen.MAIN) {
                        Modifier.clearAndSetSemantics { }
                    } else Modifier
                )
        ) {
            MainDeckStage(
                isDarkTheme = isDarkTheme,
                activeScreen = activeScreen,
                isPageTransitioning = navState.isPageTransitioning,
                isMainCovered = navState.isMainCovered,
                isLoading = isLoading,
                isPartialAccess = isPartialAccess,
                currentMode = currentMode,
                sessionState = sessionState,
                startupLoad = startupLoad,
                coldStartRecoveryEpoch = coldStartRecoveryEpoch,
                isBatchInCooldown = isBatchInCooldown,
                deckImageWidthPx = deckImageWidthPx,
                selectedAlbumBucket = selectedAlbumBucket,
                selectedQuarterBucket = selectedQuarterBucket,
                showModeSelector = showModeSelector,
                showAlbumSheet = showAlbumSheet,
                availableAlbums = availableAlbums,
                showQuarterSheet = showQuarterSheet,
                availableQuarters = availableQuarters,
                showBatchEmptySheet = showBatchEmptySheet,
                trashItems = trashItems,
                trashTotalBytes = trashTotalBytes,
                stableAmbientPhotoState = stableAmbientPhotoState,
                lastAmbientSwitchMsRef = lastAmbientSwitchMsRef,
                vortexState = vortexState,
                trashAnchorRef = trashAnchorRef,
                trashPullState = trashPullState,
                trashThresholdState = trashThresholdState,
                trashImpactTrigger = trashImpactTrigger,
                onTrashArcImpact = { trashImpactTrigger++ },
                isViewingPhoto = viewingPhoto != null,
                viewingPhotoId = viewingPhoto?.id,
                viewerHasSourceBounds = viewingSource != null,
                viewerProgressProvider = { viewerTransitionProgress.floatValue },
                onOpenViewer = { photo, focus, source ->
                    viewingSource = source
                    viewingZoomFocus = focus
                    viewerTransitionProgress.floatValue = 0f
                    viewingPhoto = photo
                },
                onRequestRequiredPermissions = onRequestRequiredPermissions,
                onReloadBatch = { mode, refresh, vortex ->
                    reloadBatch(mode, refreshLibrary = refresh, useVortex = vortex)
                },
                onManualRefreshTap = {
                    showModeSelector = false
                    val shouldSyncMediaStore = DeckIdleWorkPolicy.shouldRefreshLibraryOnManualTap(
                        nowElapsedMs = SystemClock.elapsedRealtime(),
                        lastLibraryScanElapsedMs = lastLibraryScanElapsedMs,
                        pendingReconciliation = libraryReconciliationPending
                    )
                    reloadBatch(currentMode, refreshLibrary = shouldSyncMediaStore, useVortex = true)
                },
                onSwipeLeft = { photo ->
                    if (viewingPhoto != null || activeScreen != ActiveScreen.MAIN || showModeSelector) return@MainDeckStage
                    markDeckInteraction()
                    photoMutationEpoch.incrementAndGet()
                    startupLoad?.markAdvanced(photo.id)
                    sessionState = sessionState.keepPhoto(photo.id)
                    reviewCoalescer.recordReview(photo.id, System.currentTimeMillis())
                },
                onSwipeRight = {
                    if (viewingPhoto != null || activeScreen != ActiveScreen.MAIN || showModeSelector) return@MainDeckStage
                    markDeckInteraction()
                    // 右滑仅返回上一张保留照片，绝不复活已进入回收站的照片
                    sessionState = sessionState.returnToPrevious()
                },
                onSwipeUp = { photo ->
                    if (viewingPhoto != null || activeScreen != ActiveScreen.MAIN || showModeSelector) return@MainDeckStage
                    val originalIndex = sessionState.visibleDeck.indexOfFirst { it.id == photo.id }
                    if (originalIndex < 0) return@MainDeckStage
                    val originalBatchGeneration = sessionState.batchGeneration
                    markDeckInteraction()
                    startupLoad?.markAdvanced(photo.id)
                    sessionState = sessionState.trashPhoto(photo)
                    persistPhotoAction(
                        failureMessage = "移入回收站失败，已恢复照片",
                        onFailure = {
                            sessionState = sessionState.restoreFailedTrash(
                                photo = photo,
                                expectedBatchGeneration = originalBatchGeneration,
                                originalIndex = originalIndex
                            )
                            syncLibrarySilentlyInBackground(pruneUpcomingDeck = false)
                        }
                    ) {
                        database.withTransaction {
                            photoDao.markViewed(photo.id, System.currentTimeMillis())
                            photoDao.moveToTrash(
                                LocalTrashEntity(
                                    photoId = photo.id,
                                    uriString = photo.uri.toString(),
                                    size = photo.size,
                                    deletedAt = System.currentTimeMillis()
                                )
                            )
                        }
                    }
                },
                onCanDirectDelete = onCanDirectDelete,
                onShowBatchEmptySheet = { showBatchEmptySheet = it },
                onRequestSystemDelete = { uris -> onRequestSystemDelete(uris, 0L, null) },
                onShowModeSelector = { showModeSelector = it },
                onSelectMode = { newMode ->
                    showModeSelector = false
                    pendingSheetJob?.cancel()
                    quarterSheetRequestRef[0]++
                    when (newMode) {
                        SamplingMode.ALBUM_CLEANUP -> {
                            val libraryPhotos = allLibraryPhotos
                            pendingSheetJob = coroutineScope.launch {
                                val albums = withContext(Dispatchers.Default) {
                                    AlbumManager.buildAlbumsFromPhotos(libraryPhotos)
                                }.ifEmpty { albumManager.getAvailableAlbums() }
                                availableAlbums = albums
                                // 等待顶部液态玻璃下拉菜单利落收起后再平滑升起图集抽屉，彻底消除双层遮罩碰撞与断层感
                                delay(115L)
                                showAlbumSheet = true
                            }
                        }
                        SamplingMode.QUARTER_CLEANUP -> openQuarterSheet(delayBeforeShowMs = 115L)
                        else -> {
                            currentMode = newMode
                            selectedAlbumBucket = null
                            selectedQuarterBucket = null
                            val isLibraryStale = SystemClock.elapsedRealtime() - lastLibraryScanElapsedMs > 60_000L
                            reloadBatch(
                                newMode,
                                refreshLibrary = newMode == SamplingMode.LARGE_PHOTO_CLEANUP && isLibraryStale
                            )
                        }
                    }
                },
                onSelectAlbum = { albumName ->
                    showAlbumSheet = false
                    quarterSheetRequestRef[0]++
                    currentMode = SamplingMode.ALBUM_CLEANUP
                    selectedAlbumBucket = albumName
                    selectedQuarterBucket = null
                    reloadBatch(SamplingMode.ALBUM_CLEANUP)
                },
                onDismissAlbumSheet = { showAlbumSheet = false },
                onSelectQuarter = { quarterBucket ->
                    showQuarterSheet = false
                    quarterSheetRequestRef[0]++
                    val nowZone = ZoneId.systemDefault()
                    quarterZoneId = nowZone.id
                    currentMode = SamplingMode.QUARTER_CLEANUP
                    selectedQuarterBucket = quarterBucket?.recomputeForZone(nowZone)
                    selectedAlbumBucket = null
                    reloadBatch(SamplingMode.QUARTER_CLEANUP)
                },
                onDismissQuarterSheet = {
                    quarterSheetRequestRef[0]++
                    showQuarterSheet = false
                },
                onReselectQuarter = {
                    showModeSelector = false
                    pendingSheetJob?.cancel()
                    openQuarterSheet(delayBeforeShowMs = 0L)
                },
                onOpenSettings = {
                    showModeSelector = false
                    settingsVisibleIdsState = settingsVisibleIdsState.onEnterSettings()
                    activeScreen = ActiveScreen.SETTINGS
                },
                onOpenRecycleBin = {
                    showModeSelector = false
                    activeScreen = ActiveScreen.RECYCLE_BIN
                },
                onMarkDeckInteraction = ::markDeckInteraction
            )
        }

        SettingsSlideContainer(
            navState = navState,
            activeScreen = activeScreen,
            lifecycleOwner = activity,
            contentResolver = activity.contentResolver,
            settingsVisibleIdsState = settingsVisibleIdsState,
            onSettingsVisibleIdsStateChange = { settingsVisibleIdsState = it },
            snapshotVisibleIds = currentLibrarySnapshot?.ids.orEmpty(),
            totalReviewedCount = totalReviewedCount,
            trashTotalBytes = trashTotalBytes,
            trashPhotoIds = trashPhotoIds,
            currentBatchSize = currentBatchSize,
            onBatchSizeChange = { newSize ->
                currentBatchSize = newSize
                prefs.edit().putInt("batch_size", newSize).apply()
                reloadBatch(currentMode, useVortex = false)
            },
            hapticIntensityLevel = hapticIntensityLevel,
            onHapticIntensityChange = { level ->
                hapticIntensityLevel = level
                prefs.edit().putInt("haptic_intensity", level).apply()
                HapticFeedback.updateSettings(level, swipeHapticsEnabled)
            },
            swipeHapticsEnabled = swipeHapticsEnabled,
            onSwipeHapticsEnabledChange = { swipeEnabled ->
                swipeHapticsEnabled = swipeEnabled
                prefs.edit().putBoolean("swipe_haptics_enabled", swipeEnabled).apply()
                HapticFeedback.updateSettings(hapticIntensityLevel, swipeEnabled)
            },
            backgroundBlurEnabled = backgroundBlurEnabled,
            onBackgroundBlurEnabledChange = { enabled ->
                backgroundBlurEnabled = enabled
                onBackgroundBlurEnabledChanged(enabled)
                prefs.edit().putBoolean("background_blur_enabled", enabled).apply()
            },
            lowPowerMode = lowPowerMode,
            onLowPowerModeChange = onLowPowerModeChange,
            showManageMediaEntry = hasManageMediaSettingsEntry,
            canManageMedia = canManageMedia,
            onOpenManageMediaSettings = onOpenManageMediaSettings,
            currentThemeMode = currentThemeMode,
            onThemeModeChange = onThemeModeChange,
            onShowTutorial = onShowTutorial,
            onBack = { activeScreen = ActiveScreen.MAIN },
            tutorialSlideProgress = tutorialSlideProgress
        )

        RecycleBinSlideContainer(
            navState = navState,
            activeScreen = activeScreen,
            trashItems = trashItems,
            onResolvePhotoItem = { photoId ->
                withContext(Dispatchers.IO) {
                    photoDao.getPhotoById(photoId)?.toPhotoItem()
                }
            },
            onRestore = { photoIds, onFailure ->
                persistPhotoAction(onFailure = onFailure) {
                    val now = System.currentTimeMillis()
                    database.withTransaction {
                        photoDao.restoreFromTrashBatch(photoIds)
                        photoDao.markViewedBatch(photoIds, now)
                    }
                }
            },
            onPermanentDelete = onRequestSystemDelete,
            onBack = { activeScreen = ActiveScreen.MAIN },
            canDirectDelete = onCanDirectDelete()
        )
    }

    // 沉浸式系统相册级高保真原图查看器（Frame-0 直显 + 卡片共享几何弹簧展开收拢）
    viewingPhoto?.let { photo ->
        PhotoViewerOverlay(
            photo = photo,
            initialZoomFocus = viewingZoomFocus,
            viewerSource = viewingSource,
            onTransitionProgress = { viewerTransitionProgress.floatValue = it },
            onDismiss = {
                viewingPhoto = null
                viewingSource = null
                viewerTransitionProgress.floatValue = 0f
            }
        )
    }
}
