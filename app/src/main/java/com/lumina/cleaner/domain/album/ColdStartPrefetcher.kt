package com.lumina.cleaner.domain.album

import android.content.Context
import com.lumina.cleaner.core.database.ColdStartPhotoRow
import com.lumina.cleaner.core.database.PhotoDao
import com.lumina.cleaner.core.model.QuarterBucket
import com.lumina.cleaner.core.model.PhotoItem
import com.lumina.cleaner.core.model.SamplingMode
import com.lumina.cleaner.domain.sampling.SamplingEngine
import com.lumina.cleaner.ui.deck.ColdStartLoadPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger

internal data class CachedColdStartBatch(val snapshot: LibrarySnapshot, val result: BatchLoadResult)

/** Owned by the process. Start, claim and discard run on the main thread. */
internal class ColdStartPrefetcher(
    private val scope: CoroutineScope,
    private val mutationEpoch: AtomicInteger
) {
    private data class Flight(
        val mode: SamplingMode,
        val size: Int,
        val widthPx: Int,
        val epoch: Int,
        val result: CompletableDeferred<CachedColdStartBatch?>,
        val job: Job,
        var claimed: Boolean = false
    )

    private var flight: Flight? = null
    private var rearWarmJob: Job? = null

    fun start(
        hasCompletedOnboarding: Boolean,
        mode: SamplingMode,
        batchSize: Int,
        widthPx: Int,
        work: suspend (
            mode: SamplingMode,
            size: Int,
            widthPx: Int,
            isCurrent: () -> Boolean,
            publish: (CachedColdStartBatch) -> Unit
        ) -> Unit
    ) {
        discard()
        if (!hasCompletedOnboarding) return
        val epoch = mutationEpoch.get()
        val result = CompletableDeferred<CachedColdStartBatch?>()
        val job = scope.launch {
            val isCurrent = { mutationEpoch.get() == epoch }
            work(mode, batchSize, widthPx, isCurrent) { load ->
                if (isCurrent()) result.complete(load)
            }
        }
        job.invokeOnCompletion { result.complete(null) }
        flight = Flight(mode, batchSize, widthPx, epoch, result, job)
    }

    suspend fun consumeIfCompatible(
        mode: SamplingMode,
        batchSize: Int,
        widthPx: Int,
        epochSnapshot: Int
    ): CachedColdStartBatch? {
        val current = flight ?: return null
        if (current.claimed) return null
        if (current.mode != mode || current.size != batchSize || current.widthPx != widthPx ||
            current.epoch != epochSnapshot || current.epoch != mutationEpoch.get()
        ) {
            discard()
            return null
        }
        current.claimed = true
        val result = try {
            current.result.await()
        } catch (cancelled: CancellationException) {
            // The process outlives a screen cancelled during its first load.
            if (flight === current) discard()
            throw cancelled
        }
        if (flight !== current) return null
        flight = null
        rearWarmJob = current.job
        return result?.takeIf { current.epoch == mutationEpoch.get() }
    }

    fun discard() {
        rearWarmJob?.cancel()
        rearWarmJob = null
        flight?.job?.cancel()
        flight?.result?.complete(null)
        flight = null
    }
}

/** The same cached sampling and presence checks back both the prefetch and the normal cold start. */
internal suspend fun loadCachedColdStartBatch(
    context: Context,
    dao: PhotoDao,
    sampling: SamplingEngine,
    mode: SamplingMode,
    batchSize: Int,
    albumBucket: String? = null,
    quarterBucket: QuarterBucket? = null,
    revision: Int = 0
): CachedColdStartBatch? {
    val rows = withContext(Dispatchers.IO) { dao.getColdStartPhotos() }
    if (!ColdStartLoadPolicy.canUseCachedFastStart(true, false, rows.size)) return null

    val photos = ArrayList<PhotoItem>(rows.size)
    val reviews = HashMap<Long, ColdStartPhotoRow>(rows.size * 2)
    val hashes = HashMap<Long, Long>(rows.size / 4 + 16)
    val sampled = withContext(Dispatchers.Default) {
        for (row in rows) {
            photos.add(row.toPhotoItem())
            reviews[row.id] = row
            row.dHash?.let { hashes[row.id] = it }
        }
        sampling.generateBatch(
            mode = mode,
            allPhotos = photos,
            batchSize = (batchSize + 15).coerceAtMost(rows.size),
            reviewStates = reviews,
            targetAlbumBucket = albumBucket,
            targetQuarterBucket = quarterBucket,
            dHashMap = hashes
        )
    }
    if (sampled.isEmpty()) return null

    val (batch, missingIds) = withContext(Dispatchers.IO) {
        val presence = context.contentResolver.checkMediaPresence(sampled.map { it.uri })
        sampled.filter { presence[it.uri] != false }.take(batchSize) to
            sampled.mapNotNullTo(HashSet()) { if (presence[it.uri] == false) it.id else null }
    }
    if (batch.isEmpty() || ColdStartLoadPolicy.isFastBatchStunted(batch.size, batchSize, sampled.size)) return null
    val active = if (missingIds.isEmpty()) photos else photos.filter { it.id !in missingIds }
    val snapshot = LibrarySnapshot(active, active.mapTo(HashSet()) { it.id }, revision)
    return CachedColdStartBatch(snapshot, BatchLoadResult(batch, false, active, hashes, true))
}
