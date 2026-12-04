package com.lumina.cleaner.domain.album

import android.content.ContentUris
import android.content.Context
import android.provider.MediaStore
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.room.withTransaction
import coil.Coil
import com.lumina.cleaner.core.database.ActivePhotoState
import com.lumina.cleaner.core.database.MundruDatabase
import com.lumina.cleaner.core.database.PhotoEntity
import com.lumina.cleaner.core.database.PhotoWriteQueue
import com.lumina.cleaner.core.database.ReviewWriteCoalescer
import com.lumina.cleaner.core.database.toPhotoItem
import com.lumina.cleaner.core.model.MonthBucket
import com.lumina.cleaner.core.model.PhotoItem
import com.lumina.cleaner.core.model.SamplingMode
import com.lumina.cleaner.core.model.resolveDisplayDimensions
import com.lumina.cleaner.domain.sampling.SamplingEngine
import com.lumina.cleaner.domain.sampling.hasKnownFileSize
import com.lumina.cleaner.ui.deck.ColdStartLoadPolicy
import com.lumina.cleaner.ui.deck.ColdStartLoadPolicy.DecodeState
import com.lumina.cleaner.ui.deck.DeckIdleWorkPolicy
import com.lumina.cleaner.ui.deck.buildDeckCardImageRequest
import com.lumina.cleaner.ui.deck.deckCardMemoryCacheKey
import com.lumina.cleaner.ui.deck.hasFastThumbOnDisk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger

internal data class LibrarySnapshot(
    val photos: List<PhotoItem>,
    val ids: Set<Long>,
    val revision: Int
) {
    fun activePhotos(states: Map<Long, ActivePhotoState>, excludedId: Long? = null): List<PhotoItem> =
        if (states.size == ids.size && excludedId == null) photos
        else photos.filter { it.id in states && it.id != excludedId }
}

internal data class BatchLoadResult(
    val batch: List<PhotoItem>,
    val inCooldown: Boolean,
    val activePhotos: List<PhotoItem>,
    val dHashMap: Map<Long, Long>,
    val usedCachedFastStart: Boolean
)

internal class ColdStartDeckLoad(batch: List<PhotoItem>, val usedCachedFastStart: Boolean) {
    val frontId = batch.first().id
    val prewarmingIds = batch.take(3).mapTo(mutableSetOf()) { it.id }
    var placeholderIds by mutableStateOf<Set<Long>>(prewarmingIds)
        private set
    var frontState by mutableStateOf(DecodeState.PENDING)
        private set
    var reconciliationStarted = false
    var advancedPastFront by mutableStateOf(false)
        private set

    fun recordResult(photoId: Long, succeeded: Boolean) {
        if (succeeded && photoId in placeholderIds) placeholderIds = placeholderIds - photoId
        if (photoId == frontId && frontState == DecodeState.PENDING) {
            frontState = if (succeeded) DecodeState.READY else DecodeState.FAILED
        }
    }

    fun markAdvanced(photoId: Long) {
        if (photoId == frontId) advancedPastFront = true
    }
}

/**
 * 图库扫描、Room 增量同步与冷启/换批抽样仓库：
 * - 统一收口 MediaStore 快速扫描、全权限外删幽灵行清理与顺序写队列；
 * - 与主界面、删除控制器共享同一个 [photoMutationEpoch] 与 [libraryDeletionGeneration]，
 *   保证活动状态缓存 `cachedStatesRef` 在滑卡、入桶、恢复或删图后严格失效重查。
 */
internal class LibrarySyncRepository(
    private val context: Context,
    private val database: MundruDatabase,
    private val photoWrites: PhotoWriteQueue,
    private val reviewCoalescer: ReviewWriteCoalescer,
    private val samplingEngine: SamplingEngine,
    private val photoMutationEpoch: AtomicInteger,
    private val libraryDeletionGeneration: AtomicInteger,
    private val permissionStateProvider: () -> MediaPermissionSnapshot,
    private val onPermissionSecurityException: () -> Unit,
    private val onShowMessage: (String) -> Unit
) {
    private val contentResolver get() = context.contentResolver
    private val photoDao get() = database.photoDao()

    private val cachedStatesRef = arrayOfNulls<Triple<Int, Set<Long>, Map<Long, ActivePhotoState>>>(1)
    private var batchPrewarmJob: Job? = null

    fun cancelBatchPrewarm() {
        batchPrewarmJob?.cancel()
        batchPrewarmJob = null
    }

    fun persistPhotoAction(onFailure: () -> Unit = {}, write: suspend () -> Unit) {
        // 任何强顺序数据库动作（回收/恢复/同步/批量写入）前先刷出缓冲中的左滑审阅，严格维持 FIFO 顺序
        photoMutationEpoch.incrementAndGet()
        reviewCoalescer.flushNow()
        photoWrites.enqueue {
            try {
                write()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    onShowMessage("无法写入相册整理记录，请重试")
                    onFailure()
                }
                throw e
            }
        }
    }

    // Serialize scan results with accepted review writes, including those from a previous Activity.
    suspend fun scanVisiblePhotos(): List<PhotoItem>? =
        try {
            withContext(Dispatchers.IO) { scanMediaStoreFast() }
        } catch (_: SecurityException) {
            withContext(Dispatchers.Main) {
                onPermissionSecurityException()
            }
            null
        }

    suspend fun syncPhotoLibrary(photos: List<PhotoItem>, scanGeneration: Int) {
        reviewCoalescer.flushNow()
        val perm = permissionStateProvider()
        val canPruneMissingFromCache = perm.hasPermission && !perm.isPartialAccess && photos.isNotEmpty()
        val synchronized = photoWrites.enqueue {
            if (libraryDeletionGeneration.get() != scanGeneration) return@enqueue
            database.withTransaction {
                val existingMap = photoDao.getAllPhotosSync().associateBy { it.id }
                val liveIds = HashSet<Long>(photos.size * 2)
                val changed = mutableListOf<PhotoEntity>()
                for (photo in photos) {
                    liveIds.add(photo.id)
                    val existing = existingMap[photo.id]
                    val entity = PhotoEntity(
                        id = photo.id,
                        uriString = photo.uri.toString(),
                        displayName = photo.displayName,
                        dateModified = photo.dateModified,
                        dateTaken = photo.dateTaken,
                        size = photo.size,
                        width = photo.width,
                        height = photo.height,
                        bucketName = photo.bucketName,
                        relativePath = null,
                        isLivePhoto = existing?.isLivePhoto ?: false,
                        motionVideoOffset = existing?.motionVideoOffset ?: 0L,
                        motionVideoLength = existing?.motionVideoLength ?: 0L,
                        isHdr = existing?.isHdr == true || photo.isHdr,
                        viewCount = existing?.viewCount ?: 0,
                        lastViewedAt = existing?.lastViewedAt ?: 0L,
                        dHash = existing?.dHash
                    )
                    if (entity != existing) changed.add(entity)
                }
                if (changed.isNotEmpty()) {
                    photoDao.insertOrUpdateAll(changed)
                    photoMutationEpoch.incrementAndGet()
                }
                // 全量相册授权下，同步清理外部系统相册已永久删除的残留幽灵行（审阅次数自动归档不丢失），
                // 彻底杜绝冷启快启抽中幽灵行后被裁剪导致 15 张缩水成 12/5 张。
                if (canPruneMissingFromCache) {
                    val activeRoomIds = photoDao.getAllActivePhotosSync().mapTo(HashSet()) { it.id }
                    val staleUris = existingMap.values.mapNotNull { entity ->
                        if (entity.id !in liveIds && entity.id in activeRoomIds) entity.uriString else null
                    }
                    if (staleUris.isNotEmpty()) {
                        photoDao.removeConfirmedDeletedPhotos(staleUris)
                        photoMutationEpoch.incrementAndGet()
                    }
                }
            }
        }
        synchronized.join()
    }

    suspend fun scanAndSyncLibrary(revision: Int): LibrarySnapshot? {
        val generation = libraryDeletionGeneration.get()
        val photos = scanVisiblePhotos() ?: return null
        currentCoroutineContext().ensureActive()
        if (photos.isNotEmpty()) syncPhotoLibrary(photos, generation)
        if (libraryDeletionGeneration.get() != generation) return null
        return withContext(Dispatchers.Default) {
            LibrarySnapshot(photos, photos.mapTo(HashSet(photos.size)) { it.id }, revision)
        }
    }

    suspend fun loadVisiblePhotoStates(visibleIds: Set<Long>): Map<Long, ActivePhotoState> =
        loadStatesWithCache(
            visibleIds = visibleIds,
            cacheSlot = cachedStatesRef,
            photoMutationEpoch = photoMutationEpoch,
            flushAndAwait = {
                reviewCoalescer.flushNow()
                photoWrites.awaitPendingWrites()
            },
            fetchActiveStates = {
                withContext(Dispatchers.IO) { photoDao.getActivePhotoStates() }
            }
        )

    /**
     * 极速抽样核心：
     * 1. 二次冷启动默认先走 Room 活跃索引秒起盘（~10ms 读库 + 抽样 + 超采样全批存在性校验），跳过阻塞式 MediaStore 全库扫描；
     *    首图就绪后立即暗房显影并后台静默同步对账；若首次安装缓存为空或幽灵过多不足满批则无缝回退全量扫描；
     * 2. 漩涡切批与切模式沿用零 MediaStore 阻塞路径，并发保障第 1..3 张可见卡驻留显存，杜绝黑卡到模糊的慢跳变。
     */
    suspend fun computeNextBatchFast(
        mode: SamplingMode,
        batchSize: Int,
        albumBucket: String?,
        monthBucket: MonthBucket?,
        forceBlockingScan: Boolean,
        isVortexTransition: Boolean,
        deckImageWidthPx: Int,
        revisionProvider: () -> Int,
        cachedSnapshotProvider: () -> LibrarySnapshot?,
        prewarmLargePhotoJob: Job?,
        prewarmLargePhotoIds: Set<Long>,
        callerScope: CoroutineScope,
        onFastStartSnapshot: (LibrarySnapshot) -> Unit,
        onFullScanSnapshot: (LibrarySnapshot) -> Unit,
        allowCachedFastStart: Boolean = false,
        loadCardsInDeck: Boolean = false,
        excludedColdStartPhotoId: Long? = null
    ): BatchLoadResult {
        val imageLoader = Coil.imageLoader(context)

        fun hasModeCandidates(activePhotos: List<PhotoItem>): Boolean = when (mode) {
            SamplingMode.ALBUM_CLEANUP -> activePhotos.any { albumBucket == null || it.bucketName == albumBucket }
            SamplingMode.MONTH_CLEANUP -> monthBucket?.let { mb ->
                activePhotos.any {
                    val t = if (it.dateTaken > 0) it.dateTaken else it.dateModified
                    t in mb.startMillis until mb.endMillis
                }
            } ?: activePhotos.isNotEmpty()
            SamplingMode.TIME_CAPSULE -> activePhotos.any {
                val t = if (it.dateTaken > 0) it.dateTaken else it.dateModified
                t > 0L && (System.currentTimeMillis() - t) >= 30L * 24 * 3600 * 1000L
            }
            SamplingMode.RANDOM_WALK -> activePhotos.isNotEmpty()
            SamplingMode.LARGE_PHOTO_CLEANUP -> activePhotos.any { it.hasKnownFileSize }
        }

        // Warm transitions prepare the visible cards before handing the stage to the new batch.
        suspend fun prewarmVisibleCards(batch: List<PhotoItem>) {
            val front = batch[0]
            val second = batch.getOrNull(1)
            val third = batch.getOrNull(2)

            val prewarmRelevant = prewarmLargePhotoJob != null && prewarmLargePhotoJob.isActive &&
                (front.id in prewarmLargePhotoIds || (second != null && second.id in prewarmLargePhotoIds))
            if (prewarmRelevant) {
                withTimeoutOrNull(DeckIdleWorkPolicy.FRONT_PREWARM_TIMEOUT_MS) { prewarmLargePhotoJob.join() }
            } else {
                prewarmLargePhotoJob?.cancel()
            }

            val frontKey = coil.memory.MemoryCache.Key(deckCardMemoryCacheKey(front, deckImageWidthPx))
            val frontAlreadyCached = imageLoader.memoryCache?.get(frontKey) != null

            val secondKey = second?.let {
                coil.memory.MemoryCache.Key(deckCardMemoryCacheKey(it, deckImageWidthPx))
            }
            val secondAlreadyCached = secondKey != null && imageLoader.memoryCache?.get(secondKey) != null
            val secondTimeoutMs = if (second != null && !secondAlreadyCached) {
                val hasFastThumb = withContext(Dispatchers.IO) {
                    hasFastThumbOnDisk(context, second, deckImageWidthPx)
                }
                DeckIdleWorkPolicy.secondCardPrewarmTimeoutMs(
                    mode = mode,
                    sizeBytes = second.size,
                    displayName = second.displayName,
                    hasFastThumbOnDisk = hasFastThumb,
                    isVortexTransition = isVortexTransition
                )
                    .let { if (isVortexTransition) it else it.coerceAtMost(380L) }
            } else 0L

            val thirdKey = third?.let {
                coil.memory.MemoryCache.Key(deckCardMemoryCacheKey(it, deckImageWidthPx))
            }
            val thirdAlreadyCached = thirdKey != null && imageLoader.memoryCache?.get(thirdKey) != null
            val thirdTimeoutMs = if (third != null && !thirdAlreadyCached) {
                val hasFastThumb = withContext(Dispatchers.IO) {
                    hasFastThumbOnDisk(context, third, deckImageWidthPx)
                }
                DeckIdleWorkPolicy.thirdCardPrewarmTimeoutMs(
                    mode = mode,
                    sizeBytes = third.size,
                    displayName = third.displayName,
                    hasFastThumbOnDisk = hasFastThumb,
                    isVortexTransition = isVortexTransition
                )
                    .let { if (isVortexTransition) it else it.coerceAtMost(300L) }
            } else 0L

            val frontTimeoutMs = if (isVortexTransition) {
                DeckIdleWorkPolicy.FRONT_PREWARM_TIMEOUT_MS
            } else 520L

            // 绑定至当前批次专属的可取消 Job：本批超时放行后允许后排卡继续解完，但一旦用户连按刷新立即取消腾空 2 路解码池
            batchPrewarmJob?.cancel()
            val batchJob = SupervisorJob(callerScope.coroutineContext[Job])
            batchPrewarmJob = batchJob
            val prewarmScope = CoroutineScope(Dispatchers.IO + batchJob)

            val frontTask = if (!frontAlreadyCached) {
                prewarmScope.launch {
                    imageLoader.execute(buildDeckCardImageRequest(context, front, deckImageWidthPx, "batch-prewarm"))
                }
            } else null
            val secondTask = if (second != null && secondTimeoutMs > 0L) {
                prewarmScope.launch {
                    imageLoader.execute(buildDeckCardImageRequest(context, second, deckImageWidthPx, "batch-prewarm"))
                }
            } else null
            val thirdTask = if (third != null && thirdTimeoutMs > 0L) {
                prewarmScope.launch {
                    imageLoader.execute(buildDeckCardImageRequest(context, third, deckImageWidthPx, "batch-prewarm"))
                }
            } else null

            coroutineScope {
                val waitFront = frontTask?.let { task ->
                    launch { withTimeoutOrNull(frontTimeoutMs) { task.join() } }
                }
                val waitSecond = secondTask?.let { task ->
                    launch { withTimeoutOrNull(secondTimeoutMs) { task.join() } }
                }
                val waitThird = thirdTask?.let { task ->
                    launch { withTimeoutOrNull(thirdTimeoutMs) { task.join() } }
                }
                waitFront?.join()
                waitSecond?.join()
                waitThird?.join()
            }
        }

        val revision = revisionProvider()
        val cached = cachedSnapshotProvider()?.takeIf { it.revision == revision }
        val permNow = permissionStateProvider()

        // 极速冷启路径：直接复用 Room 活跃照片缓存秒起盘，彻底跳过阻塞式 MediaStore 全库扫描与写库
        if (allowCachedFastStart && cached == null && permNow.hasPermission && !permNow.isPartialAccess) {
            reviewCoalescer.flushNow()
            photoWrites.awaitPendingWrites()
            val fastLoaded = withContext(Dispatchers.IO) {
                val activeEntities = photoDao.getAllActivePhotosSync()
                if (!ColdStartLoadPolicy.canUseCachedFastStart(
                        allowCachedFastStart = true,
                        hasMemorySnapshot = false,
                        cachedActivePhotoCount = activeEntities.size
                    )
                ) {
                    return@withContext null
                }
                val activePhotos = ArrayList<PhotoItem>(activeEntities.size)
                val activeIds = HashSet<Long>(activeEntities.size * 2)
                val reviewStates = HashMap<Long, PhotoEntity>(activeEntities.size * 2)
                val hashMap = HashMap<Long, Long>(activeEntities.size / 4 + 16)
                for (entity in activeEntities) {
                    activePhotos.add(entity.toPhotoItem())
                    activeIds.add(entity.id)
                    reviewStates[entity.id] = entity
                    entity.dHash?.let { hashMap[entity.id] = it }
                }
                Triple(activePhotos to activeIds, reviewStates, hashMap)
            }

            if (fastLoaded != null) {
                val (activePhotos, activeIds) = fastLoaded.first
                val reviewStates = fastLoaded.second
                val dHashMap = fastLoaded.third
                val oversampleSize = if (activePhotos.size > batchSize) {
                    (batchSize + 15).coerceAtMost(activePhotos.size)
                } else {
                    batchSize
                }
                val fastBatch = withContext(Dispatchers.Default) {
                    samplingEngine.generateBatch(
                        mode = mode,
                        allPhotos = activePhotos,
                        batchSize = oversampleSize,
                        reviewStates = reviewStates,
                        targetAlbumBucket = albumBucket,
                        targetMonthBucket = monthBucket,
                        dHashMap = dHashMap
                    )
                }
                val (visibleFastBatch, confirmedMissingIds) = if (fastBatch.isEmpty()) {
                    emptyList<PhotoItem>() to emptySet<Long>()
                } else withContext(Dispatchers.IO) {
                    // 单次 IN (...) 主键存在性校验（~2ms）：剔除外部已删幽灵行并从超采样池补满精确 batchSize
                    val presence = contentResolver.checkMediaPresence(fastBatch.map { it.uri })
                    val missingIds = fastBatch.mapNotNull { if (presence[it.uri] == false) it.id else null }.toSet()
                    val verified = fastBatch.filter { presence[it.uri] != false }.take(batchSize)
                    verified to missingIds
                }
                val fastBatchStunted = ColdStartLoadPolicy.isFastBatchStunted(
                    verifiedCount = visibleFastBatch.size,
                    requestedBatchSize = batchSize,
                    sampledCount = fastBatch.size
                )
                if (!fastBatchStunted && !ColdStartLoadPolicy.shouldFallbackToFullScan(visibleFastBatch.size, DecodeState.PENDING)) {
                    val snapshotPhotos = if (confirmedMissingIds.isEmpty()) {
                        activePhotos
                    } else {
                        activePhotos.filter { it.id !in confirmedMissingIds }
                    }
                    val snapshotIds = if (confirmedMissingIds.isEmpty()) {
                        activeIds
                    } else {
                        HashSet(activeIds).apply { removeAll(confirmedMissingIds) }
                    }
                    onFastStartSnapshot(LibrarySnapshot(snapshotPhotos, snapshotIds, revision))
                    return BatchLoadResult(
                        batch = visibleFastBatch,
                        inCooldown = false,
                        activePhotos = snapshotPhotos,
                        dHashMap = dHashMap,
                        usedCachedFastStart = true
                    )
                }
            }
        }

        val snapshot = if (forceBlockingScan || cached == null) {
            val scanned = scanAndSyncLibrary(revision)
            val currentPerm = permissionStateProvider()
            if (currentPerm.hasPermission && revision == revisionProvider()) {
                if (scanned != null) {
                    onFullScanSnapshot(scanned)
                }
                scanned ?: cached
            } else null
        } else cached

        if (snapshot == null || snapshot.photos.isEmpty()) {
            return BatchLoadResult(
                batch = emptyList(),
                inCooldown = false,
                activePhotos = emptyList(),
                dHashMap = emptyMap(),
                usedCachedFastStart = false
            )
        }

        val states = loadVisiblePhotoStates(snapshot.ids)
        val result = withContext(Dispatchers.Default) {
            val activePhotos = snapshot.activePhotos(states, excludedColdStartPhotoId)
            val dHashMap = HashMap<Long, Long>()
            for ((id, state) in states) {
                state.dHash?.let { dHashMap[id] = it }
            }
            val batch = samplingEngine.generateBatch(
                mode = mode,
                allPhotos = activePhotos,
                batchSize = batchSize,
                reviewStates = states,
                targetAlbumBucket = albumBucket,
                targetMonthBucket = monthBucket,
                dHashMap = dHashMap
            ).map { states.getValue(it.id).applyDisplayMetadata(it) }
            BatchLoadResult(
                batch = batch,
                inCooldown = batch.isEmpty() && hasModeCandidates(activePhotos),
                activePhotos = activePhotos,
                dHashMap = dHashMap,
                usedCachedFastStart = false
            )
        }

        if (result.batch.isNotEmpty() && !loadCardsInDeck) {
            prewarmVisibleCards(result.batch)
        }

        return result
    }

    private fun scanMediaStoreFast(): List<PhotoItem>? {
        val list = mutableListOf<PhotoItem>()
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.DATE_MODIFIED,
            MediaStore.Images.Media.DATE_TAKEN,
            MediaStore.Images.Media.SIZE,
            MediaStore.Images.Media.WIDTH,
            MediaStore.Images.Media.HEIGHT,
            MediaStore.Images.Media.ORIENTATION,
            MediaStore.Images.Media.BUCKET_DISPLAY_NAME
        )

        val uri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val cursor = contentResolver.query(
            uri,
            projection,
            null,
            null,
            "${MediaStore.Images.Media.DATE_MODIFIED} DESC"
        ) ?: return null
        cursor.use {
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
            val modCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_MODIFIED)
            val takenCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_TAKEN)
            val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
            val wCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.WIDTH)
            val hCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.HEIGHT)
            val orientCol = cursor.getColumnIndex(MediaStore.Images.Media.ORIENTATION)
            val bucketCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)

            while (cursor.moveToNext()) {
                val id = cursor.getLong(idCol)
                val itemUri = ContentUris.withAppendedId(uri, id)
                val rawWidth = cursor.getInt(wCol)
                val rawHeight = cursor.getInt(hCol)
                val orientation = if (orientCol >= 0 && !cursor.isNull(orientCol)) {
                    cursor.getInt(orientCol)
                } else {
                    0
                }
                val (displayWidth, displayHeight) = resolveDisplayDimensions(rawWidth, rawHeight, orientation)

                list.add(
                    PhotoItem(
                        id = id,
                        uri = itemUri,
                        displayName = cursor.getString(nameCol) ?: "IMG_$id",
                        dateModified = cursor.getLong(modCol) * 1000L,
                        dateTaken = cursor.getLong(takenCol),
                        size = cursor.getLong(sizeCol),
                        width = displayWidth,
                        height = displayHeight,
                        bucketName = cursor.getString(bucketCol)
                    )
                )
            }
        }
        return list
    }

    internal companion object {
        /**
         * 纯逻辑世代缓存查询：当 [photoMutationEpoch] 或 [visibleIds] 引用变更时严格失效重查，
         * 确保与滑卡保留/入桶/恢复共享同一个 Epoch 真相源。
         */
        suspend fun loadStatesWithCache(
            visibleIds: Set<Long>,
            cacheSlot: Array<Triple<Int, Set<Long>, Map<Long, ActivePhotoState>>?>,
            photoMutationEpoch: AtomicInteger,
            flushAndAwait: suspend () -> Unit,
            fetchActiveStates: suspend () -> List<ActivePhotoState>
        ): Map<Long, ActivePhotoState> {
            val epochBefore = photoMutationEpoch.get()
            val cachedStates = cacheSlot[0]
            if (cachedStates != null && cachedStates.first == epochBefore && cachedStates.second === visibleIds) {
                return cachedStates.third
            }
            flushAndAwait()
            val epochAfterAwait = photoMutationEpoch.get()
            val loaded = buildMap(visibleIds.size) {
                for (state in fetchActiveStates()) {
                    if (state.id in visibleIds) put(state.id, state)
                }
            }
            if (photoMutationEpoch.get() == epochAfterAwait) {
                cacheSlot[0] = Triple(epochAfterAwait, visibleIds, loaded)
            }
            return loaded
        }
    }
}
