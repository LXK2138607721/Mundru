package com.lumina.cleaner.ui.deck

import android.net.Uri
import com.lumina.cleaner.core.model.PhotoItem
import com.lumina.cleaner.ui.glass.DevicePerformanceTier
import com.lumina.cleaner.ui.glass.resolveDeckRenderPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock

class PaperCurlEligibilityTest {

    private val normalPolicy = resolveDeckRenderPolicy(lowPower = false, tier = DevicePerformanceTier.HIGH, sdk = 35)
    private val lowPowerPolicy = resolveDeckRenderPolicy(lowPower = true, tier = DevicePerformanceTier.HIGH, sdk = 35)
    private val staticPhoto = PhotoItem(
        id = 1L,
        uri = mock(Uri::class.java),
        displayName = "sample.jpg",
        dateModified = 1000L,
        dateTaken = 1000L,
        size = 2048L,
        width = 1200,
        height = 1600,
        bucketName = "Camera"
    )
    private val validInput = CurlInput(
        hasBitmap = true,
        bitmapWidth = 1016,
        bitmapHeight = 1354,
        isBitmapRecycled = false,
        isAnimatedDrawable = false,
        isCanvasHardwareAccelerated = true,
        isHardwareBitmap = true,
        isHardwareMeshAllowed = true,
        bitmapMatchesCacheKey = true,
        isHdrBitmap = false
    )

    @Test
    fun `standard static jpg and png photos enable curl in normal mode`() {
        assertTrue(PaperCurlModel.canCurl(staticPhoto, validInput, normalPolicy))
        assertTrue(PaperCurlModel.canCurl(staticPhoto.copy(displayName = "big.png", size = 8_000_000L), validInput, normalPolicy))
        assertEquals(CurlFallbackReason.NONE, PaperCurlModel.curlFallbackReason(staticPhoto, validInput, normalPolicy))
    }

    @Test
    fun `low power, special media, invalid states and missing or recycled bitmaps fall back with exact reasons`() {
        assertEquals(
            CurlFallbackReason.LOW_POWER_POLICY,
            PaperCurlModel.curlFallbackReason(staticPhoto, validInput, lowPowerPolicy)
        )
        assertEquals(
            CurlFallbackReason.SPECIAL_MEDIA,
            PaperCurlModel.curlFallbackReason(staticPhoto.copy(isLivePhoto = true), validInput, normalPolicy)
        )
        assertEquals(
            CurlFallbackReason.SPECIAL_MEDIA,
            PaperCurlModel.curlFallbackReason(staticPhoto.copy(isHdr = true), validInput, normalPolicy)
        )
        assertEquals(
            CurlFallbackReason.SPECIAL_MEDIA,
            PaperCurlModel.curlFallbackReason(staticPhoto.copy(displayName = "loop.gif"), validInput, normalPolicy)
        )
        assertEquals(
            CurlFallbackReason.SPECIAL_MEDIA,
            PaperCurlModel.curlFallbackReason(staticPhoto, validInput.copy(isAnimatedDrawable = true), normalPolicy)
        )
        assertEquals(
            CurlFallbackReason.SPECIAL_MEDIA,
            PaperCurlModel.curlFallbackReason(staticPhoto.copy(width = 0), validInput, normalPolicy)
        )
        assertEquals(
            CurlFallbackReason.HDR_GAINMAP,
            PaperCurlModel.curlFallbackReason(staticPhoto, validInput.copy(isHdrBitmap = true), normalPolicy)
        )
        assertEquals(
            CurlFallbackReason.NO_BITMAP,
            PaperCurlModel.curlFallbackReason(staticPhoto, validInput.copy(hasBitmap = false), normalPolicy)
        )
        assertEquals(
            CurlFallbackReason.NO_BITMAP,
            PaperCurlModel.curlFallbackReason(staticPhoto, validInput.copy(isBitmapRecycled = true), normalPolicy)
        )
        assertEquals(
            CurlFallbackReason.KEY_MISMATCH,
            PaperCurlModel.curlFallbackReason(staticPhoto, validInput.copy(bitmapMatchesCacheKey = false), normalPolicy)
        )
        assertEquals(
            CurlFallbackReason.SOFTWARE_CANVAS_UNSUPPORTED,
            PaperCurlModel.curlFallbackReason(staticPhoto, validInput.copy(isCanvasHardwareAccelerated = false), normalPolicy)
        )
        assertEquals(
            CurlFallbackReason.SOFTWARE_CANVAS_UNSUPPORTED,
            PaperCurlModel.curlFallbackReason(staticPhoto, validInput.copy(isHardwareMeshAllowed = false), normalPolicy)
        )
        for (invalid in listOf(
            validInput.copy(isViewing = true),
            validInput.copy(isVortexActive = true),
            validInput.copy(isTrashArcActive = true),
            validInput.copy(isReturning = true),
            validInput.copy(isUpOrDownActive = true)
        )) {
            assertEquals(
                CurlFallbackReason.INVALID_STATE,
                PaperCurlModel.curlFallbackReason(staticPhoto, invalid, normalPolicy)
            )
            assertFalse(PaperCurlModel.canCurl(staticPhoto, invalid, normalPolicy))
        }
    }
}
