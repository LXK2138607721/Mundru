package com.lumina.cleaner.core.database

import android.net.Uri
import com.lumina.cleaner.core.model.PhotoItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.mockito.Mockito.mock

class ActivePhotoStateTest {
    private val photo = PhotoItem(1, mock(Uri::class.java), "IMG_1.jpg", 0, 0, 1000, 100, 100, "Camera")
    private val state = ActivePhotoState(1, 0, 0, null, false, 0, 0, false)

    @Test fun `unchanged display metadata reuses the snapshot photo`() {
        assertSame(photo, state.applyDisplayMetadata(photo))

        val hdrPhoto = photo.copy(isHdr = true)
        assertSame(hdrPhoto, state.applyDisplayMetadata(hdrPhoto))
    }

    @Test fun `hydration preserves parsed markers and applies motion and hdr fields`() {
        val parsedStill = state.copy(motionVideoLength = -1, isHdr = true)
        assertEquals(photo.copy(motionVideoLength = -1, isHdr = true), parsedStill.applyDisplayMetadata(photo))

        val parsedMotion = state.copy(isLivePhoto = true, motionVideoOffset = 100, motionVideoLength = 500)
        assertEquals(
            photo.copy(isLivePhoto = true, motionVideoOffset = 100, motionVideoLength = 500),
            parsedMotion.applyDisplayMetadata(photo)
        )
    }
}
