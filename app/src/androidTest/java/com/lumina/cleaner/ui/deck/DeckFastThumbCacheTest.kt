package com.lumina.cleaner.ui.deck

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import coil.ImageLoader
import coil.annotation.ExperimentalCoilApi
import coil.decode.DataSource
import coil.decode.ImageSource
import coil.disk.DiskCache
import coil.fetch.DrawableResult
import coil.fetch.Fetcher
import coil.fetch.SourceResult
import coil.request.CachePolicy
import coil.request.ImageResult
import coil.request.SuccessResult
import com.lumina.cleaner.core.model.PhotoItem
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoilApi::class)
class DeckFastThumbCacheTest {
    private lateinit var context: Context
    private lateinit var directory: File
    private lateinit var diskCache: DiskCache
    private lateinit var thumbs: DeckFastThumbCache
    private lateinit var loader: ImageLoader
    private lateinit var photo: PhotoItem
    private val originalReads = AtomicInteger()
    private var originalBitmap: Bitmap? = null

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        directory = Files.createTempDirectory(context.cacheDir.toPath(), "deck-thumb-test").toFile()
        diskCache = DiskCache.Builder().directory(directory).maxSizeBytes(4L * 1024 * 1024).build()
        thumbs = DeckFastThumbCache(diskCache)
        photo = PhotoItem(
            id = 1,
            uri = Uri.parse("content://deck-thumb-test/photo/1"),
            displayName = "test.png",
            dateModified = 100L,
            dateTaken = 0L,
            size = 3_000_000L,
            width = 800,
            height = 600,
            bucketName = null
        )
        val bitmap = Bitmap.createBitmap(photo.width, photo.height, Bitmap.Config.ARGB_8888, false)
        val png = ByteArrayOutputStream().apply {
            bitmap.eraseColor(Color.MAGENTA)
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, this))
        }.toByteArray()
        bitmap.recycle()
        loader = ImageLoader.Builder(context)
            .diskCache(null)
            .components {
                add(thumbs)
                add(thumbs.fetcherFactory)
                add(Fetcher.Factory<Uri> { _, options, _ ->
                    Fetcher {
                        originalReads.incrementAndGet()
                        val drawable = originalBitmap?.let { BitmapDrawable(options.context.resources, it) }
                        if (drawable != null) {
                            DrawableResult(drawable, isSampled = false, DataSource.DISK)
                        } else {
                            SourceResult(ImageSource(Buffer().write(png), options.context), "image/png", DataSource.DISK)
                        }
                    }
                })
            }
            .build()
    }

    @After
    fun tearDown() {
        loader.shutdown()
        diskCache.clear()
        directory.deleteRecursively()
    }

    @Test
    fun diskPrewarmFeedsCoilMemoryForRenderingAndUndo() = runBlocking {
        val key = deckCardMemoryCacheKey(photo, 360)
        val original = success(loader.execute(buildDeckCardImageRequest(context, photo, 360)))
        awaitDisk(key)
        loader.memoryCache!!.clear()

        val prewarm = success(loader.execute(buildDeckCardImageRequest(context, photo, 360)))

        assertEquals(DataSource.DISK, prewarm.dataSource)
        assertEquals(original.isSampled, prewarm.isSampled)
        assertEquals(key, prewarm.memoryCacheKey?.key)
        assertEquals(1, originalReads.get())
        assertNotNull(loader.memoryCache!![prewarm.memoryCacheKey!!])

        val onScreen = buildDeckCardImageRequest(context, photo, 360).newBuilder()
            .target(onSuccess = {})
            .build()
        val displayed = success(loader.execute(onScreen))
        val undo = success(loader.execute(buildDeckCardImageRequest(context, photo, 360)))
        assertEquals(DataSource.MEMORY_CACHE, displayed.dataSource)
        assertTrue(displayed.isPlaceholderCached)
        assertEquals(DataSource.MEMORY_CACHE, undo.dataSource)
        val prewarmedBitmap = (prewarm.drawable as BitmapDrawable).bitmap
        assertSame(prewarmedBitmap, (displayed.drawable as BitmapDrawable).bitmap)
        assertSame(prewarmedBitmap, (undo.drawable as BitmapDrawable).bitmap)
    }

    @Test
    fun diskOnlyPrewarmWritesOpaquePhotoWithoutAMemoryEntry() = runBlocking {
        val cardRequest = buildDeckCardImageRequest(context, photo, 360)
        val key = checkNotNull(cardRequest.memoryCacheKey)
        val request = cardRequest.newBuilder().memoryCachePolicy(CachePolicy.DISABLED).allowHardware(false).build()

        val result = success(loader.execute(request))
        assertNotEquals(Bitmap.Config.HARDWARE, (result.drawable as BitmapDrawable).bitmap.config)
        awaitDisk(key.key)
        assertNull(loader.memoryCache!![key])
        assertEquals(DataSource.DISK, success(loader.execute(cardRequest)).dataSource)
        assertEquals(1, originalReads.get())
    }

    @Test
    fun transparentPhotoIsSkippedForItsCurrentVersion() = runBlocking {
        originalBitmap = Bitmap.createBitmap(photo.width, photo.height, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.argb(95, 80, 140, 255))
        }
        val request = buildDeckCardImageRequest(context, photo, 360).newBuilder()
            .memoryCachePolicy(CachePolicy.DISABLED).allowHardware(false).build()
        val key = checkNotNull(request.memoryCacheKey).key

        assertSame(originalBitmap, (success(loader.execute(request)).drawable as BitmapDrawable).bitmap)
        assertTrue(thumbs.isUnencodable(key))
        assertFalse(thumbs.contains(key))
        assertFalse(thumbs.isUnencodable(deckCardMemoryCacheKey(photo.copy(dateModified = 101), 360)))
    }

    @Test
    fun corruptThumbnailFallsBackAndIsReplaced() = runBlocking {
        val request = buildDeckCardImageRequest(context, photo, 360)
        val key = request.memoryCacheKey!!.key
        val editor = checkNotNull(diskCache.openEditor(key))
        editor.metadata.toFile().writeText("1")
        editor.data.toFile().writeBytes(ByteArray(1024))
        editor.commit()

        assertTrue(thumbs.contains(key))
        success(loader.execute(request))
        assertEquals(1, originalReads.get())
        assertEquals(DataSource.MEMORY_CACHE, success(loader.execute(request)).dataSource)
        awaitDisk(key)
        loader.memoryCache!!.clear()

        assertEquals(DataSource.DISK, success(loader.execute(request)).dataSource)
        assertEquals(1, originalReads.get())
    }

    @Test
    fun differentSizesAndFileVersionsUseSeparateEntries() = runBlocking {
        suspend fun load(photo: PhotoItem, width: Int): String {
            val request = buildDeckCardImageRequest(context, photo, width)
            val key = request.memoryCacheKey!!.key
            assertEquals(key, request.parameters.value<String>(FAST_THUMB_PARAM_KEY))
            assertFalse(thumbs.contains(key))
            success(loader.execute(request))
            awaitDisk(key)
            return key
        }

        val initial = load(photo, 360)
        assertNotEquals(initial, load(photo, 420))
        assertNotEquals(initial, load(photo.copy(dateModified = 101L), 360))
        assertNotEquals(initial, load(photo.copy(size = 3_000_001L), 360))
        assertEquals(4, originalReads.get())
    }

    @Test
    fun wideGamutAndHdrKeepNativeResults() = runBlocking {
        val displayP3 = ColorSpace.get(ColorSpace.Named.DISPLAY_P3)
        originalBitmap = Bitmap.createBitmap(photo.width, photo.height, Bitmap.Config.ARGB_8888, false, displayP3)
        val wideRequest = buildDeckCardImageRequest(context, photo, 360)
        val wide = success(loader.execute(wideRequest))
        assertEquals(displayP3, (wide.drawable as BitmapDrawable).bitmap.colorSpace)
        assertEquals(DataSource.MEMORY_CACHE, success(loader.execute(wideRequest)).dataSource)

        val hdrRequest = buildDeckCardImageRequest(context, photo.copy(isHdr = true), 360)
        assertNull(hdrRequest.parameters.value<String>(FAST_THUMB_PARAM_KEY))
        assertNotEquals(wideRequest.memoryCacheKey, hdrRequest.memoryCacheKey)
        assertSame(originalBitmap, (success(loader.execute(hdrRequest)).drawable as BitmapDrawable).bitmap)

        originalBitmap = null
        val opaqueRequest = buildDeckCardImageRequest(context, photo.copy(dateModified = 101L), 360)
        success(loader.execute(opaqueRequest))
        awaitDisk(opaqueRequest.memoryCacheKey!!.key)
        assertFalse(thumbs.contains(wideRequest.memoryCacheKey!!.key))
        assertTrue(thumbs.isUnencodable(wideRequest.memoryCacheKey!!.key))
        assertFalse(thumbs.contains(hdrRequest.memoryCacheKey!!.key))
    }

    private suspend fun awaitDisk(key: String) = withTimeout(5_000L) {
        while (!thumbs.contains(key)) delay(20)
    }

    private fun success(result: ImageResult): SuccessResult {
        check(result is SuccessResult) { result.toString() }
        return result
    }
}
