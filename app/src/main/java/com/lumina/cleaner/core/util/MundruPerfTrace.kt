package com.lumina.cleaner.core.util

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.os.Build
import android.os.Trace
import coil.EventListener
import coil.ImageLoader
import coil.decode.DecodeResult
import coil.decode.Decoder
import coil.fetch.DrawableResult
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.memory.MemoryCache
import coil.request.ErrorResult
import coil.request.ImageRequest
import coil.request.Options
import coil.request.SuccessResult
import com.lumina.cleaner.BuildConfig
import java.util.concurrent.atomic.AtomicInteger

private const val IMAGE_SOURCE = "mundru_trace_image_source"

internal fun ImageRequest.Builder.profileImageSource(source: String): ImageRequest.Builder = apply {
    if (BuildConfig.PERFORMANCE_PROFILE) setParameter(IMAGE_SOURCE, source, memoryCacheKey = null)
}

/** Trace markers and one-variable switches for the minified performance build. */
internal object MundruPerfTrace {
    const val MODE_EXTRA = "com.lumina.cleaner.profile_mode"

    private enum class Mode(val argument: String) {
        CONTROL("control"),
        VORTEX_OFF("vortex-off"),
        COIL_SOFTWARE("coil-software"),
        COIL_CACHE_OFF("coil-cache-off"),
        VORTEX_FLAT_CARDS("vortex-flat-cards"),
        VORTEX_NO_CARD_SHADOW("vortex-flat-cards-no-shadow"),
        VORTEX_TIGHT_LAYER("vortex-flat-cards-tight-layer"),
        VORTEX_ALIGNED_LAYER("vortex-flat-cards-aligned-layer"),
        VORTEX_OPTIMIZED("vortex-optimized")
    }

    @Volatile private var mode = Mode.VORTEX_OPTIMIZED
    private val cookies = AtomicInteger()

    val skipVortexEffect: Boolean
        get() = BuildConfig.PERFORMANCE_PROFILE && mode == Mode.VORTEX_OFF

    val flattenVortexCards: Boolean
        get() = BuildConfig.PERFORMANCE_PROFILE &&
            (mode == Mode.VORTEX_FLAT_CARDS || mode == Mode.VORTEX_NO_CARD_SHADOW ||
                mode == Mode.VORTEX_TIGHT_LAYER || mode == Mode.VORTEX_ALIGNED_LAYER ||
                mode == Mode.VORTEX_OPTIMIZED)

    val skipVortexCardShadow: Boolean
        get() = BuildConfig.PERFORMANCE_PROFILE && mode == Mode.VORTEX_NO_CARD_SHADOW

    val tightenVortexLayer: Boolean
        get() = BuildConfig.PERFORMANCE_PROFILE &&
            (mode == Mode.VORTEX_TIGHT_LAYER || mode == Mode.VORTEX_ALIGNED_LAYER ||
                mode == Mode.VORTEX_OPTIMIZED)

    val alignVortexCards: Boolean
        get() = BuildConfig.PERFORMANCE_PROFILE &&
            (mode == Mode.VORTEX_ALIGNED_LAYER || mode == Mode.VORTEX_OPTIMIZED)

    val optimizedVortex: Boolean
        get() = !BuildConfig.PERFORMANCE_PROFILE || mode == Mode.VORTEX_OPTIMIZED

    fun configure(argument: String?) {
        if (BuildConfig.PERFORMANCE_PROFILE) {
            mode = Mode.entries.firstOrNull { it.argument == argument } ?: Mode.VORTEX_OPTIMIZED
        }
    }

    fun configureImageLoader(builder: ImageLoader.Builder) {
        if (!BuildConfig.PERFORMANCE_PROFILE) return
        if (mode == Mode.COIL_SOFTWARE) builder.allowHardware(false)
        builder.eventListenerFactory { ImageTraceListener() }
    }

    fun markMode() {
        if (BuildConfig.PERFORMANCE_PROFILE && Build.VERSION.SDK_INT >= 29 && Trace.isEnabled()) {
            Trace.setCounter("Mundru:profile-mode", mode.ordinal.toLong())
        }
    }

    fun markRefresh(name: String, id: Int) {
        if (BuildConfig.PERFORMANCE_PROFILE && Build.VERSION.SDK_INT >= 29 && Trace.isEnabled()) {
            section("Mundru:vortex-$name:$id") { }
        }
    }

    fun wrapCache(builder: MemoryCache.Builder): MemoryCache {
        if (!BuildConfig.PERFORMANCE_PROFILE) return builder.build()
        if (mode == Mode.COIL_CACHE_OFF) builder.strongReferencesEnabled(false)
        return TracedMemoryCache(builder.build())
    }

    inline fun <T> section(name: String, block: () -> T): T {
        if (!BuildConfig.PERFORMANCE_PROFILE || Build.VERSION.SDK_INT < 29 || !Trace.isEnabled()) return block()
        Trace.beginSection(name)
        return try {
            block()
        } finally {
            Trace.endSection()
        }
    }

    inline fun <T> deckRenderSection(name: String, width: Float, height: Float, block: () -> T): T {
        if (!BuildConfig.TRACE_DECK_RENDERING || Build.VERSION.SDK_INT < 29 || !Trace.isEnabled()) return block()
        Trace.beginSection("Mundru:$name:${width.toInt()}x${height.toInt()}")
        return try {
            block()
        } finally {
            Trace.endSection()
        }
    }

    suspend inline fun <T> asyncSection(name: String, block: () -> T): T {
        if (!BuildConfig.PERFORMANCE_PROFILE) return block()
        val cookie = beginAsync(name)
        return try {
            block()
        } finally {
            endAsync(name, cookie)
        }
    }

    @PublishedApi
    internal fun beginAsync(name: String): Int? {
        if (!BuildConfig.PERFORMANCE_PROFILE || Build.VERSION.SDK_INT < 29 || !Trace.isEnabled()) return null
        return cookies.incrementAndGet().also { Trace.beginAsyncSection(name, it) }
    }

    @PublishedApi
    internal fun endAsync(name: String, cookie: Int?) {
        if (cookie != null && Build.VERSION.SDK_INT >= 29) Trace.endAsyncSection(name, cookie)
    }

    private class TracedMemoryCache(private val cache: MemoryCache) : MemoryCache by cache {
        override fun set(key: MemoryCache.Key, value: MemoryCache.Value) {
            if (Build.VERSION.SDK_INT < 29 || !Trace.isEnabled()) {
                cache[key] = value
                return
            }
            val name = if (value.bitmap.config == Bitmap.Config.HARDWARE) {
                "Mundru:coil-cache-put-hardware"
            } else {
                "Mundru:coil-cache-put-software"
            }
            section(name) { cache[key] = value }
            Trace.setCounter("Mundru:coil-cache-bytes", cache.size.toLong())
        }
    }

    private class ImageTraceListener : EventListener {
        private var decodeCookie: Int? = null

        override fun decodeStart(request: ImageRequest, decoder: Decoder, options: Options) {
            decodeCookie = beginAsync("Mundru:coil-decode")
        }

        override fun decodeEnd(request: ImageRequest, decoder: Decoder, options: Options, result: DecodeResult?) {
            finishDecode()
            markBitmapResult(request, (result?.drawable as? BitmapDrawable)?.bitmap)
        }

        override fun fetchEnd(request: ImageRequest, fetcher: Fetcher, options: Options, result: FetchResult?) {
            markBitmapResult(request, ((result as? DrawableResult)?.drawable as? BitmapDrawable)?.bitmap)
        }

        override fun onCancel(request: ImageRequest) = finishDecode()
        override fun onError(request: ImageRequest, result: ErrorResult) = finishDecode()
        override fun onSuccess(request: ImageRequest, result: SuccessResult) = finishDecode()

        private fun finishDecode() {
            endAsync("Mundru:coil-decode", decodeCookie)
            decodeCookie = null
        }

        private fun markBitmapResult(request: ImageRequest, bitmap: Bitmap?) {
            if (bitmap == null || Build.VERSION.SDK_INT < 29 || !Trace.isEnabled()) return
            val hardware = bitmap.config == Bitmap.Config.HARDWARE
            val name = if (hardware) {
                "Mundru:coil-decoded-hardware-bytes"
            } else {
                "Mundru:coil-decoded-software-bytes"
            }
            Trace.setCounter(name, bitmap.allocationByteCount.toLong())
            val origin = request.parameters.value<String>(IMAGE_SOURCE) ?: "other"
            val config = if (hardware) "hw" else "sw"
            section("Mundru:image-bitmap:$origin:${bitmap.width}x${bitmap.height}:$config") { }
        }
    }
}
