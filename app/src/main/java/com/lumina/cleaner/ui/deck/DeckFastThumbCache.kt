package com.lumina.cleaner.ui.deck

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Build
import android.util.Log
import coil.annotation.ExperimentalCoilApi
import coil.decode.DataSource
import coil.disk.DiskCache
import coil.fetch.DrawableResult
import coil.fetch.Fetcher
import coil.intercept.Interceptor
import coil.request.ImageResult
import coil.request.Options
import coil.request.SuccessResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

internal const val FAST_THUMB_PARAM_KEY = "mundru_fast_thumb_key"

/**
 * 大 PNG 的私有 JPEG 缩略图在 Coil 内存未命中后读取。Fetcher 返回 null 时，
 * Coil 继续从原始 Uri 加载，并对两种来源统一管理位图内存缓存。
 */
@OptIn(ExperimentalCoilApi::class)
internal class DeckFastThumbCache(private val diskCache: DiskCache) : Interceptor {
    private val writeScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO.limitedParallelism(1) + CoroutineExceptionHandler { _, error ->
            Log.w("DeckFastThumbCache", "Thumbnail write failed", error)
        }
    )
    private val srgb = ColorSpace.get(ColorSpace.Named.SRGB)
    private val skippedKeys = ConcurrentHashMap.newKeySet<String>()

    val fetcherFactory = Fetcher.Factory<Uri> { uri, options, _ ->
        val key = options.parameters.value<String>(FAST_THUMB_PARAM_KEY)
        if (key == null || uri.scheme != "content" || !options.diskCachePolicy.readEnabled) {
            null
        } else {
            Fetcher { read(key, options) }
        }
    }

    /** 预热超时预算使用的轻量探测，调用方在 IO 线程执行。 */
    fun contains(key: String): Boolean = try {
        diskCache.openSnapshot(key)?.use { it.data.toFile().length() > 256L } == true
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

    fun isUnencodable(key: String): Boolean = key in skippedKeys

    private fun read(key: String, options: Options): DrawableResult? = try {
        diskCache.openSnapshot(key)?.use { snapshot ->
            try {
                val isSampled = when (snapshot.metadata.toFile().readText()) {
                    "1" -> true
                    "0" -> false
                    else -> throw IOException("Invalid thumbnail sampling metadata")
                }
                val source = ImageDecoder.createSource(snapshot.data.toFile())
                val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    if (info.mimeType != "image/jpeg" || info.size.width !in 32..2400 ||
                        info.size.height !in 32..2600
                    ) {
                        throw IOException("Invalid thumbnail image")
                    }
                    decoder.allocator = if (options.config == Bitmap.Config.HARDWARE) {
                        ImageDecoder.ALLOCATOR_HARDWARE
                    } else {
                        ImageDecoder.ALLOCATOR_SOFTWARE
                    }
                    options.colorSpace?.let(decoder::setTargetColorSpace)
                }
                bitmap.density = options.context.resources.displayMetrics.densityDpi
                DrawableResult(
                    drawable = ThumbnailDrawable(options, bitmap),
                    isSampled = isSampled,
                    dataSource = DataSource.DISK
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Remove while this snapshot still pins the corrupt entry.
                diskCache.remove(key)
                null
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    } catch (_: OutOfMemoryError) {
        null
    }

    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        val result = chain.proceed(request)
        val key = request.parameters.value<String>(FAST_THUMB_PARAM_KEY) ?: return result
        if (!request.diskCachePolicy.writeEnabled || result !is SuccessResult ||
            result.dataSource == DataSource.MEMORY_CACHE || result.drawable is ThumbnailDrawable
        ) return result

        val bitmap = (result.drawable as? BitmapDrawable)?.bitmap ?: return result
        if (bitmap.isRecycled) return result
        if (bitmap.colorSpace != srgb || bitmap.hasAlpha() ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && bitmap.hasGainmap())
        ) {
            skippedKeys.add(key)
            return result
        }
        if (bitmap.width !in 32..2400 || bitmap.height !in 32..2600) return result

        writeScope.launch { save(key, bitmap, result.isSampled) }
        return result
    }

    private fun save(key: String, bitmap: Bitmap, isSampled: Boolean) {
        try {
            if (bitmap.isRecycled || contains(key)) return
            val editor = diskCache.openEditor(key) ?: return
            var softwareCopy: Bitmap? = null
            var committed = false
            try {
                val encodable = if (bitmap.config == Bitmap.Config.HARDWARE) {
                    (bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return).also { softwareCopy = it }
                } else {
                    bitmap
                }
                val jpeg = editor.data.toFile()
                val saved = jpeg.outputStream().use { encodable.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                if (!saved || jpeg.length() <= 256L) return
                editor.metadata.toFile().writeText(if (isSampled) "1" else "0")
                editor.commit()
                committed = true
            } finally {
                softwareCopy?.recycle()
                if (!committed) runCatching { editor.abort() }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The original bitmap remains available when the thumbnail cannot be written.
        } catch (_: OutOfMemoryError) {
            // Hardware bitmap copies can exceed the available heap.
        }
    }

    private class ThumbnailDrawable(options: Options, bitmap: Bitmap) :
        BitmapDrawable(options.context.resources, bitmap)
}
